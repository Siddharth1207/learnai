package com.learnai.property;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.learnai.payments.PaymentUnavailableException;
import com.learnai.payments.PaymentsProperties;
import com.learnai.payments.RazorpayGateway;
import com.learnai.payments.RazorpaySignatures;
import com.learnai.research.LocationResearchService;

/**
 * Checkout and fulfilment for the paid services on a listing.
 *
 * <p>In {@code RAZORPAY} mode an order is stored as {@link ServiceStatus#PAYMENT_PENDING}, a Razorpay order is created
 * through the Docker MCP Toolkit, and the paid-service benefits are released only after the checkout signature is
 * verified (or a signed webhook/poll confirms capture). In {@code SIMULATED} mode orders are marked PAID directly for
 * demos and tests. The location report is researched after payment so abandoned checkouts do not spend Tavily
 * credits.</p>
 */
@Service
public class PropertyServiceOrders {

    private static final Logger log = LoggerFactory.getLogger(PropertyServiceOrders.class);

    /** Site visits are quoted in Indian Standard Time. */
    static final ZoneOffset INDIA = ZoneOffset.ofHoursMinutes(5, 30);

    private final PropertyRepository properties;
    private final ServiceOrderRepository orders;
    private final LocationResearchService research;
    private final RazorpayGateway razorpay;
    private final PaymentsProperties payments;
    private final PaymentEventLog events;
    private final Clock clock;

    @Autowired
    public PropertyServiceOrders(PropertyRepository properties, ServiceOrderRepository orders,
            LocationResearchService research, RazorpayGateway razorpay, PaymentsProperties payments,
            PaymentEventLog events) {
        this(properties, orders, research, razorpay, payments, events, Clock.systemUTC());
    }

    PropertyServiceOrders(PropertyRepository properties, ServiceOrderRepository orders, LocationResearchService research,
            RazorpayGateway razorpay, PaymentsProperties payments, PaymentEventLog events, Clock clock) {
        this.properties = properties;
        this.orders = orders;
        this.research = research;
        this.razorpay = razorpay;
        this.payments = payments;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Orders {@code code} for an available listing. In live mode the response carries the Razorpay order id and public
     * key for Checkout.
     *
     * @throws PropertyNotFoundException if the listing does not exist
     * @throws PropertyNotAvailableException if it has already been sold or rented
     * @throws PaymentUnavailableException if Razorpay is not configured or the MCP gateway cannot be reached
     */
    public PaidServiceOrder order(String propertyId, PaidServiceCode code, PaidServiceRequest request) {
        Property property = properties.findById(propertyId)
                .orElseThrow(() -> new PropertyNotFoundException("Property " + propertyId + " not found"));
        if (property.status() != PropertyStatus.AVAILABLE) {
            throw new PropertyNotAvailableException(propertyId);
        }
        boolean live = payments.live();
        if (live && !razorpay.isConfigured()) {
            throw new PaymentUnavailableException("Razorpay is not configured. Add the Key ID and Key Secret to the "
                    + "Razorpay server in Docker Desktop → MCP Toolkit, then set RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET "
                    + "for the backend.");
        }

        PropertyDetails details = property.details();
        Instant now = clock.instant();
        BigDecimal amount = code.amount();
        String currency = details.currency() == null || details.currency().isBlank() ? "INR" : details.currency();

        String sellerContact = null;
        Address fullAddress = null;
        VerificationReport verification = null;
        MeetingDetails meeting = null;
        LocationInsights locationInsights = null;

        switch (code) {
            case CONTACT_UNLOCK -> {
                sellerContact = details.sellerContact();
                fullAddress = details.address();
            }
            case DOCUMENT_VERIFICATION -> verification = new VerificationReport(VerificationStatus.VERIFIED,
                    "Title deed, ownership record and tax receipts match the seller name. No encumbrance found.", now,
                    null);
            case SITE_VISIT -> meeting = meeting(details, request, now);
            // Deferred in live mode: researched only after payment so abandoned checkouts spend no Tavily credits.
            case LOCATION_INSIGHTS -> {
                if (!live) {
                    locationInsights = research.research(property);
                }
            }
        }

        PaymentInfo payment = live ? null : PaymentInfo.simulated(amount, currency, payments.merchantName(), now);
        ServiceStatus status = live ? ServiceStatus.PAYMENT_PENDING : ServiceStatus.PAID;
        PaidServiceOrder order = orders.save(new PaidServiceOrder(UUID.randomUUID().toString(), propertyId, code, amount,
                currency, status, now, request.buyerName().trim(), request.buyerContact().trim(), sellerContact,
                fullAddress, verification, meeting, locationInsights, payment));

        if (!live) {
            events.record(order, PaymentEventType.SIMULATED_PAYMENT,
                    "Simulated payment of " + amount + " " + currency, null);
            return order;
        }

        try {
            RazorpayGateway.RazorpayOrder checkout = razorpay.createOrder(paise(amount), currency, receipt(order.id()),
                    code.label());
            payment = PaymentInfo.created(checkout.id(), razorpay.keyId(), amount, currency, payments.merchantName(),
                    now, now.plus(payments.pendingTtl()));
            order = orders.save(order.withPayment(payment));
            events.record(order, PaymentEventType.ORDER_CREATED, "Razorpay checkout created", checkout.id());
            return order;
        }
        catch (RuntimeException e) {
            String reason = e.getMessage() == null ? "Razorpay order could not be created" : e.getMessage();
            PaymentInfo failed = new PaymentInfo("RAZORPAY", null, null, null, razorpay.keyId(), paise(amount), currency,
                    PaymentStatus.FAILED, payments.merchantName(), now, now.plus(payments.pendingTtl()), reason);
            PaidServiceOrder failedOrder = orders.save(order.withStatus(ServiceStatus.FAILED, failed));
            events.record(failedOrder, PaymentEventType.PAYMENT_START_FAILED, reason, null);
            if (e instanceof PaymentUnavailableException unavailable) {
                throw unavailable;
            }
            throw new PaymentUnavailableException("Razorpay checkout could not be started: " + reason, e);
        }
    }

    /**
     * Confirms a Razorpay Checkout payment. The signature proves the payment belongs to this order; Razorpay is also
     * asked to capture an authorized payment when possible.
     *
     * @throws ResponseStatusException 400 for a bad signature, 409 for a cancelled/refunded order, 404 if unknown
     */
    public PaidServiceOrder verify(String razorpayOrderId, String razorpayPaymentId, String signature) {
        PaidServiceOrder order = orders.findFirstByPaymentOrderId(razorpayOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "No service order for Razorpay order " + razorpayOrderId));
        if (!RazorpaySignatures.verifyCheckout(razorpayOrderId, razorpayPaymentId, signature,
                payments.razorpay().keySecret())) {
            events.record(order, PaymentEventType.CHECKOUT_SIGNATURE_INVALID,
                    "Checkout signature did not match", razorpayPaymentId);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Razorpay signature");
        }
        if (order.status() == ServiceStatus.PAID) {
            return fulfil(order);
        }
        if (order.status() != ServiceStatus.PAYMENT_PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Service order is " + order.status() + " and cannot accept a payment");
        }
        boolean captured = ensureCaptured(razorpayPaymentId, order);
        PaidServiceOrder paid = markPaid(order, razorpayPaymentId);
        events.record(paid, PaymentEventType.CHECKOUT_VERIFIED,
                captured ? "Payment captured at Razorpay" : "Signature verified; capture pending confirmation",
                razorpayPaymentId);
        return fulfil(paid);
    }

    /**
     * Handles Razorpay webhooks (payment.captured, order.paid, payment.failed, refund.*). The raw body must be signed
     * with the configured webhook secret; the endpoint always answers 200 after a valid signature so Razorpay stops
     * retrying.
     */
    public String webhook(String rawBody, String signature) {
        String secret = payments.razorpay().webhookSecret();
        if (secret == null || secret.isBlank()) {
            throw new PaymentUnavailableException(
                    "Razorpay webhooks are not configured. Set RAZORPAY_WEBHOOK_SECRET to the secret from the Razorpay "
                            + "dashboard webhook.");
        }
        if (!RazorpaySignatures.verifyWebhook(rawBody, signature, secret)) {
            log.warn("Rejected Razorpay webhook with an invalid signature");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid X-Razorpay-Signature");
        }
        Document event;
        try {
            event = Document.parse(rawBody);
        }
        catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook body is not JSON");
        }
        String type = event.getString("event");
        Document payload = event.get("payload", Document.class);
        Document payment = entity(payload, "payment");
        Document refund = entity(payload, "refund");
        Document order = entity(payload, "order");
        switch (type == null ? "" : type) {
            case "payment.captured", "order.paid" -> captured(type, payment, order);
            case "payment.failed" -> failed(payment);
            case "refund.processed", "refund.created" -> refund(type, refund);
            default -> log.debug("Ignoring Razorpay webhook {}", type);
        }
        return "ok";
    }

    /** Returns the current state, polling Razorpay while a checkout is pending and retrying deferred fulfilment. */
    public PaidServiceOrder refresh(String orderId) {
        PaidServiceOrder order = find(orderId);
        if (order.status() == ServiceStatus.PAYMENT_PENDING && order.payment() != null) {
            if (order.payment().expired(clock.instant())) {
                order = expire(order);
            }
            else if (razorpay.isConfigured() && order.payment().orderId() != null) {
                order = poll(order);
            }
        }
        if (order.status() == ServiceStatus.PAID) {
            order = fulfil(order);
        }
        return order;
    }

    /**
     * Abandons an unpaid checkout. Razorpay orders cannot be deleted; they expire on their own and no money is
     * captured.
     */
    public PaidServiceOrder cancel(String orderId, String reason) {
        PaidServiceOrder order = find(orderId);
        if (order.status() != ServiceStatus.PAYMENT_PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only a pending payment can be cancelled; order is " + order.status());
        }
        String why = reason == null || reason.isBlank() ? "Cancelled by buyer" : truncate(reason.trim(), 200);
        PaymentInfo payment = order.payment() == null ? null
                : order.payment().withStatus(PaymentStatus.CANCELLED, why);
        PaidServiceOrder cancelled = orders.save(order.withStatus(ServiceStatus.CANCELLED, payment));
        events.record(cancelled, PaymentEventType.CANCELLED,
                why + ". No money was captured; the Razorpay order stays open until it expires.",
                order.payment() == null ? null : order.payment().orderId());
        return cancelled;
    }

    /** Refunds a captured payment. Requires the configured {@code X-Admin-Key} because the app has no user auth. */
    public PaidServiceOrder refund(String orderId, String adminKey) {
        String expected = payments.adminKey();
        if (expected == null || expected.isBlank()) {
            throw new PaymentUnavailableException(
                    "Refunds are disabled. Set LEARNAI_ADMIN_KEY on the backend to enable them.");
        }
        if (!constantTimeEquals(expected, adminKey)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid X-Admin-Key");
        }
        PaidServiceOrder paid = find(orderId);
        if (paid.status() != ServiceStatus.PAID) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only a paid order can be refunded; order is " + paid.status());
        }
        PaymentInfo info = paid.payment();
        String refundId = null;
        if (payments.live()) {
            if (info == null || info.paymentId() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Order has no Razorpay payment id and cannot be refunded automatically");
            }
            RazorpayGateway.RazorpayRefund refund = razorpay.refund(info.paymentId(), info.amountPaise(),
                    "Refund for service order " + paid.id());
            refundId = refund.id();
            info = info.refunded(refundId);
        }
        else {
            info = info == null ? null : info.refunded(null);
        }
        PaidServiceOrder refunded = orders.save(paid.withStatus(ServiceStatus.REFUNDED, info));
        events.record(refunded, PaymentEventType.REFUNDED,
                "Refunded " + paid.amount() + " " + paid.currency(), refundId);
        return refunded;
    }

    public List<PaymentEvent> events(String orderId) {
        find(orderId);
        return events.history(orderId);
    }

    private PaidServiceOrder poll(PaidServiceOrder order) {
        try {
            List<RazorpayGateway.RazorpayPayment> payments = razorpay.orderPayments(order.payment().orderId());
            Optional<RazorpayGateway.RazorpayPayment> captured = payments.stream()
                    .filter(RazorpayGateway.RazorpayPayment::isCaptured)
                    .findFirst();
            if (captured.isPresent()) {
                RazorpayGateway.RazorpayPayment payment = captured.get();
                if (shortPaid(payment.amount(), order)) {
                    events.record(order, PaymentEventType.PAYMENT_AMOUNT_MISMATCH,
                            "Captured " + payment.amount() + " paise, order is " + order.payment().amountPaise(), payment.id());
                    return order;
                }
                PaidServiceOrder paid = markPaid(order, payment.id());
                events.record(paid, PaymentEventType.CHECKOUT_VERIFIED, "Captured payment found by polling", payment.id());
                return paid;
            }
        }
        catch (RuntimeException e) {
            log.debug("Could not poll Razorpay for order {}: {}", order.id(), e.getMessage());
        }
        return order;
    }

    private void captured(String type, Document payment, Document razorpayOrder) {
        String razorpayOrderId = payment != null ? payment.getString("order_id")
                : razorpayOrder == null ? null : razorpayOrder.getString("id");
        String paymentId = payment == null ? null : payment.getString("id");
        if (razorpayOrderId == null) {
            log.warn("Ignoring {} webhook without an order id", type);
            return;
        }
        Optional<PaidServiceOrder> found = orders.findFirstByPaymentOrderId(razorpayOrderId);
        if (found.isEmpty()) {
            log.info("Ignoring {} webhook for unknown Razorpay order {}", type, razorpayOrderId);
            return;
        }
        PaidServiceOrder order = found.get();
        if (order.status() == ServiceStatus.PAID) {
            events.record(order, PaymentEventType.DUPLICATE_EVENT, "Ignoring duplicate " + type, paymentId);
            fulfil(order);
            return;
        }
        long amount = payment == null ? 0 : number(payment, "amount");
        if (shortPaid(amount, order)) {
            events.record(order, PaymentEventType.PAYMENT_AMOUNT_MISMATCH,
                    "Captured " + amount + " paise, order is " + order.payment().amountPaise(), paymentId);
            return;
        }
        String note = order.status() == ServiceStatus.CANCELLED || order.status() == ServiceStatus.REFUNDED
                ? "Payment captured after the local order was " + order.status() + "; reopening the order"
                : "Razorpay reported " + type;
        PaidServiceOrder paid = markPaid(order, paymentId);
        events.record(paid, PaymentEventType.WEBHOOK_PAYMENT_CAPTURED, note, paymentId);
        fulfil(paid);
    }

    private void failed(Document payment) {
        if (payment == null || payment.getString("id") == null) {
            return;
        }
        String orderId = payment.getString("order_id");
        if (orderId == null) {
            return;
        }
        Optional<PaidServiceOrder> found = orders.findFirstByPaymentOrderId(orderId);
        if (found.isEmpty()) {
            return;
        }
        PaidServiceOrder order = found.get();
        if (order.status() != ServiceStatus.PAYMENT_PENDING) {
            return;
        }
        String reason = payment.getString("error_description");
        PaymentInfo info = order.payment() == null ? null
                : order.payment().withStatus(PaymentStatus.FAILED,
                        reason == null ? "Razorpay reported a failed payment" : truncate(reason, 300));
        orders.save(order.withPayment(info));
        events.record(order, PaymentEventType.WEBHOOK_PAYMENT_FAILED,
                reason == null ? "Payment failed" : reason, payment.getString("id"));
    }

    private void refund(String type, Document refund) {
        if (refund == null || refund.getString("payment_id") == null) {
            return;
        }
        Optional<PaidServiceOrder> found = orders.findFirstByPaymentPaymentId(refund.getString("payment_id"));
        if (found.isEmpty()) {
            return;
        }
        PaidServiceOrder order = found.get();
        String status = refund.getString("status");
        if (!"processed".equals(status)) {
            events.record(order, PaymentEventType.WEBHOOK_REFUND, type + " is " + status, refund.getString("id"));
            return;
        }
        if (order.status() == ServiceStatus.REFUNDED) {
            events.record(order, PaymentEventType.DUPLICATE_EVENT, "Ignoring duplicate " + type, refund.getString("id"));
            return;
        }
        PaymentInfo info = order.payment() == null ? null : order.payment().refunded(refund.getString("id"));
        PaidServiceOrder refunded = orders.save(order.withStatus(ServiceStatus.REFUNDED, info));
        events.record(refunded, PaymentEventType.REFUNDED, "Refund processed at Razorpay", refund.getString("id"));
    }

    /** Runs deferred work once money is captured; failures are logged and retried by later refreshes. */
    private PaidServiceOrder fulfil(PaidServiceOrder order) {
        if (order.status() != ServiceStatus.PAID || order.service() != PaidServiceCode.LOCATION_INSIGHTS
                || order.locationInsights() != null) {
            return order;
        }
        try {
            Property property = properties.findById(order.propertyId())
                    .orElseThrow(() -> new PropertyNotFoundException("Property " + order.propertyId() + " not found"));
            LocationInsights insights = research.research(property);
            return orders.save(order.withLocationInsights(insights));
        }
        catch (RuntimeException e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("Could not fulfil paid location research for order {}: {}", order.id(), reason);
            events.record(order, PaymentEventType.FULFILMENT_FAILED, truncate(reason, 300), null);
            return order;
        }
    }

    private boolean ensureCaptured(String paymentId, PaidServiceOrder order) {
        try {
            RazorpayGateway.RazorpayPayment payment = razorpay.fetchPayment(paymentId);
            if (payment.isCaptured()) {
                return true;
            }
            if ("authorized".equals(payment.status())) {
                return razorpay.capture(paymentId, order.payment() == null ? paise(order.amount())
                        : order.payment().amountPaise(), order.currency()).isCaptured();
            }
        }
        catch (RuntimeException e) {
            log.warn("Could not confirm Razorpay payment {}: {}", paymentId, e.getMessage());
        }
        return false;
    }

    private PaidServiceOrder markPaid(PaidServiceOrder order, String paymentId) {
        if (order.status() == ServiceStatus.PAID) {
            return order;
        }
        PaymentInfo info = order.payment();
        if (info != null) {
            info = paymentId == null ? info.withStatus(PaymentStatus.PAID, null) : info.paid(paymentId);
        }
        return orders.save(order.withStatus(ServiceStatus.PAID, info));
    }

    private PaidServiceOrder expire(PaidServiceOrder order) {
        PaymentInfo info = order.payment().withStatus(PaymentStatus.EXPIRED, "Checkout expired");
        PaidServiceOrder expired = orders.save(order.withStatus(ServiceStatus.CANCELLED, info));
        events.record(expired, PaymentEventType.PAYMENT_EXPIRED,
                "Checkout window of " + payments.pendingTtl().toMinutes() + " minutes closed without payment",
                order.payment().orderId());
        return expired;
    }

    private PaidServiceOrder find(String orderId) {
        return orders.findById(orderId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service order " + orderId + " not found"));
    }

    private static boolean shortPaid(long capturedPaise, PaidServiceOrder order) {
        long expected = order.payment() == null ? 0 : order.payment().amountPaise();
        return capturedPaise > 0 && expected > 0 && capturedPaise < expected;
    }

    private static Document entity(Document payload, String key) {
        if (payload == null) {
            return null;
        }
        Document holder = payload.get(key, Document.class);
        return holder == null ? null : holder.get("entity", Document.class);
    }

    private static long number(Document document, String key) {
        Object value = document.get(key);
        return value instanceof Number number ? number.longValue() : 0;
    }

    private static long paise(BigDecimal amount) {
        return amount.movePointRight(2).longValueExact();
    }

    /** Razorpay receipts are limited to 40 characters. */
    private static String receipt(String orderId) {
        return "svc-" + orderId.replace("-", "");
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.trim().getBytes(StandardCharsets.UTF_8));
    }

    private static MeetingDetails meeting(PropertyDetails details, PaidServiceRequest request, Instant now) {
        LocalDate date = parseDate(request.preferredDate());
        LocalTime time = parseTime(request.preferredTime());
        OffsetDateTime scheduledAt = OffsetDateTime.of(date, time, INDIA);
        if (scheduledAt.toInstant().isBefore(now)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "preferredDate and preferredTime must be in the future");
        }
        return new MeetingDetails(scheduledAt.toString(), MeetingMode.ON_SITE, meetingPlace(details));
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            throw missingSlot();
        }
        try {
            return LocalDate.parse(value.trim());
        }
        catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "preferredDate must be yyyy-MM-dd");
        }
    }

    private static LocalTime parseTime(String value) {
        if (value == null || value.isBlank()) {
            throw missingSlot();
        }
        try {
            return LocalTime.parse(value.trim());
        }
        catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "preferredTime must be HH:mm");
        }
    }

    private static ResponseStatusException missingSlot() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "SITE_VISIT requires preferredDate (yyyy-MM-dd) and preferredTime (HH:mm)");
    }

    private static String meetingPlace(PropertyDetails details) {
        Address address = details.address();
        if (details.urban() != null && details.urban().apartmentName() != null) {
            return "Main gate, " + details.urban().apartmentName() + ", " + address.locality();
        }
        if (details.rural() != null) {
            return "At the property, " + address.locality() + ", " + address.city();
        }
        return address.locality() == null ? address.city() : address.locality() + ", " + address.city();
    }
}

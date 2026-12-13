package com.learnai.property;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.learnai.payments.PaymentUnavailableException;
import com.learnai.payments.PaymentsProperties;
import com.learnai.payments.RazorpayGateway;
import com.learnai.payments.RazorpaySignatures;
import com.learnai.research.LocationResearchService;
import com.learnai.research.ResearchNotConfiguredException;
import com.learnai.research.WebSource;

class PropertyServiceOrdersTest {

    private static final Instant NOW = Instant.parse("2026-11-18T10:00:00Z");
    private static final String KEY_SECRET = "test_secret";
    private static final String WEBHOOK_SECRET = "webhook_secret";

    private final PropertyRepository properties = mock(PropertyRepository.class);
    private final ServiceOrderRepository orders = mock(ServiceOrderRepository.class);
    private final LocationResearchService research = mock(LocationResearchService.class);
    private final RazorpayGateway razorpay = mock(RazorpayGateway.class);
    private final PaymentEventLog events = mock(PaymentEventLog.class);
    private final AtomicReference<PaidServiceOrder> lastSaved = new AtomicReference<>();

    private final PropertyServiceOrders simulated = service(PaymentsProperties.Mode.SIMULATED, NOW, "admin-secret");
    private final PropertyServiceOrders live = service(PaymentsProperties.Mode.RAZORPAY, NOW, "admin-secret");

    PropertyServiceOrdersTest() {
        when(orders.save(any(PaidServiceOrder.class))).thenAnswer(inv -> {
            PaidServiceOrder order = inv.getArgument(0);
            lastSaved.set(order);
            return order;
        });
        when(orders.findFirstByPaymentOrderId(any()))
                .thenAnswer(inv -> Optional.ofNullable(lastSaved.get()));
        when(orders.findFirstByPaymentPaymentId(any()))
                .thenAnswer(inv -> Optional.ofNullable(lastSaved.get()));
        when(orders.findById(any())).thenAnswer(inv -> Optional.ofNullable(lastSaved.get()));
        when(properties.findById(any())).thenReturn(Optional.of(new Property("p1",
                PropertyFixtures.urbanFlat().normalized(), PropertyStatus.AVAILABLE, PropertySource.FORM, null, null,
                NOW, null, null)));
        when(razorpay.isConfigured()).thenReturn(true);
        when(razorpay.keyId()).thenReturn("rzp_test_key");
        when(razorpay.createOrder(anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(new RazorpayGateway.RazorpayOrder("order_1", "created", 19900, "INR", "svc-1"));
    }

    private PropertyServiceOrders service(PaymentsProperties.Mode mode, Instant now, String adminKey) {
        PaymentsProperties properties = new PaymentsProperties(mode,
                new PaymentsProperties.Razorpay(mode == PaymentsProperties.Mode.RAZORPAY ? "rzp_test_key" : "",
                        mode == PaymentsProperties.Mode.RAZORPAY ? KEY_SECRET : "",
                        mode == PaymentsProperties.Mode.RAZORPAY ? WEBHOOK_SECRET : "", "INR"),
                new PaymentsProperties.Mcp(true, "docker", List.of(), "profile", Duration.ofSeconds(5)),
                Duration.ofMinutes(30), "Dealer Free Properties", adminKey);
        return new PropertyServiceOrders(this.properties, orders, research, razorpay, properties, events,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private static PaidServiceRequest buyer() {
        return new PaidServiceRequest("Neha Singh", "neha@example.com", null, null);
    }

    @Test
    void contactUnlockReturnsFullContactAndAddress() {
        PaidServiceOrder order = simulated.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        assertThat(order.service()).isEqualTo(PaidServiceCode.CONTACT_UNLOCK);
        assertThat(order.amount()).isEqualByComparingTo("199");
        assertThat(order.currency()).isEqualTo("INR");
        assertThat(order.status()).isEqualTo(ServiceStatus.PAID);
        assertThat(order.sellerContact()).isEqualTo("+91 98100 00001");
        assertThat(order.fullAddress().street()).isEqualTo("12 MG Road");
        assertThat(order.fullAddress().postalCode()).isEqualTo("411001");
        assertThat(order.verification()).isNull();
        assertThat(order.meeting()).isNull();
        assertThat(order.buyerName()).isEqualTo("Neha Singh");
        assertThat(order.payment().provider()).isEqualTo("SIMULATED");
        verify(events).record(order, PaymentEventType.SIMULATED_PAYMENT, "Simulated payment of 199 INR", null);
    }

    @Test
    void documentVerificationReturnsVerifiedReport() {
        PaidServiceOrder order = simulated.order("p1", PaidServiceCode.DOCUMENT_VERIFICATION, buyer());

        assertThat(order.amount()).isEqualByComparingTo("499");
        assertThat(order.verification().status()).isEqualTo(VerificationStatus.VERIFIED);
        assertThat(order.verification().verifiedAt()).isEqualTo(NOW);
        assertThat(order.verification().summary()).contains("Title deed");
        assertThat(order.sellerContact()).isNull();
    }

    @Test
    void siteVisitBooksIndianTimeSlot() {
        PaidServiceOrder order = simulated.order("p1", PaidServiceCode.SITE_VISIT,
                new PaidServiceRequest("Neha Singh", "neha@example.com", "2026-11-20", "11:30"));

        assertThat(order.amount()).isEqualByComparingTo("199");
        assertThat(order.meeting().scheduledAt()).isEqualTo("2026-11-20T11:30+05:30");
        assertThat(order.meeting().mode()).isEqualTo(MeetingMode.ON_SITE);
        assertThat(order.meeting().place()).isEqualTo("Main gate, Lotus Residency, Koregaon Park");
    }

    @Test
    void siteVisitRequiresACompleteFutureSlot() {
        assertThatThrownBy(() -> simulated.order("p1", PaidServiceCode.SITE_VISIT,
                new PaidServiceRequest("Neha", "neha@example.com", null, null)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));

        assertThatThrownBy(() -> simulated.order("p1", PaidServiceCode.SITE_VISIT,
                new PaidServiceRequest("Neha", "neha@example.com", "2026-11-17", "11:30")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));

        verify(orders, never()).save(any());
    }

    @Test
    void soldListingCannotOrderAService() {
        when(properties.findById("p1")).thenReturn(Optional.of(new Property("p1",
                PropertyFixtures.urbanFlat().normalized(), PropertyStatus.SOLD, PropertySource.FORM, null, null,
                NOW, NOW, "purchase-1")));

        assertThatThrownBy(() -> simulated.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer()))
                .isInstanceOf(PropertyNotAvailableException.class);
        verify(orders, never()).save(any());
    }

    @Test
    void unknownListingIsNotFound() {
        when(properties.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> simulated.order("missing", PaidServiceCode.CONTACT_UNLOCK, buyer()))
                .isInstanceOf(PropertyNotFoundException.class);
    }

    @Test
    void locationInsightsReturnsTheLiveResearchReport() {
        when(research.research(any(Property.class))).thenReturn(insights());

        PaidServiceOrder order = simulated.order("p1", PaidServiceCode.LOCATION_INSIGHTS, buyer());

        assertThat(order.service()).isEqualTo(PaidServiceCode.LOCATION_INSIGHTS);
        assertThat(order.amount()).isEqualByComparingTo("799");
        assertThat(order.locationInsights()).isEqualTo(insights());
        assertThat(order.locationInsights().recommendation()).isEqualTo(LocationRecommendation.BUY);
        assertThat(order.sellerContact()).isNull();
        assertThat(order.verification()).isNull();
        verify(research).research(any(Property.class));
    }

    @Test
    void locationInsightsWithoutASearchKeyFailsWithoutCharging() {
        when(research.research(any(Property.class)))
                .thenThrow(new ResearchNotConfiguredException("Set TAVILY_API_KEY"));

        assertThatThrownBy(() -> simulated.order("p1", PaidServiceCode.LOCATION_INSIGHTS, buyer()))
                .isInstanceOf(ResearchNotConfiguredException.class);
        verify(orders, never()).save(any());
    }

    @Test
    void liveOrderWaitsForPaymentAndHidesTheBenefits() {
        PaidServiceOrder order = live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        assertThat(order.status()).isEqualTo(ServiceStatus.PAYMENT_PENDING);
        assertThat(order.payment().provider()).isEqualTo("RAZORPAY");
        assertThat(order.payment().orderId()).isEqualTo("order_1");
        assertThat(order.payment().keyId()).isEqualTo("rzp_test_key");
        assertThat(order.payment().amountPaise()).isEqualTo(19900);
        assertThat(order.payment().status()).isEqualTo(PaymentStatus.CREATED);
        assertThat(order.payment().expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
        assertThat(order.sellerContact()).isEqualTo("+91 98100 00001");

        PaidServiceOrder view = order.publicView();
        assertThat(view.sellerContact()).isNull();
        assertThat(view.fullAddress()).isNull();
        verify(razorpay).createOrder(19900, "INR", "svc-" + order.id().replace("-", ""),
                PaidServiceCode.CONTACT_UNLOCK.label());
        verify(events).record(order, PaymentEventType.ORDER_CREATED, "Razorpay checkout created", "order_1");
    }

    @Test
    void liveOrderFailsClearlyWhenRazorpayIsUnconfigured() {
        when(razorpay.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer()))
                .isInstanceOf(PaymentUnavailableException.class)
                .hasMessageContaining("Razorpay is not configured");
        verify(orders, never()).save(any());
    }

    @Test
    void checkoutVerificationCapturesAndReleasesTheService() {
        PaidServiceOrder pending = live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());
        when(razorpay.fetchPayment("pay_1"))
                .thenReturn(new RazorpayGateway.RazorpayPayment("pay_1", "order_1", "captured", 19900, true));

        PaidServiceOrder paid = live.verify("order_1", "pay_1",
                RazorpaySignatures.checkoutSignature("order_1", "pay_1", KEY_SECRET));

        assertThat(paid.id()).isEqualTo(pending.id());
        assertThat(paid.status()).isEqualTo(ServiceStatus.PAID);
        assertThat(paid.payment().paymentId()).isEqualTo("pay_1");
        assertThat(paid.payment().status()).isEqualTo(PaymentStatus.PAID);
        assertThat(paid.publicView().sellerContact()).isEqualTo("+91 98100 00001");
        verify(events).record(any(PaidServiceOrder.class), eq(PaymentEventType.CHECKOUT_VERIFIED),
                eq("Payment captured at Razorpay"), eq("pay_1"));
    }

    @Test
    void checkoutVerificationRejectsABadSignature() {
        live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        assertThatThrownBy(() -> live.verify("order_1", "pay_1", "deadbeef"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(lastSaved.get().status()).isEqualTo(ServiceStatus.PAYMENT_PENDING);
        verify(events).record(any(PaidServiceOrder.class), eq(PaymentEventType.CHECKOUT_SIGNATURE_INVALID),
                anyString(), eq("pay_1"));
    }

    @Test
    void authorizedPaymentIsCapturedBeforeFulfilment() {
        live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());
        when(razorpay.fetchPayment("pay_1"))
                .thenReturn(new RazorpayGateway.RazorpayPayment("pay_1", "order_1", "authorized", 19900, false));
        when(razorpay.capture("pay_1", 19900, "INR"))
                .thenReturn(new RazorpayGateway.RazorpayPayment("pay_1", "order_1", "captured", 19900, true));

        PaidServiceOrder paid = live.verify("order_1", "pay_1",
                RazorpaySignatures.checkoutSignature("order_1", "pay_1", KEY_SECRET));

        assertThat(paid.status()).isEqualTo(ServiceStatus.PAID);
        verify(razorpay).capture("pay_1", 19900, "INR");
    }

    @Test
    void pendingOrderCanBeCancelledWithAnAuditEvent() {
        PaidServiceOrder pending = live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        PaidServiceOrder cancelled = live.cancel(pending.id(), "Buyer changed their mind");

        assertThat(cancelled.status()).isEqualTo(ServiceStatus.CANCELLED);
        assertThat(cancelled.payment().status()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(cancelled.payment().failureReason()).isEqualTo("Buyer changed their mind");
        verify(events).record(eq(cancelled), eq(PaymentEventType.CANCELLED), anyString(), eq("order_1"));
    }

    @Test
    void paidOrderCannotBeCancelled() {
        PaidServiceOrder paid = simulated.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        assertThatThrownBy(() -> simulated.cancel(paid.id(), "too late"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void expiredCheckoutIsClosedOnRefresh() {
        PaidServiceOrder pending = live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());
        PaymentsProperties properties = new PaymentsProperties(PaymentsProperties.Mode.RAZORPAY,
                new PaymentsProperties.Razorpay("rzp_test_key", KEY_SECRET, WEBHOOK_SECRET, "INR"),
                new PaymentsProperties.Mcp(true, "docker", List.of(), "profile", Duration.ofSeconds(5)),
                Duration.ofMinutes(30), "Dealer Free Properties", "");
        PropertyServiceOrders later = new PropertyServiceOrders(this.properties, orders, research, razorpay, properties,
                events, Clock.fixed(NOW.plus(Duration.ofMinutes(31)), ZoneOffset.UTC));

        PaidServiceOrder refreshed = later.refresh(pending.id());

        assertThat(refreshed.status()).isEqualTo(ServiceStatus.CANCELLED);
        assertThat(refreshed.payment().status()).isEqualTo(PaymentStatus.EXPIRED);
        verify(events).record(eq(refreshed), eq(PaymentEventType.PAYMENT_EXPIRED), anyString(), eq("order_1"));
    }

    @Test
    void refreshFindsACapturedPaymentAndRunsDeferredResearch() {
        when(research.research(any(Property.class))).thenReturn(insights());
        PaidServiceOrder pending = live.order("p1", PaidServiceCode.LOCATION_INSIGHTS, buyer());
        assertThat(pending.locationInsights()).isNull();
        verify(research, never()).research(any(Property.class));

        when(razorpay.orderPayments("order_1")).thenReturn(List.of(
                new RazorpayGateway.RazorpayPayment("pay_1", "order_1", "captured", 79900, true)));

        PaidServiceOrder paid = live.refresh(pending.id());

        assertThat(paid.status()).isEqualTo(ServiceStatus.PAID);
        assertThat(paid.payment().paymentId()).isEqualTo("pay_1");
        assertThat(paid.locationInsights()).isEqualTo(insights());
        verify(research).research(any(Property.class));
    }

    @Test
    void webhookCapturesACheckoutWithoutTheBrowser() throws Exception {
        PaidServiceOrder pending = live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());
        String body = """
                {"event":"payment.captured","payload":{"payment":{"entity":{
                "id":"pay_1","order_id":"order_1","amount":19900,"status":"captured"}}}}""";

        String result = live.webhook(body, hmac(body, WEBHOOK_SECRET));

        assertThat(result).isEqualTo("ok");
        assertThat(lastSaved.get().id()).isEqualTo(pending.id());
        assertThat(lastSaved.get().status()).isEqualTo(ServiceStatus.PAID);
        assertThat(lastSaved.get().payment().paymentId()).isEqualTo("pay_1");
        verify(events).record(any(PaidServiceOrder.class), eq(PaymentEventType.WEBHOOK_PAYMENT_CAPTURED),
                anyString(), eq("pay_1"));
    }

    @Test
    void webhookRejectsAnInvalidSignature() {
        live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        assertThatThrownBy(() -> live.webhook("{\"event\":\"payment.captured\"}", "bad"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
    }

    @Test
    void webhookIsUnavailableWithoutASecret() {
        PaymentsProperties properties = new PaymentsProperties(PaymentsProperties.Mode.RAZORPAY,
                new PaymentsProperties.Razorpay("rzp_test_key", KEY_SECRET, "", "INR"),
                new PaymentsProperties.Mcp(true, "docker", List.of(), "profile", Duration.ofSeconds(5)),
                Duration.ofMinutes(30), "Dealer Free Properties", "");
        PropertyServiceOrders noWebhook = new PropertyServiceOrders(this.properties, orders, research, razorpay,
                properties, events, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> noWebhook.webhook("{}", "sig"))
                .isInstanceOf(PaymentUnavailableException.class)
                .hasMessageContaining("RAZORPAY_WEBHOOK_SECRET");
    }

    @Test
    void simulatedRefundRequiresTheAdminKey() {
        PaidServiceOrder paid = simulated.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        assertThatThrownBy(() -> simulated.refund(paid.id(), "wrong"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(403));

        PaidServiceOrder refunded = simulated.refund(paid.id(), "admin-secret");
        assertThat(refunded.status()).isEqualTo(ServiceStatus.REFUNDED);
        assertThat(refunded.payment().status()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(refunded.publicView().sellerContact()).isNull();
        verify(events).record(eq(refunded), eq(PaymentEventType.REFUNDED), anyString(), eq(null));
    }

    @Test
    void liveRefundGoesThroughRazorpay() {
        PaidServiceOrder paid = verifyAfterPaying();
        when(razorpay.refund("pay_1", 19900, "Refund for service order " + paid.id()))
                .thenReturn(new RazorpayGateway.RazorpayRefund("rfnd_1", "pay_1", "processed", 19900));

        PaidServiceOrder refunded = live.refund(paid.id(), "admin-secret");

        assertThat(refunded.status()).isEqualTo(ServiceStatus.REFUNDED);
        assertThat(refunded.payment().refundId()).isEqualTo("rfnd_1");
        verify(razorpay).refund("pay_1", 19900, "Refund for service order " + paid.id());
    }

    @Test
    void refundIsDisabledWithoutAnAdminKey() {
        PaymentsProperties properties = new PaymentsProperties(PaymentsProperties.Mode.SIMULATED,
                new PaymentsProperties.Razorpay("", "", "", "INR"),
                new PaymentsProperties.Mcp(true, "docker", List.of(), "profile", Duration.ofSeconds(5)),
                Duration.ofMinutes(30), "Dealer Free Properties", "");
        PropertyServiceOrders noAdmin = new PropertyServiceOrders(this.properties, orders, research, razorpay,
                properties, events, Clock.fixed(NOW, ZoneOffset.UTC));
        PaidServiceOrder paid = noAdmin.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());

        assertThatThrownBy(() -> noAdmin.refund(paid.id(), "anything"))
                .isInstanceOf(PaymentUnavailableException.class)
                .hasMessageContaining("LEARNAI_ADMIN_KEY");
    }

    private PaidServiceOrder verifyAfterPaying() {
        live.order("p1", PaidServiceCode.CONTACT_UNLOCK, buyer());
        when(razorpay.fetchPayment("pay_1"))
                .thenReturn(new RazorpayGateway.RazorpayPayment("pay_1", "order_1", "captured", 19900, true));
        return live.verify("order_1", "pay_1",
                RazorpaySignatures.checkoutSignature("order_1", "pay_1", KEY_SECRET));
    }

    private static LocationInsights insights() {
        return new LocationInsights("Koregaon Park, Pune, Maharashtra, India", NOW, LocationRecommendation.BUY, 78,
                "Metro line 3 is approved and should lift demand.",
                List.of(new LocationKpi("transport", "Transport and connectivity", KpiImpact.POSITIVE,
                        "Pune Metro line 3 approved near the locality.",
                        List.of(new WebSource("Metro line 3 approved", "https://pune.gov.in/metro-3",
                                "Pune Metro line 3 approved for Koregaon Park.", "2026-11-01")))),
                List.of());
    }

    private static String hmac(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}

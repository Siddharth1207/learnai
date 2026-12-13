package com.learnai.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.learnai.property.PaidServiceOrder;
import com.learnai.property.PaymentEvent;
import com.learnai.property.PropertyServiceOrders;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/**
 * Razorpay checkout lifecycle for paid services: browser verification, signed webhooks, status polling for the UI,
 * cancellation and admin refunds. Money-bearing responses release the paid-service benefits only when the order is
 * PAID.
 */
@RestController
@RequestMapping("/api/payments")
@Validated
public class PaymentController {

    private final PropertyServiceOrders orders;

    public PaymentController(PropertyServiceOrders orders) {
        this.orders = orders;
    }

    /** Called by the Angular page with the ids Razorpay Checkout hands back after a successful payment. */
    @PostMapping(path = "/razorpay/verify", consumes = MediaType.APPLICATION_JSON_VALUE)
    public PaidServiceOrder verify(@Valid @RequestBody RazorpayVerification request) {
        return orders.verify(request.razorpayOrderId(), request.razorpayPaymentId(), request.razorpaySignature())
                .publicView();
    }

    /**
     * Razorpay webhook (configure the URL in the dashboard and the same secret as RAZORPAY_WEBHOOK_SECRET). Handles
     * payment.captured, order.paid, payment.failed and refund.* events.
     */
    @PostMapping("/razorpay/webhook")
    public String webhook(@RequestBody String body,
            @RequestHeader(name = "X-Razorpay-Signature", required = false) String signature) {
        return orders.webhook(body, signature);
    }

    /** Current order state; polls Razorpay and fulfils deferred work (location research) when payment is captured. */
    @GetMapping("/orders/{id}")
    public PaidServiceOrder order(@PathVariable String id) {
        return orders.refresh(id).publicView();
    }

    /** Abandons an unpaid checkout and records who cancelled it. */
    @PostMapping(path = "/orders/{id}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    public PaidServiceOrder cancel(@PathVariable String id, @RequestBody(required = false) CancelPayment request) {
        return orders.cancel(id, request == null ? null : request.reason()).publicView();
    }

    /** Admin-only refund of a captured payment; requires the X-Admin-Key header that matches LEARNAI_ADMIN_KEY. */
    @PostMapping(path = "/orders/{id}/refund", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    public PaidServiceOrder refund(@PathVariable String id,
            @RequestHeader(name = "X-Admin-Key", required = false) String adminKey) {
        return orders.refund(id, adminKey).publicView();
    }

    /** Audit trail of the order: checkout created, verified, failed, cancelled, refunded or expired. */
    @GetMapping("/orders/{id}/events")
    public List<PaymentEvent> events(@PathVariable String id) {
        return orders.events(id);
    }

    /** Ids produced by Razorpay Checkout's {@code handler} callback. */
    public record RazorpayVerification(
            @NotBlank String razorpayOrderId,
            @NotBlank String razorpayPaymentId,
            @NotBlank String razorpaySignature) {
    }

    public record CancelPayment(String reason) {
    }
}

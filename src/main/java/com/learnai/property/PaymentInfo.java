package com.learnai.property;

import java.math.BigDecimal;
import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Razorpay checkout data attached to a paid-service order.
 *
 * @param provider {@code RAZORPAY} for a real checkout, {@code SIMULATED} for demo payments
 * @param orderId Razorpay order id ({@code order_...}); null for simulated payments
 * @param paymentId Razorpay payment id ({@code pay_...}) once the buyer has paid
 * @param keyId public Razorpay key id used by Razorpay Checkout in the browser
 * @param amountPaise amount in paise, as required by Razorpay
 * @param expiresAt when the pending checkout stops being offered
 * @param failureReason why a payment failed or was cancelled
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentInfo(
        String provider,
        String orderId,
        String paymentId,
        String refundId,
        String keyId,
        long amountPaise,
        String currency,
        PaymentStatus status,
        String checkoutName,
        Instant createdAt,
        Instant expiresAt,
        String failureReason) {

    public static PaymentInfo simulated(BigDecimal amount, String currency, String checkoutName, Instant now) {
        PaymentInfo info = new PaymentInfo("SIMULATED", null, null, null, null, paise(amount), currency,
                PaymentStatus.PAID, checkoutName, now, now, null);
        return info;
    }

    public static PaymentInfo created(String orderId, String keyId, BigDecimal amount, String currency,
            String checkoutName, Instant now, Instant expiresAt) {
        return new PaymentInfo("RAZORPAY", orderId, null, null, keyId, paise(amount), currency, PaymentStatus.CREATED,
                checkoutName, now, expiresAt, null);
    }

    public PaymentInfo withStatus(PaymentStatus next, String reason) {
        return new PaymentInfo(provider, orderId, paymentId, refundId, keyId, amountPaise, currency, next, checkoutName,
                createdAt, expiresAt, reason);
    }

    public PaymentInfo paid(String razorpayPaymentId) {
        return new PaymentInfo(provider, orderId, razorpayPaymentId, refundId, keyId, amountPaise, currency,
                PaymentStatus.PAID, checkoutName, createdAt, expiresAt, null);
    }

    public PaymentInfo refunded(String razorpayRefundId) {
        return new PaymentInfo(provider, orderId, paymentId, razorpayRefundId, keyId, amountPaise, currency,
                PaymentStatus.REFUNDED, checkoutName, createdAt, expiresAt, null);
    }

    public boolean expired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    private static long paise(BigDecimal amount) {
        return amount == null ? 0 : amount.movePointRight(2).longValueExact();
    }
}

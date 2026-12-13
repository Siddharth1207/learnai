package com.learnai.property;

/** State of a paid-service order. */
public enum ServiceStatus {
    /** Payment captured; the service result is included in the order response. */
    PAID,
    /** A Razorpay checkout was created and the buyer has not paid yet. */
    PAYMENT_PENDING,
    /** The checkout was abandoned, expired or failed; no money is held. */
    CANCELLED,
    /** Money was refunded through Razorpay; the service result is hidden again. */
    REFUNDED,
    /** The payment could not be started; the order is kept for audit only. */
    FAILED,
    /** Order registered, waiting for an external provider (e.g. a real payment gateway). */
    REQUESTED
}

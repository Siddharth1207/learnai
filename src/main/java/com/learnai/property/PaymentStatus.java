package com.learnai.property;

/** State of the payment behind a paid-service order. */
public enum PaymentStatus {
    /** A Razorpay order was created and the checkout is waiting for the buyer. */
    CREATED,
    /** Money was captured (or the order is a simulated demo payment). */
    PAID,
    /** The payment attempt failed; the buyer can retry while the checkout is open. */
    FAILED,
    /** The buyer or the checkout abandoned the payment before it was captured. */
    CANCELLED,
    /** The checkout window closed without a captured payment. */
    EXPIRED,
    /** Money was returned; the paid-service benefits are revoked. */
    REFUNDED
}

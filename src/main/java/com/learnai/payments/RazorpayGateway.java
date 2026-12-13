package com.learnai.payments;

import java.util.List;

/**
 * Razorpay operations needed by the paid services. Implemented on top of the MCP server so no Razorpay SDK, API keys
 * or HTTP client live in this application beyond checkout signature verification.
 */
public interface RazorpayGateway {

    /** True when the gateway can be called (live mode with Key ID + Key Secret and MCP enabled). */
    boolean isConfigured();

    /** Public key id given to Razorpay Checkout in the browser. */
    String keyId();

    RazorpayOrder createOrder(long amountPaise, String currency, String receipt, String description);

    RazorpayOrder fetchOrder(String orderId);

    RazorpayPayment fetchPayment(String paymentId);

    /** Payments attempted against an order, newest first when Razorpay returns them that way. */
    List<RazorpayPayment> orderPayments(String orderId);

    RazorpayPayment capture(String paymentId, long amountPaise, String currency);

    RazorpayRefund refund(String paymentId, long amountPaise, String notes);

    record RazorpayOrder(String id, String status, long amount, String currency, String receipt) {
    }

    record RazorpayPayment(String id, String orderId, String status, long amount, boolean captured) {

        public boolean isCaptured() {
            return captured || "captured".equals(status);
        }
    }

    record RazorpayRefund(String id, String paymentId, String status, long amount) {
    }
}

package com.learnai.payments;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RazorpaySignaturesTest {

    @Test
    void verifiesAStableSignature() {
        String signature = RazorpaySignatures.checkoutSignature("order_1", "pay_1", "secret");

        // HMAC-SHA256("order_1|pay_1", "secret"), lower-case hex, computed independently with Node's crypto.
        assertThat(signature).isEqualTo("52115a0d3400de9e86aade1f1b6eba9e8974604f4e267a9e9a16633a4c8dd2cb");
        assertThat(RazorpaySignatures.verifyCheckout("order_1", "pay_1", signature, "secret")).isTrue();
        assertThat(RazorpaySignatures.verifyCheckout("order_1", "pay_1", signature.toUpperCase(), "secret")).isTrue();
        assertThat(RazorpaySignatures.verifyCheckout("order_1", "pay_2", signature, "secret")).isFalse();
        assertThat(RazorpaySignatures.verifyCheckout("order_1", "pay_1", signature, "other-secret")).isFalse();
    }

    @Test
    void verifiesAWebhookBody() {
        String body = "{\"event\":\"payment.captured\"}";
        String signature = RazorpaySignatures.hmacSha256(body, "hook-secret");

        assertThat(RazorpaySignatures.verifyWebhook(body, signature, "hook-secret")).isTrue();
        assertThat(RazorpaySignatures.verifyWebhook(body + " ", signature, "hook-secret")).isFalse();
        assertThat(RazorpaySignatures.verifyWebhook(body, signature, "")).isFalse();
        assertThat(RazorpaySignatures.verifyWebhook("", signature, "hook-secret")).isFalse();
    }

    @Test
    void blankInputsNeverVerify() {
        assertThat(RazorpaySignatures.verifyCheckout(null, "pay_1", "sig", "secret")).isFalse();
        assertThat(RazorpaySignatures.verifyCheckout("order_1", null, "sig", "secret")).isFalse();
        assertThat(RazorpaySignatures.verifyCheckout("order_1", "pay_1", " ", "secret")).isFalse();
        assertThat(RazorpaySignatures.verifyCheckout("order_1", "pay_1", "sig", null)).isFalse();
    }
}

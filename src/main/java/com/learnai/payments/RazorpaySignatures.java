package com.learnai.payments;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Razorpay signature checks. Checkout signs {@code orderId|paymentId}; webhooks sign the raw request body.
 * See <a href="https://razorpay.com/docs/payments/payment-gateway/web-integration/standard/build-integration/">Razorpay
 * docs</a>.
 */
public final class RazorpaySignatures {

    private RazorpaySignatures() {
    }

    public static String checkoutSignature(String orderId, String paymentId, String keySecret) {
        return hmacSha256(orderId + "|" + paymentId, keySecret);
    }

    public static boolean verifyCheckout(String orderId, String paymentId, String signature, String keySecret) {
        if (blank(orderId) || blank(paymentId) || blank(signature) || blank(keySecret)) {
            return false;
        }
        return constantTimeEquals(checkoutSignature(orderId, paymentId, keySecret), signature);
    }

    public static boolean verifyWebhook(String rawBody, String signature, String webhookSecret) {
        if (blank(rawBody) || blank(signature) || blank(webhookSecret)) {
            return false;
        }
        return constantTimeEquals(hmacSha256(rawBody, webhookSecret), signature);
    }

    static String hmacSha256(String message, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException | java.security.InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 is unavailable", e);
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(expected.toLowerCase().getBytes(StandardCharsets.US_ASCII),
                actual.trim().toLowerCase().getBytes(StandardCharsets.US_ASCII));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

package com.learnai.payments;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Payment configuration. {@link Mode#RAZORPAY} charges through the Razorpay MCP server from the Docker MCP Toolkit
 * and requires a Key ID + Key Secret; {@link Mode#SIMULATED} keeps the old local demo behaviour and marks orders PAID
 * without money moving.
 *
 * @param pendingTtl how long a Razorpay checkout stays open before the local order is marked expired
 * @param merchantName shown in the Razorpay Checkout window
 * @param adminKey X-Admin-Key required by the refund endpoint; refunds are disabled when blank
 */
@ConfigurationProperties(prefix = "learnai.payments")
public record PaymentsProperties(
        @DefaultValue("razorpay") Mode mode,
        @DefaultValue Razorpay razorpay,
        @DefaultValue Mcp mcp,
        @DefaultValue("PT30M") Duration pendingTtl,
        @DefaultValue("Dealer Free Properties") String merchantName,
        @DefaultValue("") String adminKey) {

    public enum Mode {
        RAZORPAY,
        SIMULATED
    }

    /**
     * @param keyId public Razorpay key id, also sent to Razorpay Checkout in the UI
     * @param keySecret used to verify the checkout signature; never sent to the UI
     * @param webhookSecret HMAC secret configured for the webhook URL in the Razorpay dashboard
     */
    public record Razorpay(
            @DefaultValue("") String keyId,
            @DefaultValue("") String keySecret,
            @DefaultValue("") String webhookSecret,
            @DefaultValue("INR") String currency) {
    }

    /**
     * @param enabled false skips the Docker gateway entirely (tests, environments without Docker)
     * @param command the docker CLI; override for tests
     * @param args optional command arguments; blank uses {@code mcp gateway run --profile <profile>}
     * @param profile Docker MCP Toolkit profile that contains the Razorpay server
     */
    public record Mcp(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("docker") String command,
            @DefaultValue List<String> args,
            @DefaultValue("profile") String profile,
            @DefaultValue("PT60S") Duration timeout) {
    }

    public boolean live() {
        return mode == Mode.RAZORPAY;
    }

    public boolean configured() {
        return live() && mcp.enabled() && !razorpay.keyId().isBlank() && !razorpay.keySecret().isBlank();
    }
}

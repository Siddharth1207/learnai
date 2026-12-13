package com.learnai.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class DockerMcpToolClientTest {

    private DockerMcpToolClient client;

    @AfterEach
    void stop() {
        if (client != null) {
            client.close();
        }
    }

    @Test
    void initializesTheGatewayAndCallsATool() {
        client = clientWithFakeGateway();

        Document order = client.call("create_order", new Document("amount", 19900).append("currency", "INR"));

        assertThat(order.getString("id")).isEqualTo("order_fake");
        assertThat(order.getString("status")).isEqualTo("created");
        assertThat(((Number) order.get("amount")).longValue()).isEqualTo(19900);
    }

    @Test
    void surfacesToolErrors() {
        client = clientWithFakeGateway();

        assertThatThrownBy(() -> client.call("fail", new Document()))
                .isInstanceOf(PaymentUnavailableException.class)
                .hasMessageContaining("amount must be at least 100 paise");
    }

    @Test
    void reportsAMissingGatewayCommand() {
        PaymentsProperties properties = properties("definitely-not-a-real-docker-binary", List.of());
        client = new DockerMcpToolClient(properties);

        assertThatThrownBy(() -> client.call("create_order", new Document()))
                .isInstanceOf(PaymentUnavailableException.class)
                .hasMessageContaining("Razorpay MCP call create_order failed");
    }

    private static DockerMcpToolClient clientWithFakeGateway() {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String> args = List.of("-cp", System.getProperty("java.class.path"),
                FakeMcpGateway.class.getName());
        return new DockerMcpToolClient(properties(java, args));
    }

    private static PaymentsProperties properties(String command, List<String> args) {
        return new PaymentsProperties(PaymentsProperties.Mode.RAZORPAY,
                new PaymentsProperties.Razorpay("rzp_test_key", "test_secret", "", "INR"),
                new PaymentsProperties.Mcp(true, command, args, "profile", Duration.ofSeconds(20)),
                Duration.ofMinutes(30), "Dealer Free Properties", "");
    }
}

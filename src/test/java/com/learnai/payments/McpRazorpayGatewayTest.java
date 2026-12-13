package com.learnai.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class McpRazorpayGatewayTest {

    private final McpToolClient client = mock(McpToolClient.class);
    private final PaymentsProperties properties = new PaymentsProperties(PaymentsProperties.Mode.RAZORPAY,
            new PaymentsProperties.Razorpay("rzp_test_key", "test_secret", "hook_secret", "INR"),
            new PaymentsProperties.Mcp(true, "docker", List.of(), "profile", Duration.ofSeconds(5)),
            Duration.ofMinutes(30), "Dealer Free Properties", "");
    private final McpRazorpayGateway gateway = new McpRazorpayGateway(client, properties);

    @Test
    void createsAnOrderInPaise() {
        when(client.call(eq("create_order"), any())).thenReturn(new Document("id", "order_1")
                .append("status", "created").append("amount", 19900).append("currency", "INR"));

        RazorpayGateway.RazorpayOrder order = gateway.createOrder(19900, "INR", "svc-1", "Seller contact and address");

        assertThat(order.id()).isEqualTo("order_1");
        assertThat(order.amount()).isEqualTo(19900);
        ArgumentCaptor<Document> arguments = ArgumentCaptor.forClass(Document.class);
        verify(client).call(eq("create_order"), arguments.capture());
        assertThat(((Number) arguments.getValue().get("amount")).longValue()).isEqualTo(19900);
        assertThat(arguments.getValue().getString("receipt")).isEqualTo("svc-1");
        assertThat(arguments.getValue().get("notes", Document.class).getString("description"))
                .isEqualTo("Seller contact and address");
    }

    @Test
    void readsPaymentsOfAnOrder() {
        when(client.call(eq("fetch_order_payments"), any())).thenReturn(new Document("count", 1)
                .append("items", List.of(new Document("id", "pay_1").append("order_id", "order_1")
                        .append("status", "captured").append("amount", 19900).append("captured", true))));

        List<RazorpayGateway.RazorpayPayment> payments = gateway.orderPayments("order_1");

        assertThat(payments).singleElement().satisfies(payment -> {
            assertThat(payment.id()).isEqualTo("pay_1");
            assertThat(payment.isCaptured()).isTrue();
            assertThat(payment.amount()).isEqualTo(19900);
        });
    }

    @Test
    void refundsAPayment() {
        when(client.call(eq("create_refund"), any())).thenReturn(new Document("id", "rfnd_1")
                .append("payment_id", "pay_1").append("status", "processed").append("amount", 19900));

        RazorpayGateway.RazorpayRefund refund = gateway.refund("pay_1", 19900, "Refund for service order x");

        assertThat(refund.id()).isEqualTo("rfnd_1");
        assertThat(refund.paymentId()).isEqualTo("pay_1");
    }

    @Test
    void refusesToCallWithoutKeys() {
        PaymentsProperties unconfigured = new PaymentsProperties(PaymentsProperties.Mode.RAZORPAY,
                new PaymentsProperties.Razorpay("", "", "", "INR"),
                new PaymentsProperties.Mcp(true, "docker", List.of(), "profile", Duration.ofSeconds(5)),
                Duration.ofMinutes(30), "Dealer Free Properties", "");
        McpRazorpayGateway gateway = new McpRazorpayGateway(client, unconfigured);

        assertThatThrownBy(() -> gateway.createOrder(19900, "INR", "svc-1", "x"))
                .isInstanceOf(PaymentUnavailableException.class)
                .hasMessageContaining("Docker Desktop");
        verify(client, never()).call(any(), any());
    }
}

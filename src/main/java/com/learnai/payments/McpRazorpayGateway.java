package com.learnai.payments;

import java.util.ArrayList;
import java.util.List;

import org.bson.Document;
import org.springframework.stereotype.Component;

/** Maps the paid-service payment needs onto Razorpay tools exposed by the Docker MCP Toolkit. */
@Component
public class McpRazorpayGateway implements RazorpayGateway {

    private final McpToolClient client;
    private final PaymentsProperties properties;

    public McpRazorpayGateway(McpToolClient client, PaymentsProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public boolean isConfigured() {
        return properties.configured();
    }

    @Override
    public String keyId() {
        return properties.razorpay().keyId();
    }

    @Override
    public RazorpayOrder createOrder(long amountPaise, String currency, String receipt, String description) {
        requireConfigured();
        Document arguments = new Document("amount", amountPaise).append("currency", currency);
        if (receipt != null && !receipt.isBlank()) {
            arguments.append("receipt", receipt);
        }
        if (description != null && !description.isBlank()) {
            arguments.append("notes", new Document("description", description));
        }
        return order(client.call("create_order", arguments), amountPaise, currency);
    }

    @Override
    public RazorpayOrder fetchOrder(String orderId) {
        requireConfigured();
        return order(client.call("fetch_order", new Document("order_id", orderId)), 0, null);
    }

    @Override
    public RazorpayPayment fetchPayment(String paymentId) {
        requireConfigured();
        return payment(client.call("fetch_payment", new Document("payment_id", paymentId)));
    }

    @Override
    public List<RazorpayPayment> orderPayments(String orderId) {
        requireConfigured();
        Document result = client.call("fetch_order_payments",
                new Document("order_id", orderId).append("count", 10));
        List<Document> items = result.getList("items", Document.class);
        List<RazorpayPayment> payments = new ArrayList<>();
        if (items != null) {
            items.forEach(item -> payments.add(payment(item)));
        }
        return payments;
    }

    @Override
    public RazorpayPayment capture(String paymentId, long amountPaise, String currency) {
        requireConfigured();
        Document arguments = new Document("payment_id", paymentId).append("amount", amountPaise);
        if (currency != null && !currency.isBlank()) {
            arguments.append("currency", currency);
        }
        return payment(client.call("capture_payment", arguments));
    }

    @Override
    public RazorpayRefund refund(String paymentId, long amountPaise, String notes) {
        requireConfigured();
        Document arguments = new Document("payment_id", paymentId).append("amount", amountPaise);
        if (notes != null && !notes.isBlank()) {
            arguments.append("notes", new Document("reason", notes));
        }
        Document result = client.call("create_refund", arguments);
        return new RazorpayRefund(result.getString("id"), result.getString("payment_id"),
                result.getString("status"), number(result, "amount", amountPaise));
    }

    private void requireConfigured() {
        if (!properties.configured()) {
            throw new PaymentUnavailableException("Razorpay is not configured. Add the Key ID and Key Secret to the "
                    + "Razorpay server in Docker Desktop → MCP Toolkit, then set RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET "
                    + "for the backend.");
        }
    }

    private static RazorpayOrder order(Document document, long fallbackAmount, String fallbackCurrency) {
        String id = document.getString("id");
        if (id == null || id.isBlank()) {
            throw new PaymentUnavailableException("Razorpay returned an order without an id.");
        }
        return new RazorpayOrder(id, document.getString("status"), number(document, "amount", fallbackAmount),
                document.getString("currency") == null ? fallbackCurrency : document.getString("currency"),
                document.getString("receipt"));
    }

    private static RazorpayPayment payment(Document document) {
        return new RazorpayPayment(document.getString("id"), document.getString("order_id"),
                document.getString("status"), number(document, "amount", 0),
                Boolean.TRUE.equals(document.getBoolean("captured")));
    }

    private static long number(Document document, String key, long fallback) {
        Object value = document.get(key);
        return value instanceof Number number ? number.longValue() : fallback;
    }
}

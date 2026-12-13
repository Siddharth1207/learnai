package com.learnai.api;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.learnai.payments.PaymentUnavailableException;
import com.learnai.property.PaidServiceCode;
import com.learnai.property.PaidServiceOrder;
import com.learnai.property.PaymentEvent;
import com.learnai.property.PaymentEventType;
import com.learnai.property.PaymentInfo;
import com.learnai.property.PaymentStatus;
import com.learnai.property.PropertyServiceOrders;
import com.learnai.property.ServiceStatus;

@WebMvcTest(PaymentController.class)
class PaymentControllerTest {

    private static final Instant NOW = Instant.parse("2026-11-19T09:15:00Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PropertyServiceOrders orders;

    @Test
    void verifyReturnsTheOrderAndHidesUnpaidBenefits() throws Exception {
        when(orders.verify("order_1", "pay_1", "sig")).thenReturn(order(ServiceStatus.PAYMENT_PENDING));

        mockMvc.perform(post("/api/payments/razorpay/verify").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"razorpayOrderId":"order_1","razorpayPaymentId":"pay_1","razorpaySignature":"sig"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAYMENT_PENDING"))
                .andExpect(jsonPath("$.payment.orderId").value("order_1"))
                .andExpect(jsonPath("$.sellerContact").doesNotExist());

        verify(orders).verify("order_1", "pay_1", "sig");
    }

    @Test
    void verifyRejectsAMissingSignature() throws Exception {
        mockMvc.perform(post("/api/payments/razorpay/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"razorpayOrderId\":\"order_1\",\"razorpayPaymentId\":\"pay_1\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void paidOrderReleasesTheBenefits() throws Exception {
        when(orders.verify("order_1", "pay_1", "sig")).thenReturn(order(ServiceStatus.PAID));

        mockMvc.perform(post("/api/payments/razorpay/verify").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"razorpayOrderId":"order_1","razorpayPaymentId":"pay_1","razorpaySignature":"sig"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerContact").value("+91 98100 00001"));
    }

    @Test
    void webhookPassesTheRawBodyToTheService() throws Exception {
        String body = "{\"event\":\"payment.captured\"}";
        when(orders.webhook(body, "sig")).thenReturn("ok");

        mockMvc.perform(post("/api/payments/razorpay/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", "sig").content(body))
                .andExpect(status().isOk())
                .andExpect(content().string("ok"));
    }

    @Test
    void cancelRecordsTheReason() throws Exception {
        when(orders.cancel("order_1", "Buyer changed their mind")).thenReturn(order(ServiceStatus.CANCELLED));

        mockMvc.perform(post("/api/payments/orders/order_1/cancel").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Buyer changed their mind\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void refundPassesTheAdminHeader() throws Exception {
        when(orders.refund("order_1", "admin-secret")).thenReturn(order(ServiceStatus.REFUNDED));

        mockMvc.perform(post("/api/payments/orders/order_1/refund").contentType(MediaType.APPLICATION_JSON)
                .header("X-Admin-Key", "admin-secret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUNDED"));
    }

    @Test
    void refreshAndEventsAreExposed() throws Exception {
        when(orders.refresh("order_1")).thenReturn(order(ServiceStatus.PAID));
        when(orders.events("order_1")).thenReturn(List.of(new PaymentEvent("event-1", "order_1", "p1",
                "CONTACT_UNLOCK", PaymentEventType.CHECKOUT_VERIFIED, "Payment captured", "pay_1", NOW)));

        mockMvc.perform(get("/api/payments/orders/order_1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.paymentId").value("pay_1"));

        mockMvc.perform(get("/api/payments/orders/order_1/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].type").value("CHECKOUT_VERIFIED"));
    }

    @Test
    void paymentOutageReturns503WithTheReason() throws Exception {
        when(orders.verify("order_1", "pay_1", "sig"))
                .thenThrow(new PaymentUnavailableException("Razorpay is not configured."));

        mockMvc.perform(post("/api/payments/razorpay/verify").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"razorpayOrderId":"order_1","razorpayPaymentId":"pay_1","razorpaySignature":"sig"}"""))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Razorpay is not configured."));
    }

    private static PaidServiceOrder order(ServiceStatus status) {
        PaymentInfo payment = new PaymentInfo("RAZORPAY", "order_1", "pay_1", null, "rzp_test_key", 19900, "INR",
                status == ServiceStatus.PAID ? PaymentStatus.PAID : PaymentStatus.CREATED, "Dealer Free Properties",
                NOW, NOW.plusSeconds(1800), null);
        return new PaidServiceOrder("local-1", "p1", PaidServiceCode.CONTACT_UNLOCK, new BigDecimal("199"), "INR",
                status, NOW, "Neha Singh", "neha@example.com", "+91 98100 00001",
                new com.learnai.property.Address("12 MG Road", "Koregaon Park", "Pune", "Pune", "Maharashtra", "411001",
                        "India"),
                null, null, null, payment);
    }
}

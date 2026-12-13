package com.learnai.property;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Audit trail entry for a paid-service order: checkout created, verified, failed, cancelled, refunded, fulfilment
 * problems. Stored separately from the order so the history survives status changes.
 *
 * @param reference Razorpay order/payment/refund id, when the event came from Razorpay
 */
@Document("payment_events")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentEvent(
        @Id String id,
        String orderId,
        String propertyId,
        String service,
        PaymentEventType type,
        String message,
        String reference,
        Instant occurredAt) {
}

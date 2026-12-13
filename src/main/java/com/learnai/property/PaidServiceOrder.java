package com.learnai.property;

import java.math.BigDecimal;
import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A paid-service order stored in MongoDB.
 *
 * @param sellerContact full contact returned only for {@link PaidServiceCode#CONTACT_UNLOCK}
 * @param fullAddress full street address returned only for {@link PaidServiceCode#CONTACT_UNLOCK}
 * @param verification verification result returned only for {@link PaidServiceCode#DOCUMENT_VERIFICATION}
 * @param meeting booked slot returned only for {@link PaidServiceCode#SITE_VISIT}
 * @param locationInsights web-researched location report returned only for {@link PaidServiceCode#LOCATION_INSIGHTS}
 * @param payment Razorpay checkout data; null for orders created before payments were wired
 */
@Document("property_service_orders")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaidServiceOrder(
        @Id String id,
        String propertyId,
        PaidServiceCode service,
        BigDecimal amount,
        String currency,
        ServiceStatus status,
        Instant purchasedAt,
        String buyerName,
        String buyerContact,
        String sellerContact,
        Address fullAddress,
        VerificationReport verification,
        MeetingDetails meeting,
        LocationInsights locationInsights,
        PaymentInfo payment) {

    /** Keeps older callers that predate location insights and payments. */
    public PaidServiceOrder(String id, String propertyId, PaidServiceCode service, BigDecimal amount, String currency,
            ServiceStatus status, Instant purchasedAt, String buyerName, String buyerContact, String sellerContact,
            Address fullAddress, VerificationReport verification, MeetingDetails meeting) {
        this(id, propertyId, service, amount, currency, status, purchasedAt, buyerName, buyerContact, sellerContact,
                fullAddress, verification, meeting, null, null);
    }

    /** Keeps callers that predate payments. */
    public PaidServiceOrder(String id, String propertyId, PaidServiceCode service, BigDecimal amount, String currency,
            ServiceStatus status, Instant purchasedAt, String buyerName, String buyerContact, String sellerContact,
            Address fullAddress, VerificationReport verification, MeetingDetails meeting, LocationInsights locationInsights) {
        this(id, propertyId, service, amount, currency, status, purchasedAt, buyerName, buyerContact, sellerContact,
                fullAddress, verification, meeting, locationInsights, null);
    }

    public PaidServiceOrder withStatus(ServiceStatus next, PaymentInfo nextPayment) {
        return new PaidServiceOrder(id, propertyId, service, amount, currency, next, purchasedAt, buyerName,
                buyerContact, sellerContact, fullAddress, verification, meeting, locationInsights, nextPayment);
    }

    public PaidServiceOrder withPayment(PaymentInfo nextPayment) {
        return withStatus(status, nextPayment);
    }

    public PaidServiceOrder withLocationInsights(LocationInsights insights) {
        return new PaidServiceOrder(id, propertyId, service, amount, currency, status, purchasedAt, buyerName,
                buyerContact, sellerContact, fullAddress, verification, meeting, insights, payment);
    }

    /**
     * Response safe for the buyer before payment. Full contact, address and service results are released only once the
     * order is PAID (matching the public listing masking).
     */
    public PaidServiceOrder publicView() {
        if (status == ServiceStatus.PAID) {
            return this;
        }
        return new PaidServiceOrder(id, propertyId, service, amount, currency, status, purchasedAt, buyerName,
                buyerContact, null, null, null, null, null, payment);
    }
}

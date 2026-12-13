package com.learnai.property;

import java.math.BigDecimal;

/** Paid services a buyer can order for a listing. Payment runs through Razorpay unless simulated mode is on. */
public enum PaidServiceCode {

    /** Returns the full street address, postal code and seller contact. */
    CONTACT_UNLOCK(new BigDecimal("199"), "Seller contact and address"),
    /** Orders a title/document verification report. */
    DOCUMENT_VERIFICATION(new BigDecimal("499"), "Document verification report"),
    /** Orders a site visit (requires {@code preferredDate} and {@code preferredTime}). */
    SITE_VISIT(new BigDecimal("199"), "Site visit booking"),
    /**
     * Real-time internet research around the listing (gov projects, infrastructure, planning risks) with a
     * buy/rent/hold recommendation. Requires {@code TAVILY_API_KEY}; answers 503 without it.
     */
    LOCATION_INSIGHTS(new BigDecimal("799"), "Location insights report");

    private final BigDecimal amount;
    private final String label;

    PaidServiceCode(BigDecimal amount, String label) {
        this.amount = amount;
        this.label = label;
    }

    public BigDecimal amount() {
        return amount;
    }

    public String label() {
        return label;
    }
}

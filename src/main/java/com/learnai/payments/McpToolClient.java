package com.learnai.payments;

import org.bson.Document;

/** Minimal MCP client used for the Razorpay tools of the Docker MCP Toolkit. */
public interface McpToolClient {

    /** True when the toolkit integration is enabled in configuration; it does not mean Docker is running. */
    boolean enabled();

    /**
     * Calls an MCP tool and returns its JSON payload as a document.
     *
     * @throws PaymentUnavailableException when the gateway cannot be started or returns an error
     */
    Document call(String tool, Document arguments);
}

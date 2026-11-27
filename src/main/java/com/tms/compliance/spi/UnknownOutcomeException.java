package com.tms.compliance.spi;

/**
 * A call to the tax authority ended without an HTTP response.
 * The request may already have been received. This library does not retry it.
 * The message never contains credentials.
 */
public final class UnknownOutcomeException extends RuntimeException {

    private final String service;

    public UnknownOutcomeException(String service) {
        super("AGT " + service + " ended without a response; the outcome is unknown and must not be retried");
        this.service = service;
    }

    public String service() {
        return service;
    }
}

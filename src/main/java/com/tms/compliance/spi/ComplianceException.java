package com.tms.compliance.spi;

/**
 * Thrown when a compliance request is a known failure: a malformed invoice,
 * a total mismatch, or an HTTP response from the authority that rejects the
 * call. This library does not retry it.
 *
 * <p>A call that ends with no HTTP response is an {@link UnknownOutcomeException},
 * not this exception. The authority may already have received that call, so it
 * must not be sent again from here.</p>
 */
public class ComplianceException extends RuntimeException {

    /** Stable machine-readable code, e.g. "TOTALS_MISMATCH", "SERIES_NOT_REGISTERED". */
    private final String code;

    public ComplianceException(String code, String message) {
        super(message);
        this.code = code;
    }

    public ComplianceException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}

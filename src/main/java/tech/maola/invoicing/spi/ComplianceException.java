package tech.maola.invoicing.spi;

/**
 * Thrown when a compliance request is a known failure: a malformed invoice,
 * a total mismatch, or an HTTP response from the authority that rejects the
 * call. This library does not retry it.
 *
 * <p>{@link AgtRetryableException} is the transport failure a caller may send
 * again. {@link UnknownOutcomeException} means the authority may already have
 * received the call, so it must not be sent again from here.</p>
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

package tech.maola.invoicing.spi;

/**
 * AGT rejected nothing and may not have been reached. The caller may send the
 * same request again. The message names the operation and, when an HTTP status
 * arrived, that status. It never contains a body, a credential, or a signature.
 */
public final class AgtRetryableException extends ComplianceException {

    public AgtRetryableException(String code, String message) {
        super(code, message);
    }
}

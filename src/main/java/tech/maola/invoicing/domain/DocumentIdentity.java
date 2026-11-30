package tech.maola.invoicing.domain;

/**
 * Caller-supplied AGT document number and status.
 * A blank document number means the adapter still generates one.
 * Status {@code C} is a correction and requires {@code rejectedDocumentNo}.
 */
public record DocumentIdentity(String documentNo, String documentStatus, String rejectedDocumentNo) {

    public static DocumentIdentity number(String documentNo) {
        return new DocumentIdentity(documentNo, "N", null);
    }

    public static DocumentIdentity correction(String documentNo, String rejectedDocumentNo) {
        return new DocumentIdentity(documentNo, "C", rejectedDocumentNo);
    }
}

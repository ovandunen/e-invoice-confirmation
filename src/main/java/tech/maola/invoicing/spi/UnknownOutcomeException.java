package tech.maola.invoicing.spi;

import java.util.List;

/**
 * A call to the tax authority ended without a known result.
 * The request may already have been received. This library does not retry it.
 * The message and {@code toString} contain the operation and, when the caller
 * enriched them, the submission id and document or series facts. They never
 * contain credentials or a signature.
 */
public final class UnknownOutcomeException extends RuntimeException {

    private final String service;
    private final String submissionUUID;
    private final List<String> documentNumbers;
    private final Integer seriesYear;
    private final String documentType;

    public UnknownOutcomeException(String service) {
        this(service, null, List.of(), null, null);
    }

    public UnknownOutcomeException(String service, String submissionUUID, List<String> documentNumbers,
                                   Integer seriesYear, String documentType) {
        super(message(service, submissionUUID, documentNumbers, seriesYear, documentType));
        this.service = service;
        this.submissionUUID = submissionUUID;
        this.documentNumbers = documentNumbers == null ? List.of() : List.copyOf(documentNumbers);
        this.seriesYear = seriesYear;
        this.documentType = documentType;
    }

    public String service() {
        return service;
    }

    public String submissionUUID() {
        return submissionUUID;
    }

    public List<String> documentNumbers() {
        return documentNumbers;
    }

    public Integer seriesYear() {
        return seriesYear;
    }

    public String documentType() {
        return documentType;
    }

    private static String message(String service, String submissionUUID, List<String> documentNumbers,
                                  Integer seriesYear, String documentType) {
        StringBuilder text = new StringBuilder("AGT ")
                .append(service)
                .append(" ended without a response; the outcome is unknown and must not be retried");
        if (submissionUUID != null) {
            text.append("; submissionUUID=").append(submissionUUID);
        }
        if (documentNumbers != null && !documentNumbers.isEmpty()) {
            text.append("; documents=").append(String.join(",", documentNumbers));
        }
        if (seriesYear != null) {
            text.append("; seriesYear=").append(seriesYear);
        }
        if (documentType != null) {
            text.append("; documentType=").append(documentType);
        }
        return text.toString();
    }
}

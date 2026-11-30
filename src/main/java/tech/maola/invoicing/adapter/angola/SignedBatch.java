package tech.maola.invoicing.adapter.angola;

import java.util.List;
import java.util.Map;

/**
 * One signed {@code registarFactura} request. Sending it again does not sign it again.
 * {@link #requestJson()} is {@code AgtJson.write} of the stored map, the same writer {@code send} uses.
 */
public record SignedBatch(
        String submissionUuid,
        List<String> documentNumbers,
        Map<String, Object> request,
        List<String> signatures,
        String requestJson) {

    public SignedBatch {
        documentNumbers = List.copyOf(documentNumbers);
        signatures = List.copyOf(signatures);
    }

    public static SignedBatch signed(Map<String, Object> request) {
        return AgtSignedFields.signed(request);
    }

    public static SignedBatch restore(String requestJson) {
        return AgtSignedFields.restore(requestJson);
    }
}

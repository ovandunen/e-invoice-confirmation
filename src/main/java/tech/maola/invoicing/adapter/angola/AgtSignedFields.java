package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reads the audit fields out of a signed {@code registarFactura} body. */
final class AgtSignedFields {

    private AgtSignedFields() {
    }

    static SignedBatch signed(Map<String, Object> request) {
        Map<String, Object> frozen = AgtJson.freeze(request);
        return batch(frozen, AgtJson.write(frozen));
    }

    static SignedBatch restore(String requestJson) {
        Map<String, Object> request = AgtJson.read(requestJson);
        return batch(request, AgtJson.write(request));
    }

    private static SignedBatch batch(Map<String, Object> request, String requestJson) {
        return new SignedBatch(
                text(request.get("submissionUUID")),
                numbers(request),
                request,
                signatures(request),
                requestJson);
    }

    private static List<String> numbers(Map<String, Object> request) {
        List<String> numbers = new ArrayList<>();
        for (Object document : list(request.get("documents"))) {
            if (document instanceof Map<?, ?> map) {
                numbers.add(text(map.get("documentNo")));
            }
        }
        return numbers;
    }

    private static List<String> signatures(Map<String, Object> request) {
        List<String> signatures = new ArrayList<>();
        Object software = request.get("softwareInfo");
        if (software instanceof Map<?, ?> info) {
            signatures.add(text(info.get("jwsSoftwareSignature")));
        }
        for (Object document : list(request.get("documents"))) {
            if (document instanceof Map<?, ?> map) {
                signatures.add(text(map.get("jwsDocumentSignature")));
            }
        }
        return signatures;
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}

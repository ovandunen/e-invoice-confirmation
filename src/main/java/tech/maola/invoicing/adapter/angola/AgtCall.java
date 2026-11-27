package tech.maola.invoicing.adapter.angola;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shared header fields of an AGT JSON call. */
final class AgtCall {

    static final String SCHEMA_VERSION = "1.0";

    private AgtCall() {
    }

    static void envelope(Map<String, Object> request, String nif, Instant instant, Map<String, Object> softwareInfo) {
        request.put("schemaVersion", SCHEMA_VERSION);
        request.put("submissionUUID", UUID.randomUUID().toString());
        request.put("taxRegistrationNumber", nif);
        request.put("submissionTimeStamp", instant.toString());
        request.put("softwareInfo", softwareInfo);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> errorList(Map<String, Object> response) {
        return (List<Map<String, Object>>) response.getOrDefault("errorList", List.of());
    }
}

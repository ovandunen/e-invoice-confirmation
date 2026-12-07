package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.domain.SubmissionResult;
import tech.maola.invoicing.spi.ComplianceException;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** obterEstado and the consultarFactura report URL used as the QR stand-in. */
final class AgtStatusService {

    private final AgtClient agt;
    private final EmitterCredentialProvider emitter;
    private final Clock clock;
    private final AgtSignatures signatures;

    AgtStatusService(AgtClient agt, EmitterCredentialProvider emitter, Clock clock, AgtSignatures signatures) {
        this.agt = agt;
        this.emitter = emitter;
        this.clock = clock;
        this.signatures = signatures;
    }

    SubmissionResult query(String authorityReference) {
        String[] parts = authorityReference.split("\\|", 2);
        String requestId = parts[0];
        String documentNo = parts.length > 1 ? parts[1] : null;
        if (requestId == null || requestId.isBlank()) {
            throw new ComplianceException("AGT_REQUEST", "obterEstado requires requestID");
        }

        Map<String, Object> obterEstadoRequest = new LinkedHashMap<>();
        AgtCall.envelope(obterEstadoRequest, emitter.nif(), clock.instant(), signatures.softwareInfo());
        obterEstadoRequest.put("jwsSignature", signatures.signRequest(emitter.nif(), requestId));
        obterEstadoRequest.put("requestID", requestId);

        Map<String, Object> estado = agt.obterEstado(obterEstadoRequest);
        String resultCode = String.valueOf(estado.get("resultCode"));

        return switch (resultCode) {
            case "0" -> SubmissionResult.accepted(null, authorityReference, fetchReportUrl(documentNo));
            case "1" -> {
                SubmissionResult.Status perDoc = perDocumentStatus(estado, documentNo);
                yield perDoc == SubmissionResult.Status.ACCEPTED
                        ? SubmissionResult.accepted(null, authorityReference, fetchReportUrl(documentNo))
                        : SubmissionResult.rejected(null, "AGT marked document " + documentNo + " as invalid: " + perDocErrors(estado, documentNo));
            }
            case "2" -> SubmissionResult.rejected(null, "AGT resultCode 2: all invoices invalid");
            case "7" -> SubmissionResult.pending(null, authorityReference, "AGT resultCode 7: premature/repetitive, retry later");
            case "8" -> SubmissionResult.pending(null, authorityReference, "AGT resultCode 8: processing still in progress");
            case "9" -> SubmissionResult.cancelled(null, authorityReference, "AGT resultCode 9: processing cancelled");
            default -> throw new ComplianceException(
                    "AGT_UNKNOWN_RESULT_CODE",
                    "AGT obterEstado returned unknown resultCode " + resultCode + " for request " + requestId);
        };
    }

    Optional<String> fetchQr(String authorityReference) {
        String[] parts = authorityReference.split("\\|", 2);
        if (parts.length < 2) {
            return Optional.empty();
        }
        return Optional.ofNullable(fetchReportUrl(parts[1]).get("reportUrl"));
    }

    private Map<String, String> fetchReportUrl(String documentNo) {
        if (documentNo == null) {
            return Map.of();
        }
        Map<String, Object> req = new LinkedHashMap<>();
        AgtCall.envelope(req, emitter.nif(), clock.instant(), signatures.softwareInfo());
        req.put("jwsSignature", signatures.signRequest(emitter.nif(), documentNo));
        req.put("invoiceNo", documentNo);
        Map<String, Object> resp = agt.consultarFactura(req);
        @SuppressWarnings("unchecked")
        Map<String, Object> document = (Map<String, Object>) resp.get("document");
        if (document == null) {
            return Map.of();
        }
        String reportUrl = String.valueOf(document.get("reportUrl"));
        return reportUrl != null && !"null".equals(reportUrl)
                ? Map.of("reportUrl", reportUrl)
                : Map.of();
    }

    private SubmissionResult.Status perDocumentStatus(Map<String, Object> estado, String documentNo) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) estado.getOrDefault("documentStatusList", List.of());
        return list.stream()
                .filter(d -> documentNo.equals(String.valueOf(d.get("documentNo"))))
                .findFirst()
                .map(d -> "V".equals(String.valueOf(d.get("documentStatus")))
                        ? SubmissionResult.Status.ACCEPTED
                        : SubmissionResult.Status.REJECTED)
                .orElseThrow(() -> new ComplianceException(
                        "AGT_DOCUMENT_MISSING",
                        "AGT resultCode 1 did not include document " + documentNo));
    }

    private String perDocErrors(Map<String, Object> estado, String documentNo) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) estado.getOrDefault("documentStatusList", List.of());
        return list.stream()
                .filter(d -> documentNo.equals(String.valueOf(d.get("documentNo"))))
                .findFirst()
                .map(d -> String.valueOf(d.getOrDefault("errorList", "[]")))
                .orElse("no error detail");
    }
}

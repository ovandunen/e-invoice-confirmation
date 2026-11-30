package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.domain.SubmissionResult;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One registarFactura call for a batch that has already passed pre-flight checks. */
final class AgtRegistarService {

    private final AgtClient agt;
    private final EmitterCredentialProvider emitter;
    private final Clock clock;
    private final AgtSubmissionChecks checks;
    private final AgtSignatures signatures;
    private final AgtDocumentBuilder documents;

    AgtRegistarService(AgtClient agt, EmitterCredentialProvider emitter, Clock clock,
                       AgtSubmissionChecks checks, AgtSignatures signatures, AgtDocumentBuilder documents) {
        this.agt = agt;
        this.emitter = emitter;
        this.clock = clock;
        this.checks = checks;
        this.signatures = signatures;
        this.documents = documents;
    }

    List<SubmissionResult> submit(List<Invoice> invoices) {
        Map<String, Object> request = built(invoices);
        Map<String, Object> response;
        try {
            response = agt.registarFactura(request);
        } catch (UnknownOutcomeException ex) {
            throw new UnknownOutcomeException(
                    ex.service(),
                    String.valueOf(request.get("submissionUUID")),
                    invoices.stream().map(documents::documentNo).toList(),
                    null,
                    null);
        }
        List<Map<String, Object>> errors = AgtCall.errorList(response);
        if (!errors.isEmpty()) {
            Map<String, Object> first = errors.get(0);
            String code = String.valueOf(first.get("idError"));
            String description = String.valueOf(first.get("descriptionError"));
            throw new ComplianceException(
                    "null".equals(code) ? "AGT_SUBMIT_REJECTED" : code,
                    "null".equals(description) ? String.valueOf(errors) : description);
        }
        String requestId = String.valueOf(response.get("requestID"));
        if (requestId == null || "null".equals(requestId)) {
            throw new ComplianceException(
                    "AGT_SUBMIT_REJECTED",
                    "AGT rejected the submission: " + AgtCall.errorList(response));
        }
        return invoices.stream()
                .map(inv -> SubmissionResult.pending(
                        inv.id(),
                        requestId + "|" + documents.documentNo(inv),
                        "AGT acknowledged batch submission; poll obterEstado for per-document validation"))
                .toList();
    }

    Map<String, Object> built(List<Invoice> invoices) {
        checks.check(invoices);
        Map<String, Object> request = new LinkedHashMap<>();
        AgtCall.envelope(request, emitter.nif(), clock.instant(), signatures.softwareInfo());
        request.put("numberOfEntries", String.valueOf(invoices.size()));
        request.put("documents", documents.documents(invoices));
        return request;
    }
}

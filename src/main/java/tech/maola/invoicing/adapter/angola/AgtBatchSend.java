package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;

import java.util.List;
import java.util.Map;

/** Posts an already signed batch. It does not sign and it does not remember an earlier call. */
final class AgtBatchSend {

    private AgtBatchSend() {
    }

    static String requestId(AgtClient agt, SignedBatch batch) {
        Map<String, Object> response;
        try {
            response = agt.registarFactura(batch.request());
        } catch (UnknownOutcomeException ex) {
            throw new UnknownOutcomeException(
                    ex.service(), batch.submissionUuid(), batch.documentNumbers(), null, null);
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
        return requestId;
    }
}

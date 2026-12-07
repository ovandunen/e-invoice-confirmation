package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.spi.ComplianceException;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** {@code obterEstado} only. It does not call {@code consultarFactura}. */
final class AgtStatePoll {

    private final AgtClient agt;
    private final EmitterCredentialProvider emitter;
    private final Clock clock;
    private final AgtSignatures signatures;

    AgtStatePoll(AgtClient agt, EmitterCredentialProvider emitter, Clock clock, AgtSignatures signatures) {
        this.agt = agt;
        this.emitter = emitter;
        this.clock = clock;
        this.signatures = signatures;
    }

    AgtPoll poll(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            throw new ComplianceException("AGT_REQUEST", "obterEstado requires requestID");
        }
        Map<String, Object> request = new LinkedHashMap<>();
        AgtCall.envelope(request, emitter.nif(), clock.instant(), signatures.softwareInfo());
        request.put("jwsSignature", signatures.signRequest(emitter.nif(), requestId));
        request.put("requestID", requestId);
        Map<String, Object> estado = agt.obterEstado(request);
        String resultCode = String.valueOf(estado.get("resultCode"));
        return new AgtPoll(
                requestId,
                resultCode,
                status(resultCode, requestId),
                documents(estado.get("documentStatusList")),
                errors(estado.get("requestErrorList")));
    }

    private static AgtPollStatus status(String resultCode, String requestId) {
        return switch (resultCode) {
            case "0" -> AgtPollStatus.ACCEPTED;
            case "1" -> AgtPollStatus.PER_DOCUMENT;
            case "2" -> AgtPollStatus.REJECTED;
            case "7", "8" -> AgtPollStatus.PENDING;
            case "9" -> AgtPollStatus.CANCELLED;
            default -> throw new ComplianceException(
                    "AGT_UNKNOWN_RESULT_CODE",
                    "AGT obterEstado returned unknown resultCode " + resultCode + " for request " + requestId);
        };
    }

    private static List<AgtDocumentOutcome> documents(Object value) {
        List<AgtDocumentOutcome> documents = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    documents.add(new AgtDocumentOutcome(
                            text(map.get("documentNo")),
                            text(map.get("documentStatus")),
                            errors(map.get("errorList"))));
                }
            }
        }
        return documents;
    }

    private static List<AgtError> errors(Object value) {
        List<AgtError> errors = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    errors.add(new AgtError(text(map.get("idError")), text(map.get("descriptionError"))));
                }
            }
        }
        return errors;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}

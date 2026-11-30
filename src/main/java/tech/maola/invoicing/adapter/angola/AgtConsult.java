package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code consultarFactura} for one document number. */
final class AgtConsult {

    private final AgtClient agt;
    private final EmitterCredentialProvider emitter;
    private final Clock clock;
    private final AgtSignatures signatures;

    AgtConsult(AgtClient agt, EmitterCredentialProvider emitter, Clock clock, AgtSignatures signatures) {
        this.agt = agt;
        this.emitter = emitter;
        this.clock = clock;
        this.signatures = signatures;
    }

    AgtDocument consult(String documentNo) {
        Map<String, Object> request = new LinkedHashMap<>();
        AgtCall.envelope(request, emitter.nif(), clock.instant(), signatures.softwareInfo());
        request.put("jwsSignature", signatures.signRequest(emitter.nif(), documentNo));
        request.put("invoiceNo", documentNo);
        Map<String, Object> response = agt.consultarFactura(request);
        Object document = response.get("document");
        String reportUrl = null;
        if (document instanceof Map<?, ?> map) {
            reportUrl = text(map.get("reportUrl"));
        }
        return new AgtDocument(text(response.get("documentNo")), text(response.get("documentStatus")), reportUrl);
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}

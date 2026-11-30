package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** {@code listarSeries}. The signature uses an empty request id and is unverified against DS.120 §4.6. */
final class AgtSeriesList {

    private final AgtClient agt;
    private final EmitterCredentialProvider emitter;
    private final Clock clock;
    private final AgtSignatures signatures;

    AgtSeriesList(AgtClient agt, EmitterCredentialProvider emitter, Clock clock, AgtSignatures signatures) {
        this.agt = agt;
        this.emitter = emitter;
        this.clock = clock;
        this.signatures = signatures;
    }

    List<AgtSeriesInfo> list() {
        Map<String, Object> request = new LinkedHashMap<>();
        AgtCall.envelope(request, emitter.nif(), clock.instant(), signatures.softwareInfo());
        request.put("jwsSignature", signatures.signRequest(emitter.nif(), ""));
        request.put("establishmentNumber", "1");
        return rows(agt.listarSeries(request).get("seriesInfo"));
    }

    private static List<AgtSeriesInfo> rows(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<AgtSeriesInfo> rows = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                rows.add(new AgtSeriesInfo(
                        text(map.get("seriesCode")),
                        year(map.get("seriesYear")),
                        text(map.get("documentType")),
                        text(map.get("seriesStatus")),
                        text(map.get("firstDocumentCreated")),
                        text(map.get("lastDocumentCreated"))));
            }
        }
        return rows;
    }

    private static Integer year(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.valueOf(String.valueOf(value));
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}

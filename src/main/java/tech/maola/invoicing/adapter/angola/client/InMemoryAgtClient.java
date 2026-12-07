package tech.maola.invoicing.adapter.angola.client;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory fake of AGT for local development and tests.
 *
 * <p>Simulates the real DS.120 lifecycle:</p>
 * <ol>
 *   <li>{@code registarFactura} returns a {@code requestID} synchronously
 *       (validation deferred).</li>
 *   <li>First {@code obterEstado} call returns resultCode 8 (still in progress).</li>
 *   <li>Second {@code obterEstado} call returns resultCode 0 with documentStatus V
 *       for each document (validated successfully).</li>
 *   <li>{@code consultarFactura} returns the full document with a
 *       {@code reportUrl}.</li>
 * </ol>
 *
 * <p>This is the real shape of the AGT protocol per DS.120: {@code registarFactura}
 * returns a receipt, and the artefact is a reportUrl rather than a QR image.</p>
 *
 * <p>Tests construct this fake directly. The running application uses
 * {@link HttpAgtClient}.</p>
 */
public class InMemoryAgtClient implements AgtClient {

    /** Per-requestID state: how many obterEstado polls so far + the documents + their final status. */
    private record AgtRequest(int pollsSoFar, List<String> documentNos, boolean validated) {}

    private record DocKey(String nif, String documentNo) {}

    private final Map<String, AgtRequest> requests = new ConcurrentHashMap<>();
    private final Map<DocKey, Map<String, Object>> documentsByNo = new ConcurrentHashMap<>();
    private final AtomicInteger seriesCounter = new AtomicInteger(0);

    @Override
    public Map<String, Object> registarFactura(Map<String, Object> fullRequest) {
        String requestId = "req-" + UUID.randomUUID();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> docs = (List<Map<String, Object>>) fullRequest.getOrDefault("documents", List.of());
        List<String> documentNos = docs.stream()
                .map(d -> String.valueOf(d.get("documentNo")))
                .toList();
        String nif = String.valueOf(fullRequest.get("taxRegistrationNumber"));
        for (Map<String, Object> d : docs) {
            documentsByNo.put(new DocKey(nif, String.valueOf(d.get("documentNo"))), d);
        }
        requests.put(requestId, new AgtRequest(0, documentNos, false));
        return Map.of("requestID", requestId);
    }

    @Override
    public Map<String, Object> obterEstado(Map<String, Object> fullRequest) {
        String requestId = String.valueOf(fullRequest.get("requestID"));
        // One atomic update so two polls cannot both observe the same count.
        AgtRequest next = requests.compute(requestId, (id, current) -> {
            if (current == null) {
                return null;
            }
            boolean validate = current.pollsSoFar() > 0;
            return new AgtRequest(current.pollsSoFar() + 1, current.documentNos(), validate);
        });
        if (next == null) {
            throw new IllegalArgumentException("Unknown AGT requestID: " + requestId);
        }

        int resultCode = next.validated() ? 0 : 8;
        List<Map<String, Object>> statusList = next.validated()
                ? next.documentNos().stream()
                    .map(docNo -> Map.<String, Object>of(
                            "documentNo", docNo,
                            "documentStatus", "V",
                            "errorList", List.of()))
                    .toList()
                : List.of();
        return Map.of(
                "requestID", requestId,
                "resultCode", String.valueOf(resultCode),
                "documentStatusList", statusList,
                "requestErrorList", List.of()
        );
    }

    @Override
    public Map<String, Object> listarFacturas(Map<String, Object> fullRequest) {
        return Map.of("invoices", List.copyOf(documentsByNo.values()));
    }

    @Override
    public Map<String, Object> consultarFactura(Map<String, Object> fullRequest) {
        String invoiceNo = String.valueOf(fullRequest.get("invoiceNo"));
        String nif = String.valueOf(fullRequest.get("taxRegistrationNumber"));
        Map<String, Object> doc = documentsByNo.get(new DocKey(nif, invoiceNo));
        if (doc == null) {
            throw new IllegalArgumentException("Unknown AGT invoiceNo: " + invoiceNo);
        }
        // The real spec returns the full document + reportUrl (NOT a base64 QR).
        Map<String, Object> document = new java.util.LinkedHashMap<>(doc);
        document.put("reportUrl", "https://sifphml.minfin.gov.ao/report/" + invoiceNo);
        document.put("jwsSignature", "fake-jws-" + UUID.randomUUID());
        return Map.of(
                "documentNo", invoiceNo,
                "documentStatus", "V",
                "document", document
        );
    }

    @Override
    public Map<String, Object> solicitarSerie(Map<String, Object> fullRequest) {
        int n = seriesCounter.incrementAndGet();
        return Map.of(
                "resultCode", "0",
                "errorList", List.of(),
                "seriesFEResult", Map.of(
                        "seriesCode", String.valueOf(fullRequest.get("documentType")) + " " + fullRequest.get("seriesYear") + "/" + (char) ('A' + n - 1),
                        "authorizedQuantity", "1000",
                        "firstDocumentNo", String.format("%s/%s/1", fullRequest.get("documentType"), fullRequest.get("seriesYear")),
                        "lastDocumentNo", String.format("%s/%s/1000", fullRequest.get("documentType"), fullRequest.get("seriesYear"))
                )
        );
    }

    @Override
    public Map<String, Object> listarSeries(Map<String, Object> fullRequest) {
        return Map.of("seriesInfo", List.of());
    }

    @Override
    public Map<String, Object> validarDocumento(Map<String, Object> fullRequest) {
        return Map.of(
                "actionResultCode", "C_OK",
                "documentStatusCode", "S_C",
                "errorList", List.of()
        );
    }
}

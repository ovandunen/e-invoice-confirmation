package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.domain.DocumentIdentity;
import tech.maola.invoicing.domain.DocumentType;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.domain.TaxCode;
import tech.maola.invoicing.domain.TaxType;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgtFeTest {

    private static final String USERNAME = "emitter-user-9";
    private static final String PASSWORD = "super-secret-value";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void validateRunsTheChecksAndDoesNotNeedADocumentNumber() {
        Script script = new Script();
        AgtFe fe = fe(script);
        assertThatThrownBy(() -> fe.validate(List.of())).isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("BATCH_EMPTY");
        Invoice foreign = invoice(DocumentType.FT, "USD", null);
        assertThatThrownBy(() -> fe.validate(List.of(foreign)))
                .isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("UNSUPPORTED_DOCUMENT");
        fe.validate(List.of(invoice(DocumentType.FT, "AOA", null)));
        assertThat(script.calls).isZero();
    }

    @Test
    void signDoesNotCallAgtAndExposesTheAuditFields() {
        Script script = new Script();
        SignedBatch batch = fe(script).sign(List.of(
                invoice(DocumentType.FT, "AOA", DocumentIdentity.number("FT 2026/A/1"))));
        assertThat(script.calls).isZero();
        assertThat(batch.submissionUuid()).isNotBlank();
        assertThat(batch.documentNumbers()).containsExactly("FT 2026/A/1");
        assertThat(batch.signatures()).allMatch(signature -> signature.startsWith("jws-stub:"));
        assertThat(batch.requestJson()).doesNotContain(USERNAME).doesNotContain(PASSWORD);
        assertThat(batch.request()).doesNotContainKeys(USERNAME, PASSWORD);
    }

    @Test
    void sendReturnsTheRequestIdAndCanBeRepeatedWithoutSigningAgain() {
        Script script = new Script();
        AgtFe fe = fe(script);
        SignedBatch batch = fe.sign(List.of(
                invoice(DocumentType.FT, "AOA", DocumentIdentity.number("FT 2026/A/1"))));
        assertThat(fe.send(batch)).isEqualTo("req-1");
        assertThat(fe.send(batch)).isEqualTo("req-1");
        assertThat(script.registar).hasSize(2);
        assertThat(script.registar.get(0)).isEqualTo(script.registar.get(1));
        assertThat(script.registar.get(0).get("submissionUUID")).isEqualTo(batch.submissionUuid());
    }

    @Test
    void sendKeepsTheExistingFailureTypes() {
        Script script = new Script();
        AgtFe fe = fe(script);
        SignedBatch batch = fe.sign(List.of(
                invoice(DocumentType.FT, "AOA", DocumentIdentity.number("FT 2026/A/1"))));
        script.failure = new UnknownOutcomeException("registarFactura");
        assertThatThrownBy(() -> fe.send(batch)).isInstanceOf(UnknownOutcomeException.class)
                .extracting(error -> ((UnknownOutcomeException) error).submissionUUID())
                .isEqualTo(batch.submissionUuid());
        script.failure = null;
        script.registarResponse = Map.of(
                "errorList", List.of(Map.of("idError", "E09", "descriptionError", "already registered")));
        assertThatThrownBy(() -> fe.send(batch)).isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("E09");
    }

    @Test
    void pollUsesObterEstadoOnly() {
        Script script = new Script();
        AgtFe fe = fe(script);
        script.estado = estado("0", List.of(document("FT 2026/A/1", "V", List.of()),
                document("FT 2026/A/2", "I", List.of(Map.of("idError", "E09", "descriptionError", "dup")))),
                List.of(Map.of("idError", "E01", "descriptionError", "missing")));
        AgtPoll accepted = fe.poll("req-1");
        assertThat(accepted.status()).isEqualTo(AgtPollStatus.ACCEPTED);
        assertThat(accepted.documents()).extracting(AgtDocumentOutcome::documentStatus).containsExactly("V", "I");
        assertThat(accepted.documents().get(1).errors()).containsExactly(new AgtError("E09", "dup"));
        assertThat(accepted.requestErrors()).containsExactly(new AgtError("E01", "missing"));

        script.estado = estado("1", List.of(document("FT 2026/A/1", "V", List.of())), List.of());
        assertThat(fe.poll("req-1").status()).isEqualTo(AgtPollStatus.PER_DOCUMENT);
        script.estado = estado("2", List.of(), List.of());
        assertThat(fe.poll("req-1").status()).isEqualTo(AgtPollStatus.REJECTED);
        script.estado = estado("7", List.of(), List.of());
        assertThat(fe.poll("req-1").status()).isEqualTo(AgtPollStatus.PENDING);
        script.estado = estado("8", List.of(), List.of());
        assertThat(fe.poll("req-1").status()).isEqualTo(AgtPollStatus.PENDING);
        script.estado = estado("9", List.of(), List.of());
        assertThat(fe.poll("req-1").status()).isEqualTo(AgtPollStatus.CANCELLED);
        script.estado = estado("5", List.of(), List.of());
        assertThatThrownBy(() -> fe.poll("req-1")).isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("AGT_UNKNOWN_RESULT_CODE");
        assertThat(script.consults).isZero();
        assertThatThrownBy(() -> fe.poll(" ")).isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("AGT_REQUEST");
        assertThat(script.estadoCalls).isEqualTo(7);
    }

    @Test
    void validateRejectsUnsupportedStatusEmptyLinesAndForeignSentinel() {
        AgtFe fe = fe(new Script());
        assertThatThrownBy(() -> fe.validate(List.of(
                invoice(DocumentType.FT, "AOA", new DocumentIdentity("FT 2026/A/1", "A", null)))))
                .isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("UNSUPPORTED_DOCUMENT");
        assertThatThrownBy(() -> fe.validate(List.of(
                invoice(DocumentType.FT, "AOA", new DocumentIdentity("FT 2026/A/2", "C", " ")))))
                .isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("UNSUPPORTED_DOCUMENT");
        Invoice emptyLines = new Invoice(
                UUID.randomUUID(), "AO541700100", "Demo", null, "AO",
                DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27), List.of(),
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        assertThatThrownBy(() -> fe.validate(List.of(emptyLines)))
                .isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("E26");
        Invoice foreignSentinel = new Invoice(
                UUID.randomUUID(), "AO541700100", "Demo", "999999999", "PT",
                DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                List.of(new Invoice.Line(
                        "service", new BigDecimal("1"), new BigDecimal("10.00"),
                        TaxType.IVA, TaxCode.NOR, null, new BigDecimal("14"),
                        new BigDecimal("10.00"), new BigDecimal("1.40"))),
                new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"));
        assertThatThrownBy(() -> fe.validate(List.of(foreignSentinel)))
                .isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("UNSUPPORTED_DOCUMENT");
    }

    @Test
    void requestSeriesKeepsEstablishmentOneAndTheYearWindow() {
        Script script = new Script();
        AgtSeries series = fe(script).requestSeries(DocumentType.FT, 2026, "N");
        assertThat(script.seriesRequest).containsEntry("establishmentNumber", "1");
        assertThat(series.seriesCode()).isEqualTo("FT 2026/A");
        assertThat(series.documentType()).isEqualTo(DocumentType.FT);
        assertThat(series.seriesYear()).isEqualTo(2026);
        assertThat(series.authorizedQuantity()).isEqualTo(1000);
        assertThat(series.firstDocumentNo()).isEqualTo("FT/2026/1");
        assertThat(series.lastDocumentNo()).isEqualTo("FT/2026/1000");
        assertThatThrownBy(() -> fe(script).requestSeries(DocumentType.FT, 2027, "N"))
                .isInstanceOf(ComplianceException.class)
                .extracting(error -> ((ComplianceException) error).code()).isEqualTo("E33");

        Map<String, Object> used = new LinkedHashMap<>();
        used.put("seriesCode", "FT 2026/A");
        used.put("seriesYear", 2026);
        used.put("documentType", "FT");
        used.put("seriesStatus", "U");
        used.put("firstDocumentCreated", "FT 2026/A/1");
        used.put("lastDocumentCreated", "FT 2026/A/4");
        Map<String, Object> unused = new LinkedHashMap<>();
        unused.put("seriesCode", "FT 2026/B");
        unused.put("seriesYear", 2026);
        unused.put("documentType", "FT");
        unused.put("seriesStatus", "A");
        unused.put("firstDocumentCreated", "FT 2026/B/1");
        script.listResponse = Map.of("seriesInfo", List.of(used, unused));
        assertThat(fe(script).listSeries()).containsExactly(
                new AgtSeriesInfo("FT 2026/A", 2026, "FT", "U", "FT 2026/A/1", "FT 2026/A/4"),
                new AgtSeriesInfo("FT 2026/B", 2026, "FT", "A", "FT 2026/B/1", null));
        assertThat(script.listRequest).containsEntry("establishmentNumber", "1");
        assertThat(script.listRequest).doesNotContainKey("requestID");
        assertThat(script.listRequest.get("jwsSignature")).asString().startsWith("jws-stub:");
    }

    @Test
    void consultReturnsTheThreeFieldsAndDoesNotInventAMissingDocument() {
        Script script = new Script();
        script.consultResponse = Map.of(
                "documentNo", "FT 2026/A/1",
                "documentStatus", "V",
                "document", Map.of("reportUrl", "https://agt.example.test/report/1"));
        AgtDocument found = fe(script).consult("FT 2026/A/1");
        assertThat(found).isEqualTo(new AgtDocument("FT 2026/A/1", "V", "https://agt.example.test/report/1"));
        script.consultResponse = Map.of("documentNo", "FT 2026/A/9", "documentStatus", "I");
        assertThat(fe(script).consult("FT 2026/A/9").reportUrl()).isNull();
        assertThat(script.estadoCalls).isZero();
    }

    private static AgtFe fe(Script script) {
        return new AgtFeClient(
                script,
                new SoftwareCredentialProvider("TMS-Compliance", "0.1.0", "AGT-VALID-TEST"),
                new EmitterCredentialProvider("AO541700100", USERNAME, PASSWORD, null),
                CLOCK,
                30);
    }

    private static Map<String, Object> estado(String resultCode, List<Map<String, Object>> documents,
                                              List<Map<String, Object>> requestErrors) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("resultCode", resultCode);
        body.put("documentStatusList", documents);
        body.put("requestErrorList", requestErrors);
        return body;
    }

    private static Map<String, Object> document(String number, String status, List<Map<String, Object>> errors) {
        return Map.of("documentNo", number, "documentStatus", status, "errorList", errors);
    }

    private static Invoice invoice(DocumentType type, String currency, DocumentIdentity identity) {
        Invoice.Line line = new Invoice.Line(
                "service", BigDecimal.ONE, new BigDecimal("10.00"),
                TaxType.IVA, TaxCode.NOR, null, new BigDecimal("14"),
                new BigDecimal("10.00"), new BigDecimal("1.40"));
        return new Invoice(UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                null, "AO", type, currency, LocalDate.of(2026, 11, 27),
                List.of(line), new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"),
                identity);
    }

    private static final class Script implements AgtClient {
        private final List<Map<String, Object>> registar = new ArrayList<>();
        private Map<String, Object> registarResponse = Map.of("requestID", "req-1");
        private Map<String, Object> estado = Map.of();
        private Map<String, Object> consultResponse = Map.of();
        private Map<String, Object> seriesRequest;
        private Map<String, Object> listRequest;
        private Map<String, Object> listResponse = Map.of();
        private RuntimeException failure;
        private int calls;
        private int consults;
        private int estadoCalls;

        @Override
        public Map<String, Object> registarFactura(Map<String, Object> fullRequest) {
            calls++;
            registar.add(fullRequest);
            if (failure != null) {
                throw failure;
            }
            return registarResponse;
        }

        @Override
        public Map<String, Object> obterEstado(Map<String, Object> fullRequest) {
            estadoCalls++;
            return estado;
        }

        @Override
        public Map<String, Object> listarFacturas(Map<String, Object> fullRequest) {
            return Map.of();
        }

        @Override
        public Map<String, Object> consultarFactura(Map<String, Object> fullRequest) {
            consults++;
            return consultResponse;
        }

        @Override
        public Map<String, Object> solicitarSerie(Map<String, Object> fullRequest) {
            seriesRequest = fullRequest;
            return Map.of(
                    "resultCode", "0",
                    "seriesFEResult", Map.of(
                            "seriesCode", "FT 2026/A",
                            "authorizedQuantity", "1000",
                            "firstDocumentNo", "FT/2026/1",
                            "lastDocumentNo", "FT/2026/1000"));
        }

        @Override
        public Map<String, Object> listarSeries(Map<String, Object> fullRequest) {
            listRequest = fullRequest;
            return listResponse;
        }

        @Override
        public Map<String, Object> validarDocumento(Map<String, Object> fullRequest) {
            return Map.of();
        }
    }
}

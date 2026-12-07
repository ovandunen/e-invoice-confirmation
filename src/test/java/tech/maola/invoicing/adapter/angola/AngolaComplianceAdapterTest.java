package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.adapter.angola.client.InMemoryAgtClient;
import tech.maola.invoicing.adapter.angola.crypto.JwsSigner;
import tech.maola.invoicing.domain.CountryCode;
import tech.maola.invoicing.domain.DocumentIdentity;
import tech.maola.invoicing.domain.DocumentType;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.domain.Series;
import tech.maola.invoicing.domain.SubmissionResult;
import tech.maola.invoicing.domain.TaxCode;
import tech.maola.invoicing.domain.TaxType;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Proves the AGT lifecycle end-to-end against {@link InMemoryAgtClient},
 * without spinning up a CDI container. The adapter is constructed by hand with
 * in-memory credentials + a real (generated) RSA key pair, so the JWS signing
 * path is exercised with nimbus-jose-jwt, not just the stub fallback.
 */
class AngolaComplianceAdapterTest {

    private InMemoryAgtClient agt;
    private AngolaComplianceAdapter adapter;
    private PrivateKey emitterKey;

    @BeforeEach
    void setUp() throws Exception {
        agt = new InMemoryAgtClient();
        // Real RSA key so JwsSigner exercises nimbus-jose-jwt, not the stub.
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        emitterKey = pair.getPrivate();

        SoftwareCredentialProvider sw = new SoftwareCredentialProvider(
                "TMS-Compliance", "0.1.0", "AGT-VALID-TEST");
        EmitterCredentialProvider em = new EmitterCredentialProvider(
                "AO541700100", "user", "pass", emitterKey);
        adapter = new AngolaComplianceAdapter(agt, sw, em);
    }

    @Test
    void submit_returnsPendingWithRequestId_thenPollingTransitionsToAccepted() {
        Invoice invoice = sampleInvoice();
        SubmissionResult submitted = adapter.submit(invoice);

        // AGT returns a synchronous receipt → PENDING, never ACCEPTED directly.
        assertThat(submitted.status()).isEqualTo(SubmissionResult.Status.PENDING);
        assertThat(submitted.authorityReference()).contains("|");
        String ref = submitted.authorityReference();

        // First poll → resultCode 8 (still in progress) → PENDING.
        SubmissionResult firstPoll = adapter.queryStatus(ref);
        assertThat(firstPoll.status()).isEqualTo(SubmissionResult.Status.PENDING);

        // Second poll → resultCode 0 → ACCEPTED, with reportUrl artefact.
        SubmissionResult secondPoll = adapter.queryStatus(ref);
        assertThat(secondPoll.status()).isEqualTo(SubmissionResult.Status.ACCEPTED);
        assertThat(secondPoll.artefacts()).containsKey("reportUrl");
        assertThat(secondPoll.artefacts().get("reportUrl")).startsWith("https://sifphml.minfin.gov.ao/report/");
    }

    @Test
    void submitBatch_sharesOneRequestIdAcrossAllDocuments() {
        List<Invoice> batch = List.of(sampleInvoice(), sampleInvoice(), sampleInvoice());
        List<SubmissionResult> results = adapter.submitBatch(batch);

        assertThat(results).hasSize(3);
        // All share the same requestID (the part before '|').
        String firstReq = results.get(0).authorityReference().split("\\|", 2)[0];
        assertThat(results).allSatisfy(r ->
                assertThat(r.authorityReference()).startsWith(firstReq + "|"));
        assertThat(results).allSatisfy(r ->
                assertThat(r.status()).isEqualTo(SubmissionResult.Status.PENDING));
    }

    @Test
    void solicitarSerie_resultCodes7And8AreNotFinal() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.serieResponse = Map.of("resultCode", "8");
        adapter = adapterWith(recording);
        Throwable thrown = catchThrowable(() -> adapter.registerSeries(
                tech.maola.invoicing.domain.Series.forAngolaRequest(DocumentType.FT, 2026, "N")));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("AGT_SERIES_NOT_FINAL");
    }

    @Test
    void seriesYear_systemYearOnlyThrough15December() {
        AngolaComplianceAdapter onTheDay = adapterAt("2026-12-15T23:00:00Z");
        assertThat(onTheDay.registerSeries(tech.maola.invoicing.domain.Series.forAngolaRequest(
                DocumentType.FT, 2026, "N")).seriesYear()).isEqualTo(2026);
        assertThatThrownBy(() -> onTheDay.registerSeries(tech.maola.invoicing.domain.Series.forAngolaRequest(
                DocumentType.FT, 2027, "N")))
                .isInstanceOf(ComplianceException.class)
                .extracting(e -> ((ComplianceException) e).code())
                .isEqualTo("E33");

        AngolaComplianceAdapter nextDay = adapterAt("2026-12-16T00:00:00Z");
        assertThat(nextDay.registerSeries(tech.maola.invoicing.domain.Series.forAngolaRequest(
                DocumentType.FT, 2027, "N")).seriesYear()).isEqualTo(2027);
        assertThatThrownBy(() -> nextDay.registerSeries(tech.maola.invoicing.domain.Series.forAngolaRequest(
                DocumentType.FT, 2028, "N")))
                .isInstanceOf(ComplianceException.class);
    }

    @Test
    void timestamps_comeFromTheInjectedClock() {
        RecordingAgtClient recording = new RecordingAgtClient();
        Clock fixed = Clock.fixed(Instant.parse("2026-03-01T00:00:00Z"), ZoneOffset.UTC);
        adapter = new AngolaComplianceAdapter(
                recording,
                new SoftwareCredentialProvider("TMS-Compliance", "0.1.0", "AGT-VALID-TEST"),
                new EmitterCredentialProvider("AO541700100", "user", "pass", emitterKey),
                fixed,
                30);
        adapter.submit(sampleInvoice());
        assertThat(recording.lastRegistar).containsEntry("submissionTimeStamp", "2026-03-01T00:00:00Z");
    }

    @Test
    void submitBatch_honoursConfiguredLimit() {
        AngolaComplianceAdapter limited = new AngolaComplianceAdapter(
                agt,
                new SoftwareCredentialProvider("TMS-Compliance", "0.1.0", "AGT-VALID-TEST"),
                new EmitterCredentialProvider("AO541700100", "user", "pass", emitterKey),
                2);
        assertThatThrownBy(() -> limited.submitBatch(List.of(sampleInvoice(), sampleInvoice(), sampleInvoice())))
                .isInstanceOf(ComplianceException.class)
                .hasMessageContaining("2");
    }

    @Test
    void submitBatch_rejectsMoreThan30Invoices() {
        List<Invoice> tooMany = new ArrayList<>();
        for (int i = 0; i < 31; i++) tooMany.add(sampleInvoice());
        assertThatThrownBy(() -> adapter.submitBatch(tooMany))
                .isInstanceOf(ComplianceException.class)
                .hasMessageContaining("30");
    }

    @Test
    void submitBatch_rejectsEmptyBatch() {
        assertThatThrownBy(() -> adapter.submitBatch(List.of()))
                .isInstanceOf(ComplianceException.class);
    }

    @Test
    void submit_rejectsInvoicesThatDontReconcile() {
        Invoice bad = new Invoice(
                UUID.randomUUID(), "AO541700100", "Bad Co.", null, "AO",
                DocumentType.FT, "AOA", LocalDate.now(),
                List.of(new Invoice.Line("x", new BigDecimal("1"), new BigDecimal("10"),
                        TaxType.IVA, TaxCode.NOR, null, new BigDecimal("14"),
                        new BigDecimal("10"), new BigDecimal("1.40"))),
                new BigDecimal("10"), new BigDecimal("1.40"),
                new BigDecimal("99.99")); // gross is wrong
        Throwable thrown = catchThrowable(() -> adapter.submit(bad));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("E24");
    }

    @Test
    void registerSeries_returnsAgtAuthorizedRange() {
        var request = tech.maola.invoicing.domain.Series.forAngolaRequest(DocumentType.FT, 2026, "N");
        var registered = adapter.registerSeries(request);

        assertThat(registered.code()).contains("FT 2026/");
        assertThat(registered.authorizedQuantity()).isEqualTo(1000);
        assertThat(registered.firstDocumentNo()).startsWith("FT/2026/");
        assertThat(registered.lastDocumentNo()).contains("1000");
    }

    @Test
    void country_isAngola() {
        assertThat(adapter.country()).isEqualTo(CountryCode.AO);
    }

    @Test
    void lineNumbers_startAtOneAndIncrement() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        Invoice.Line first = line("first", "1", "100.00", "14.00");
        Invoice.Line second = line("second", "2", "50.00", "14.00");
        adapter.submit(invoiceWith(List.of(first, second), "200.00", "28.00", "228.00"));

        assertThat(lineNumbers(recording)).containsExactly("1", "2");
    }

    @Test
    void documents_areStoredPerTaxpayer() {
        InMemoryAgtClient client = new InMemoryAgtClient();
        client.registarFactura(Map.of(
                "taxRegistrationNumber", "A",
                "documents", List.of(Map.of("documentNo", "FT 1", "companyName", "Alpha"))));
        client.registarFactura(Map.of(
                "taxRegistrationNumber", "B",
                "documents", List.of(Map.of("documentNo", "FT 1", "companyName", "Beta"))));

        assertThat(companyName(client, "A")).isEqualTo("Alpha");
        assertThat(companyName(client, "B")).isEqualTo("Beta");
    }

    @SuppressWarnings("unchecked")
    private static String companyName(InMemoryAgtClient client, String nif) {
        Map<String, Object> response = client.consultarFactura(Map.of(
                "taxRegistrationNumber", nif,
                "invoiceNo", "FT 1"));
        return String.valueOf(((Map<String, Object>) response.get("document")).get("companyName"));
    }

    @Test
    void obterEstado_concurrentPollsAdvanceOnceEach() throws Exception {
        InMemoryAgtClient client = new InMemoryAgtClient();
        Map<String, Object> registered = client.registarFactura(Map.of(
                "documents", List.of(Map.of("documentNo", "FT 1"))));
        String requestId = String.valueOf(registered.get("requestID"));
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> pollAfter(barrier, client, requestId));
            var second = pool.submit(() -> pollAfter(barrier, client, requestId));
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder("8", "0");
        } finally {
            pool.shutdownNow();
        }
    }

    private static String pollAfter(CyclicBarrier barrier, InMemoryAgtClient client, String requestId)
            throws Exception {
        barrier.await();
        return String.valueOf(client.obterEstado(Map.of("requestID", requestId)).get("resultCode"));
    }

    @Test
    void inProgressPoll_doesNotMarkDocumentsInvalid() {
        InMemoryAgtClient client = new InMemoryAgtClient();
        Map<String, Object> registered = client.registarFactura(Map.of(
                "taxRegistrationNumber", "AO1",
                "documents", List.of(Map.of("documentNo", "FT 1"))));
        Map<String, Object> estado = client.obterEstado(Map.of(
                "requestID", registered.get("requestID")));
        assertThat(estado.get("resultCode")).isEqualTo("8");
        assertThat(estado.get("documentStatusList")).isEqualTo(List.of());
    }

    @Test
    void solicitarSerie_resultCode9IsCancelled() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.serieResponse = Map.of("resultCode", "9");
        adapter = adapterWith(recording);
        Throwable thrown = catchThrowable(() -> adapter.registerSeries(
                Series.forAngolaRequest(DocumentType.FT, 2026, "N")));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("CANCELLED");
        assertThat(thrown).hasMessage("AGT resultCode 9: processing cancelled");
    }

    @Test
    void unknownRegistarOutcomeCarriesTheBatch() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.registarFailure = new UnknownOutcomeException("registarFactura");
        adapter = adapterWith(recording);
        Invoice invoice = sampleInvoice();
        String documentNo = "FT " + invoice.issueDate().getYear() + "/A/"
                + invoice.id().toString().substring(0, 8);
        Throwable thrown = catchThrowable(() -> adapter.submit(invoice));
        assertThat(thrown).isInstanceOf(UnknownOutcomeException.class);
        UnknownOutcomeException error = (UnknownOutcomeException) thrown;
        assertThat(error.service()).isEqualTo("registarFactura");
        assertThat(error.submissionUUID()).isEqualTo(recording.lastRegistar.get("submissionUUID"));
        assertThat(error.documentNumbers()).containsExactly(documentNo);
        assertThat(error.getMessage()).contains(error.submissionUUID()).contains(documentNo);
        assertThat(error.getMessage()).doesNotContain("pass").doesNotContain("user");
        assertThat(error.toString()).doesNotContain("pass").doesNotContain("user");
        assertThat(error.getCause()).isNull();
    }

    @Test
    void unknownSeriesOutcomeCarriesTheRequest() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.serieFailure = new UnknownOutcomeException("solicitarSerie");
        adapter = adapterWith(recording);
        Throwable thrown = catchThrowable(() -> adapter.registerSeries(
                Series.forAngolaRequest(DocumentType.FT, 2026, "N")));
        assertThat(thrown).isInstanceOf(UnknownOutcomeException.class);
        UnknownOutcomeException error = (UnknownOutcomeException) thrown;
        assertThat(error.service()).isEqualTo("solicitarSerie");
        assertThat(error.submissionUUID()).isEqualTo(recording.lastSolicitar.get("submissionUUID"));
        assertThat(error.documentNumbers()).isEmpty();
        assertThat(error.seriesYear()).isEqualTo(2026);
        assertThat(error.documentType()).isEqualTo("FT");
        assertThat(error.getMessage()).contains("2026").contains("FT");
        assertThat(error.getMessage()).doesNotContain("pass");
        assertThat(error.toString()).doesNotContain("pass");
    }

    @Test
    void forAngolaRequest_readsValidFromFromTheClock() {
        Clock clock = Clock.fixed(Instant.parse("2026-03-01T00:00:00Z"), ZoneOffset.UTC);
        Series dated = Series.forAngolaRequest(DocumentType.FT, 2026, "N", clock);
        assertThat(dated.validFrom()).isEqualTo(LocalDate.of(2026, 3, 1));
        assertThat(Series.forAngolaRequest(DocumentType.FT, 2026, "N").validFrom())
                .isEqualTo(LocalDate.now(Clock.systemDefaultZone()));
    }

    @Test
    void resultCode9_mapsToCancelled() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.estadoResponse = Map.of("resultCode", "9");
        adapter = adapterWith(recording);
        SubmissionResult result = adapter.queryStatus("req-1|FT 2026/1");
        assertThat(result.status()).isEqualTo(SubmissionResult.Status.CANCELLED);
        assertThat(result.authorityReference()).isEqualTo("req-1|FT 2026/1");
    }

    @Test
    void resultCode1_missingDocumentIsAnError() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.estadoResponse = Map.of(
                "resultCode", "1",
                "documentStatusList", List.of(Map.of(
                        "documentNo", "FT 2026/other",
                        "documentStatus", "V")));
        adapter = adapterWith(recording);
        Throwable thrown = catchThrowable(() -> adapter.queryStatus("req-1|FT 2026/missing"));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("AGT_DOCUMENT_MISSING");
    }

    @Test
    void consultarFactura_failurePropagatesFromQueryStatus() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.estadoResponse = Map.of("requestID", "req-1", "resultCode", "0");
        recording.consultarFailure = new IllegalStateException("agt call failed");
        adapter = adapterWith(recording);
        assertThatThrownBy(() -> adapter.queryStatus("req-1|FT 2026/1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("agt call failed");
    }

    @Test
    void registarFactura_errorListIsARejectionEvenWhenRequestIdIsPresent() {
        RecordingAgtClient recording = new RecordingAgtClient();
        recording.registarResponse = Map.of(
                "requestID", "req-should-not-be-pending",
                "errorList", List.of(Map.of(
                        "idError", "E04",
                        "descriptionError", "numberOfEntries does not match documents")));
        adapter = adapterWith(recording);
        Throwable thrown = catchThrowable(() -> adapter.submit(sampleInvoice()));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        ComplianceException error = (ComplianceException) thrown;
        assertThat(error.code()).isEqualTo("E04");
        assertThat(error).hasMessageContaining("numberOfEntries does not match documents");
    }

    @Test
    void registarFactura_usesAFreshUuidV4PerSubmission() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        Invoice invoice = sampleInvoice();
        adapter.submit(invoice);
        String first = String.valueOf(recording.lastRegistar.get("submissionUUID"));
        adapter.submit(invoice);
        String second = String.valueOf(recording.lastRegistar.get("submissionUUID"));

        assertThat(first).isNotEqualTo(invoice.id().toString()).isNotEqualTo(second);
        assertThat(first).matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }

    @Test
    void submit_requiresTaxExemptionWhenIseOrNotSubject() {
        Invoice.Line ise = new Invoice.Line(
                "x", BigDecimal.ONE, new BigDecimal("10.00"),
                TaxType.IVA, TaxCode.ISE, null, BigDecimal.ZERO,
                new BigDecimal("10.00"), BigDecimal.ZERO);
        Throwable missing = catchThrowable(() -> adapter.submit(
                invoiceWith(List.of(ise), "10.00", "0.00", "10.00")));
        assertThat(missing).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) missing).code()).isEqualTo("TAX_EXEMPTION_REQUIRED");

        Invoice.Line ns = new Invoice.Line(
                "x", BigDecimal.ONE, new BigDecimal("10.00"),
                TaxType.NS, null, " ", BigDecimal.ZERO,
                new BigDecimal("10.00"), BigDecimal.ZERO);
        Throwable blank = catchThrowable(() -> adapter.submit(
                invoiceWith(List.of(ns), "10.00", "0.00", "10.00")));
        assertThat(((ComplianceException) blank).code()).isEqualTo("TAX_EXEMPTION_REQUIRED");

        Invoice.Line exempt = new Invoice.Line(
                "x", BigDecimal.ONE, new BigDecimal("10.00"),
                TaxType.IVA, TaxCode.ISE, "M10", BigDecimal.ZERO,
                new BigDecimal("10.00"), BigDecimal.ZERO);
        assertThat(adapter.submit(invoiceWith(List.of(exempt), "10.00", "0.00", "10.00")).status())
                .isEqualTo(SubmissionResult.Status.PENDING);

        Invoice.Line wrongTable = new Invoice.Line(
                "x", BigDecimal.ONE, new BigDecimal("10.00"),
                TaxType.IVA, TaxCode.ISE, "S01", BigDecimal.ZERO,
                new BigDecimal("10.00"), BigDecimal.ZERO);
        Throwable wrong = catchThrowable(() -> adapter.submit(
                invoiceWith(List.of(wrongTable), "10.00", "0.00", "10.00")));
        assertThat(wrong).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) wrong).code()).isEqualTo("TAX_EXEMPTION_REQUIRED");

        Invoice.Line unknown = new Invoice.Line(
                "x", BigDecimal.ONE, new BigDecimal("10.00"),
                TaxType.NS, null, "NOPE", BigDecimal.ZERO,
                new BigDecimal("10.00"), BigDecimal.ZERO);
        Throwable notListed = catchThrowable(() -> adapter.submit(
                invoiceWith(List.of(unknown), "10.00", "0.00", "10.00")));
        assertThat(notListed).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) notListed).code()).isEqualTo("TAX_EXEMPTION_REQUIRED");
    }

    @Test
    void taxContribution_roundsUpToNextCent() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        // 0.1844 * 1% = 0.001844, which rounds up to 0.01. Half-up would stay 0.00.
        Invoice.Line rounded = new Invoice.Line(
                "x", new BigDecimal("1"), new BigDecimal("0.1844"),
                TaxType.IVA, TaxCode.NOR, null, new BigDecimal("1"),
                new BigDecimal("0.1844"), new BigDecimal("0.01"));
        adapter.submit(invoiceWith(List.of(rounded), "0.1844", "0.01", "0.1944"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> taxes = (List<Map<String, Object>>) firstLine(recording).get("taxes");
        assertThat(taxes.get(0)).containsEntry("taxContribution", "0.01");

        Invoice.Line notRounded = new Invoice.Line(
                "x", new BigDecimal("1"), new BigDecimal("0.1844"),
                TaxType.IVA, TaxCode.NOR, null, new BigDecimal("1"),
                new BigDecimal("0.1844"), new BigDecimal("0.00"));
        Throwable thrown = catchThrowable(() -> adapter.submit(
                invoiceWith(List.of(notRounded), "0.1844", "0.00", "0.1844")));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("TAX_ROUNDING");
    }

    @Test
    void submit_rejectsLineWhoseNetIsNotQuantityTimesUnitPrice() {
        Invoice.Line bad = new Invoice.Line(
                "x", new BigDecimal("2"), new BigDecimal("10.00"),
                TaxType.IVA, TaxCode.NOR, null, new BigDecimal("14"),
                new BigDecimal("15.00"), new BigDecimal("2.10"));
        Invoice invoice = invoiceWith(List.of(bad), "15.00", "2.10", "17.10");
        Throwable thrown = catchThrowable(() -> adapter.submit(invoice));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("E21");
    }

    @Test
    void submit_rejectsUnsupportedCurrencyTypeAndStatus() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        Invoice.Line priced = line("ride", "1", "10.00", "1.40");

        Invoice usd = new Invoice(
                UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                null, "AO", DocumentType.FT, "USD", LocalDate.of(2026, 11, 27),
                List.of(priced), new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"));
        assertUnsupported(usd);
        assertThat(recording.lastRegistar).isNull();

        for (DocumentType type : List.of(DocumentType.NC, DocumentType.AR, DocumentType.RC, DocumentType.RG)) {
            Invoice unsupported = new Invoice(
                    UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                    null, "AO", type, "AOA", LocalDate.of(2026, 11, 27),
                    List.of(priced), new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"));
            assertUnsupported(unsupported);
        }
        assertThatThrownBy(() -> AngolaComplianceAdapter.requireDocumentStatus("A"))
                .isInstanceOf(ComplianceException.class);
        assertThatThrownBy(() -> AngolaComplianceAdapter.requireDocumentStatus("R"))
                .isInstanceOf(ComplianceException.class);
        AngolaComplianceAdapter.requireDocumentStatus("N");
        AngolaComplianceAdapter.requireDocumentStatus("C");

        adapter.submit(sampleInvoice());
        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) submittedDocument(recording).get("documentTotals");
        assertThat(totals).doesNotContainKey("currency");
        assertThat(submittedDocument(recording)).containsEntry("documentStatus", "N");
    }

    private void assertUnsupported(Invoice invoice) {
        Throwable thrown = catchThrowable(() -> adapter.submit(invoice));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("UNSUPPORTED_DOCUMENT");
    }

    @Test
    void submit_rejectsIssuerThatDoesNotMatchEmitterNif() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        Invoice otherIssuer = new Invoice(
                UUID.randomUUID(), "AO999999999", "Other Lda.",
                null, "AO", DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                List.of(line("ride", "1", "10.00", "1.40")),
                new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"));
        Throwable thrown = catchThrowable(() -> adapter.submit(otherIssuer));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("ISSUER_MISMATCH");
        assertThat(recording.lastRegistar).isNull();
    }

    @Test
    void softwareCredential_canSignWithASuppliedKey() {
        assertThat(new SoftwareCredentialProvider("a", "b", "c").softwarePrivateKey()).isNull();
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = new AngolaComplianceAdapter(
                recording,
                new SoftwareCredentialProvider("TMS-Compliance", "0.1.0", "AGT-VALID-TEST", emitterKey),
                new EmitterCredentialProvider("AO541700100", "user", "pass", emitterKey));
        adapter.submit(sampleInvoice());
        @SuppressWarnings("unchecked")
        Map<String, Object> softwareInfo = (Map<String, Object>) recording.lastRegistar.get("softwareInfo");
        assertThat(String.valueOf(softwareInfo.get("jwsSoftwareSignature"))).startsWith("ey");
    }

    @Test
    void registarFactura_rejectsGenericInvoiceType() {
        Invoice generic = new Invoice(
                UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                "500012345", "AO", DocumentType.GF, "AOA", LocalDate.of(2026, 11, 27),
                List.of(line("ride", "1", "10.00", "1.40")),
                new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"));
        Throwable thrown = catchThrowable(() -> adapter.submit(generic));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("UNSUPPORTED_DOCUMENT");

        assertThat(adapter.registerSeries(tech.maola.invoicing.domain.Series.forAngolaRequest(
                DocumentType.GF, 2026, "N")).documentType()).isEqualTo(DocumentType.GF);
    }

    @Test
    void unidentifiedCustomerTaxId_isOnlyForDomesticBuyers() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        adapter.submit(sampleInvoice());
        assertThat(submittedDocument(recording)).containsEntry("customerTaxID", "999999999");

        Invoice foreign = new Invoice(
                UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                null, "PT", DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                List.of(line("ride", "1", "10.00", "1.40")),
                new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"));
        adapter.submit(foreign);
        assertThat(submittedDocument(recording)).doesNotContainKey("customerTaxID");
        assertThat(submittedDocument(recording)).containsEntry("customerCountry", "PT");

        RecordingAgtClient sentinelRecording = new RecordingAgtClient();
        adapter = adapterWith(sentinelRecording);
        Invoice foreignSentinel = new Invoice(
                UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                "999999999", "PT", DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                List.of(line("ride", "1", "10.00", "1.40")),
                new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"));
        Throwable thrown = catchThrowable(() -> adapter.submit(foreignSentinel));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("UNSUPPORTED_DOCUMENT");
        assertThat(sentinelRecording.lastRegistar).isNull();
    }

    @Test
    void submit_usesCallerDocumentNumberWhenSupplied() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        Invoice invoice = invoiceWithIdentity(DocumentIdentity.number("FT 2026/A/1"));
        adapter.submit(invoice);
        assertThat(submittedDocument(recording)).containsEntry("documentNo", "FT 2026/A/1");
        assertThat(submittedDocument(recording)).containsEntry("documentStatus", "N");
        assertThat(submittedDocument(recording)).doesNotContainKey("rejectedDocumentNo");
    }

    @Test
    void submit_sendsStatusCWithTheRejectedDocumentNumber() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        adapter.submit(invoiceWithIdentity(DocumentIdentity.correction("FT 2026/A/2", "FT 2026/A/1")));
        assertThat(submittedDocument(recording)).containsEntry("documentNo", "FT 2026/A/2");
        assertThat(submittedDocument(recording)).containsEntry("documentStatus", "C");
        assertThat(submittedDocument(recording)).containsEntry("rejectedDocumentNo", "FT 2026/A/1");
    }

    @Test
    void submit_rejectsStatusCWithoutRejectedDocumentNumber() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        Invoice invoice = invoiceWithIdentity(new DocumentIdentity("FT 2026/A/2", "C", " "));
        Throwable thrown = catchThrowable(() -> adapter.submit(invoice));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("UNSUPPORTED_DOCUMENT");
        assertThat(recording.lastRegistar).isNull();
    }

    @Test
    void submit_sendsCallerProductCodeAndUnit() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        Invoice.Line priced = new Invoice.Line(
                "ride", new BigDecimal("1"), new BigDecimal("10.00"),
                TaxType.IVA, TaxCode.NOR, null, new BigDecimal("14"),
                new BigDecimal("10.00"), new BigDecimal("1.40"),
                "RIDE", "KM");
        adapter.submit(invoiceWith(List.of(priced), "10.00", "1.40", "11.40"));
        assertThat(firstLine(recording)).containsEntry("productCode", "RIDE");
        assertThat(firstLine(recording)).containsEntry("unitOfMeasure", "KM");
    }

    @Test
    void lines_sendCreditAmountOnly() {
        RecordingAgtClient recording = new RecordingAgtClient();
        adapter = adapterWith(recording);
        adapter.submit(sampleInvoice());

        Map<String, Object> line = firstLine(recording);
        assertThat(line).containsEntry("creditAmount", "5000.00");
        assertThat(line).doesNotContainKey("debitAmount");
    }

    @Test
    void submit_rejectsEmptyLines() {
        Invoice emptyLines = new Invoice(
                UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                null, "AO", DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                List.of(),
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        Throwable thrown = catchThrowable(() -> adapter.submit(emptyLines));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("E26");
    }

    @Test
    void queryStatus_rejectsBlankRequestId() {
        Throwable thrown = catchThrowable(() -> adapter.queryStatus(""));
        assertThat(thrown).isInstanceOf(ComplianceException.class);
        assertThat(((ComplianceException) thrown).code()).isEqualTo("AGT_REQUEST");
    }

    @Test
    void listarSeries_returnsSeriesInfoKey() {
        assertThat(agt.listarSeries(Map.of())).containsKey("seriesInfo");
        assertThat(agt.listarSeries(Map.of())).doesNotContainKey("series");
    }

    @Test
    void jwsSigner_isDeterministicForSameClaims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("a", "1");
        claims.put("b", "2");
        String s1 = JwsSigner.sign(claims, emitterKey);
        String s2 = JwsSigner.sign(new LinkedHashMap<>(claims), emitterKey);
        // Same key + same canonical claims → identical compact JWS.
        assertThat(s1).isEqualTo(s2);
        // Real JWS (not the stub) — stub starts with "jws-stub:".
        assertThat(s1).startsWith("ey");
    }

    @Test
    void jwsSigner_returnsStubWhenNoKey() {
        Map<String, Object> claims = Map.of("a", "1");
        String s = JwsSigner.sign(claims, null);
        assertThat(s).startsWith("jws-stub:");
    }

    @Test
    void jwsSigner_canonicalJsonIgnoresInsertionOrder() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("z", "1"); a.put("a", "2");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("a", "2"); b.put("z", "1");
        // Both produce the same signature with the same key.
        assertThat(JwsSigner.sign(a, emitterKey)).isEqualTo(JwsSigner.sign(b, emitterKey));
    }

    // --- helpers ------------------------------------------------------------

    private AngolaComplianceAdapter adapterAt(String instant) {
        return new AngolaComplianceAdapter(
                new InMemoryAgtClient(),
                new SoftwareCredentialProvider("TMS-Compliance", "0.1.0", "AGT-VALID-TEST"),
                new EmitterCredentialProvider("AO541700100", "user", "pass", emitterKey),
                Clock.fixed(Instant.parse(instant), ZoneOffset.UTC),
                30);
    }

    private AngolaComplianceAdapter adapterWith(AgtClient client) {
        return new AngolaComplianceAdapter(
                client,
                new SoftwareCredentialProvider("TMS-Compliance", "0.1.0", "AGT-VALID-TEST"),
                new EmitterCredentialProvider("AO541700100", "user", "pass", emitterKey));
    }

    private static Invoice.Line line(String description, String quantity, String unitPrice, String tax) {
        BigDecimal qty = new BigDecimal(quantity);
        BigDecimal price = new BigDecimal(unitPrice);
        return new Invoice.Line(description, qty, price, TaxType.IVA, TaxCode.NOR, null,
                new BigDecimal("14"), price.multiply(qty), new BigDecimal(tax));
    }

    private static Invoice invoiceWith(List<Invoice.Line> lines, String net, String tax, String gross) {
        return new Invoice(UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                null, "AO", DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                lines, new BigDecimal(net), new BigDecimal(tax), new BigDecimal(gross));
    }

    private static Invoice invoiceWithIdentity(DocumentIdentity identity) {
        Invoice.Line priced = line("ride", "1", "10.00", "1.40");
        return new Invoice(UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                null, "AO", DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                List.of(priced), new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"),
                identity);
    }

    @SuppressWarnings("unchecked")
    private static List<String> lineNumbers(RecordingAgtClient recording) {
        List<Map<String, Object>> documents =
                (List<Map<String, Object>>) recording.lastRegistar.get("documents");
        List<Map<String, Object>> lines = (List<Map<String, Object>>) documents.get(0).get("lines");
        return lines.stream().map(l -> String.valueOf(l.get("lineNumber"))).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> submittedDocument(RecordingAgtClient recording) {
        List<Map<String, Object>> documents =
                (List<Map<String, Object>>) recording.lastRegistar.get("documents");
        return documents.get(0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstLine(RecordingAgtClient recording) {
        List<Map<String, Object>> documents =
                (List<Map<String, Object>>) recording.lastRegistar.get("documents");
        List<Map<String, Object>> lines = (List<Map<String, Object>>) documents.get(0).get("lines");
        return lines.get(0);
    }

    private Invoice sampleInvoice() {
        Invoice.Line line = new Invoice.Line(
                "Taxi ride Luanda → Talatona",
                new BigDecimal("1"), new BigDecimal("5000.00"),
                TaxType.IVA, TaxCode.NOR, null,
                new BigDecimal("14"),
                new BigDecimal("5000.00"), new BigDecimal("700.00"));
        return new Invoice(
                UUID.randomUUID(),
                "AO541700100",
                "Demo Courier Angola Lda.",
                null,
                "AO",
                DocumentType.FT,
                "AOA",
                LocalDate.now(),
                List.of(line),
                new BigDecimal("5000.00"),
                new BigDecimal("700.00"),
                new BigDecimal("5700.00"));
    }

    /** Records the last registarFactura body and delegates everything else. */
    private static final class RecordingAgtClient implements AgtClient {
        private final InMemoryAgtClient delegate = new InMemoryAgtClient();
        private Map<String, Object> lastRegistar;
        private Map<String, Object> registarResponse;
        private Map<String, Object> estadoResponse;
        private RuntimeException consultarFailure;
        private Map<String, Object> serieResponse;
        private RuntimeException registarFailure;
        private RuntimeException serieFailure;
        private Map<String, Object> lastSolicitar;

        @Override
        public Map<String, Object> registarFactura(Map<String, Object> fullRequest) {
            lastRegistar = fullRequest;
            if (registarFailure != null) {
                throw registarFailure;
            }
            return registarResponse != null ? registarResponse : delegate.registarFactura(fullRequest);
        }

        @Override
        public Map<String, Object> obterEstado(Map<String, Object> fullRequest) {
            return estadoResponse != null ? estadoResponse : delegate.obterEstado(fullRequest);
        }

        @Override
        public Map<String, Object> listarFacturas(Map<String, Object> fullRequest) {
            return delegate.listarFacturas(fullRequest);
        }

        @Override
        public Map<String, Object> consultarFactura(Map<String, Object> fullRequest) {
            if (consultarFailure != null) {
                throw consultarFailure;
            }
            return delegate.consultarFactura(fullRequest);
        }

        @Override
        public Map<String, Object> solicitarSerie(Map<String, Object> fullRequest) {
            lastSolicitar = fullRequest;
            if (serieFailure != null) {
                throw serieFailure;
            }
            return serieResponse != null ? serieResponse : delegate.solicitarSerie(fullRequest);
        }

        @Override
        public Map<String, Object> listarSeries(Map<String, Object> fullRequest) {
            return delegate.listarSeries(fullRequest);
        }

        @Override
        public Map<String, Object> validarDocumento(Map<String, Object> fullRequest) {
            return delegate.validarDocumento(fullRequest);
        }
    }
}

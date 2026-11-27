package com.tms.compliance.adapter.angola;

import com.tms.compliance.adapter.angola.client.AgtClient;
import com.tms.compliance.adapter.angola.crypto.JwsSigner;
import com.tms.compliance.domain.CountryCode;
import com.tms.compliance.domain.DocumentType;
import com.tms.compliance.domain.Invoice;
import com.tms.compliance.domain.Series;
import com.tms.compliance.domain.SubmissionResult;
import com.tms.compliance.domain.TaxCode;
import com.tms.compliance.domain.TaxType;
import com.tms.compliance.spi.ComplianceException;
import com.tms.compliance.spi.CountryQualifier;
import com.tms.compliance.spi.InvoiceComplianceAdapter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Adapts the AGT e-invoice REST API (DS.120 v1.1) to the country-agnostic
 * {@link InvoiceComplianceAdapter} interface.
 *
 * <p>This is the <b>Adapter</b>; the Adaptee is {@link AgtClient}; the Target is
 * {@link InvoiceComplianceAdapter}.</p>
 *
 * <h2>What this adapter absorbs (per the real DS.120 spec)</h2>
 * <ul>
 *   <li><b>Synchronous-receipt + deferred-validation model.</b>
 *       {@code registarFactura} is synchronous (§4.1.2) and returns a
 *       {@code requestID} immediately. The actual invoice validation happens
 *       later — the caller polls {@code obterEstado} and maps
 *       {@code resultCode} (0/1/2/7/8/9) to ACCEPTED/PENDING/REJECTED/CANCELLED.
 *       The adapter's {@link #submit} therefore returns PENDING with the
 *       requestID; {@link #queryStatus} calls {@code obterEstado}.</li>
 *
 *   <li><b>Two JWS RS256 signatures on every registarFactura.</b>
 *       <ul>
 *         <li>{@code jwsSoftwareSignature} — over {@code softwareInfo}, signed
 *             with the software producer's private key
 *             ({@link SoftwareCredentialProvider}).</li>
 *         <li>{@code jwsDocumentSignature} — over the document fields
 *             (documentNo, taxRegistrationNumber, documentType, documentDate,
 *             customerTaxID, customerCountry, companyName, documentTotals),
 *             signed with the emitter's private key
 *             ({@link EmitterCredentialProvider}).</li>
 *       </ul>
 *       Subsequent calls ({@code obterEstado}, {@code solicitarSerie},
 *       {@code validarDocumento}) carry a third signature,
 *       {@code jwsSignature}, over {@code taxRegistrationNumber + requestID}
 *       (or relevant fields), also with the emitter's key.</li>
 *
 *   <li><b>Batch submission.</b> AGT accepts up to 30 invoices per
 *       {@code registarFactura} call (§4.1.6). The per-invoice
 *       {@link #submit(Invoice)} is a batch-of-one; a {@code submitBatch}
 *       would build a multi-document payload.</li>
 *
 *   <li><b>HTTP Basic Auth</b> with per-emitter Username/Password (§4.1.5),
 *       enforced by OWSM. The adapter resolves credentials per-tenant via
 *       {@link EmitterCredentialProvider}.</li>
 *
 *   <li><b>No base64 QR PNG — the artefact is a reportUrl.</b>
 *       {@code consultarFactura} returns a {@code reportUrl} inside the
 *       document object (§4.4); there is no base64 QR in the AGT spec. The
 *       printed QR is generated client-side by the emitter software from the
 *       validated document data. The adapter exposes the reportUrl via the
 *       {@link SubmissionResult#artefacts()} map under key {@code "reportUrl"}.</li>
 *
 *   <li><b>Mandatory softwareInfo on every request.</b> Every call carries
 *       the TMS vendor's identity (productId, productVersion,
 *       softwareValidationNumber) plus its JWS signature. Without
 *       softwareValidationNumber, every call fails with error E07.</li>
 *
 *   <li><b>Rich status mapping.</b> {@code obterEstado} resultCode:
 *       0→ACCEPTED, 1→partial (some valid, some invalid), 2→REJECTED (all
 *       invalid), 7→PENDING (premature, retry), 8→PENDING (still processing),
 *       9→CANCELLED.</li>
 * </ul>
 *
 * <p>Note how {@link com.tms.compliance.adapter.portugal.PortugalComplianceAdapter}
 * and this class have <em>identical</em> public interfaces but wildly different
 * internals. That is the adapter pattern paying off: the TMS Core is unaware of
 * any of this.</p>
 */
@ApplicationScoped
@CountryQualifier(CountryCode.AO)
public class AngolaComplianceAdapter implements InvoiceComplianceAdapter {

    private static final String SCHEMA_VERSION = "1.0";
    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    /**
     * Through this day of December, {@code solicitarSerie} may use only the system year.
     * From the next day, the following year is allowed as well.
     * Reading of DS.120 §4.5.27 ("até 15 de Dezembro"): unverified.
     */
    static final int SERIES_YEAR_SYSTEM_ONLY_THROUGH_DECEMBER_DAY = 15;

    private final AgtClient agt;
    private final SoftwareCredentialProvider softwareCredential;
    private final EmitterCredentialProvider emitterCredential;
    private final int maxDocumentsPerSubmission;
    private final Clock clock;

    public AngolaComplianceAdapter(AgtClient agt,
                                   SoftwareCredentialProvider softwareCredential,
                                   EmitterCredentialProvider emitterCredential) {
        this(agt, softwareCredential, emitterCredential, Clock.systemUTC(), 30);
    }

    @Inject
    public AngolaComplianceAdapter(AgtClient agt,
                                   SoftwareCredentialProvider softwareCredential,
                                   EmitterCredentialProvider emitterCredential,
                                   @ConfigProperty(name = "tms.compliance.ao.agt.max-documents", defaultValue = "30")
                                   int maxDocumentsPerSubmission) {
        this(agt, softwareCredential, emitterCredential, Clock.systemUTC(), maxDocumentsPerSubmission);
    }

    public AngolaComplianceAdapter(AgtClient agt,
                                   SoftwareCredentialProvider softwareCredential,
                                   EmitterCredentialProvider emitterCredential,
                                   Clock clock,
                                   int maxDocumentsPerSubmission) {
        this.agt = agt;
        this.softwareCredential = softwareCredential;
        this.emitterCredential = emitterCredential;
        this.clock = clock;
        if (maxDocumentsPerSubmission < 1) {
            throw new IllegalArgumentException("max documents per registarFactura must be at least 1");
        }
        this.maxDocumentsPerSubmission = maxDocumentsPerSubmission;
    }

    @Override
    public CountryCode country() {
        return CountryCode.AO;
    }

    // ---------------------------------------------------------------- submit

    @Override
    public SubmissionResult submit(Invoice invoice) {
        return submitBatch(List.of(invoice)).get(0);
    }

    /**
     * Real AGT batch submission (DS.120 §4.1.6): one {@code registarFactura}
     * call carrying up to 30 documents sharing one {@code submissionUUID} and
     * one software signature, each document carrying its own
     * {@code jwsDocumentSignature}.
     *
     * <p>At ~100 calls/day QoS this is the only way a high-volume courier TMS
     * stays under the ceiling: 30 invoices × 100 calls = 3,000 invoices/day.</p>
     */
    @Override
    public List<SubmissionResult> submitBatch(List<Invoice> invoices) {
        if (invoices == null || invoices.isEmpty()) {
            throw new ComplianceException("BATCH_EMPTY", "submitBatch requires at least one invoice");
        }
        if (invoices.size() > maxDocumentsPerSubmission) {
            throw new ComplianceException(
                    "AGT_BATCH_TOO_LARGE",
                    "AGT accepts at most " + maxDocumentsPerSubmission
                            + " invoices per registarFactura (DS.120 §4.1.6); got " + invoices.size());
        }
        for (Invoice invoice : invoices) {
            if (!emitterCredential.nif().equals(invoice.issuerTaxId())) {
                throw new ComplianceException(
                        "ISSUER_MISMATCH",
                        "invoice issuer " + invoice.issuerTaxId()
                                + " does not match the emitter credential NIF");
            }
        }
        invoices.forEach(this::requireSupported);
        invoices.forEach(this::reconcileTotals);

        Map<String, Object> request = buildRegistarFacturaRequest(invoices);
        Map<String, Object> response = agt.registarFactura(request);

        List<Map<String, Object>> errors = errorList(response);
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
                    "AGT rejected the submission: " + errorList(response));
        }

        // One PENDING result per invoice, all sharing the same requestID.
        return invoices.stream()
                .map(inv -> SubmissionResult.pending(
                        inv.id(),
                        requestId + "|" + deriveDocumentNo(inv),
                        "AGT acknowledged batch submission; poll obterEstado for per-document validation"))
                .toList();
    }

    // -------------------------------------------------------------- registerSeries

    @Override
    public Series registerSeries(Series series) {
        requireSeriesYear(series.seriesYear());
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("schemaVersion", SCHEMA_VERSION);
        request.put("submissionUUID", java.util.UUID.randomUUID().toString());
        request.put("taxRegistrationNumber", emitterCredential.nif());
        request.put("submissionTimeStamp", clock.instant().toString());
        request.put("softwareInfo", buildSoftwareInfo());
        request.put("jwsSignature", signRequest(emitterCredential.nif(), ""));
        request.put("seriesYear", String.valueOf(series.seriesYear()));
        request.put("documentType", series.documentType().name());
        request.put("establishmentNumber", "1");
        request.put("seriesContingencyIndicator", series.contingencyIndicator() != null ? series.contingencyIndicator() : "N");

        Map<String, Object> resp = agt.solicitarSerie(request);
        String resultCode = String.valueOf(resp.get("resultCode"));
        if ("7".equals(resultCode) || "8".equals(resultCode)) {
            throw new ComplianceException(
                    "AGT_SERIES_NOT_FINAL",
                    "AGT series request is not final (resultCode " + resultCode + ")");
        }
        if (!"0".equals(resultCode)) {
            throw new ComplianceException(
                    "AGT_SERIES_REJECTED",
                    "AGT rejected series request with resultCode " + resultCode + ": " + errorList(resp));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> seriesResult = (Map<String, Object>) resp.get("seriesFEResult");
        return new Series(
                String.valueOf(seriesResult.get("seriesCode")),
                series.documentType(),
                series.seriesYear(),
                series.validFrom(),
                null,                                   // authorityValidationCode (PT-only concept)
                Integer.parseInt(String.valueOf(seriesResult.get("authorizedQuantity"))),
                String.valueOf(seriesResult.get("firstDocumentNo")),
                String.valueOf(seriesResult.get("lastDocumentNo")),
                series.contingencyIndicator()
        );
    }

    // ------------------------------------------------------------ queryStatus

    @Override
    public SubmissionResult queryStatus(String authorityReference) {
        String[] parts = authorityReference.split("\\|", 2);
        String requestId = parts[0];
        String documentNo = parts.length > 1 ? parts[1] : null;

        Map<String, Object> obterEstadoRequest = new LinkedHashMap<>();
        obterEstadoRequest.put("schemaVersion", SCHEMA_VERSION);
        obterEstadoRequest.put("submissionUUID", java.util.UUID.randomUUID().toString());
        obterEstadoRequest.put("taxRegistrationNumber", emitterCredential.nif());
        obterEstadoRequest.put("submissionTimeStamp", clock.instant().toString());
        obterEstadoRequest.put("softwareInfo", buildSoftwareInfo());
        obterEstadoRequest.put("jwsSignature", signRequest(emitterCredential.nif(), requestId));
        obterEstadoRequest.put("requestID", requestId);

        Map<String, Object> estado = agt.obterEstado(obterEstadoRequest);
        String resultCode = String.valueOf(estado.get("resultCode"));

        return switch (resultCode) {
            case "0" -> SubmissionResult.accepted(null, authorityReference, fetchReportUrl(documentNo));
            case "1" -> {
                // Partial: some valid, some invalid. For a single invoice we look up its documentStatus.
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

    // ------------------------------------------------------ fetchQrCode (legacy)

    /**
     * AGT does not return a base64 QR PNG; the printed QR is generated
     * client-side from the validated document data. This method therefore
     * returns the reportUrl under the QR key as a convenience for callers
     * using the older single-QR-field contract, but new code should use
     * {@link SubmissionResult#artefacts()} directly.
     */
    @Override
    public Optional<String> fetchQrCode(String authorityReference) {
        String[] parts = authorityReference.split("\\|", 2);
        if (parts.length < 2) return Optional.empty();
        return Optional.ofNullable(fetchReportUrl(parts[1]).get("reportUrl"));
    }

    // ============================================================ private

    private Map<String, Object> buildRegistarFacturaRequest(List<Invoice> invoices) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("schemaVersion", SCHEMA_VERSION);
        request.put("submissionUUID", java.util.UUID.randomUUID().toString());
        request.put("taxRegistrationNumber", emitterCredential.nif());
        request.put("submissionTimeStamp", clock.instant().toString());
        request.put("softwareInfo", buildSoftwareInfo());
        request.put("numberOfEntries", String.valueOf(invoices.size()));
        request.put("documents", invoices.stream().map(this::toAgtDocument).toList());
        return request;
    }

    private Map<String, Object> buildSoftwareInfo() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("productId", softwareCredential.productId());
        detail.put("productVersion", softwareCredential.productVersion());
        detail.put("softwareValidationNumber", softwareCredential.softwareValidationNumber());

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("softwareInfoDetail", detail);
        info.put("jwsSoftwareSignature", signSoftwareInfo(detail));
        return info;
    }

    private Map<String, Object> toAgtDocument(Invoice invoice) {
        Map<String, Object> doc = new LinkedHashMap<>();
        String documentNo = deriveDocumentNo(invoice);
        doc.put("documentNo", documentNo);
        String documentStatus = "N";
        requireDocumentStatus(documentStatus);
        doc.put("documentStatus", documentStatus);
        doc.put("jwsDocumentSignature", signDocument(invoice, documentNo));
        doc.put("documentDate", invoice.issueDate().toString());
        doc.put("documentType", invoice.documentType().name());
        doc.put("systemEntryDate", clock.instant().toString());
        String customerTaxId = customerTaxId(invoice);
        if (customerTaxId != null) {
            doc.put("customerTaxID", customerTaxId);
        }
        doc.put("customerCountry", customerCountry(invoice));
        doc.put("companyName", invoice.issuerName());
        doc.put("lines", toAgtLines(invoice));
        doc.put("documentTotals", buildDocumentTotals(invoice));
        return doc;
    }

    private List<Map<String, Object>> toAgtLines(Invoice invoice) {
        List<Map<String, Object>> lines = new java.util.ArrayList<>();
        int lineNumber = 1;
        for (Invoice.Line line : invoice.lines()) {
            lines.add(toAgtLine(line, lineNumber));
            lineNumber++;
        }
        return lines;
    }

    private Map<String, Object> toAgtLine(Invoice.Line l, int lineNumber) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("lineNumber", String.valueOf(lineNumber));
        line.put("productCode", "SVC");
        line.put("productDescription", l.description());
        line.put("quantity", l.quantity().toPlainString());
        line.put("unitOfMeasure", "UN");
        line.put("unitPrice", l.unitPrice().toPlainString());
        line.put("unitPriceBase", l.unitPrice().toPlainString());
        line.put("creditAmount", l.lineNet().toPlainString());
        Map<String, Object> tax = new LinkedHashMap<>();
        tax.put("taxType", l.taxType().name());
        tax.put("taxCountryRegion", "AO");
        tax.put("taxCode", l.taxCode() != null ? l.taxCode().name() : "NOR");
        tax.put("taxPercentage", l.taxPercentage() != null ? l.taxPercentage().toPlainString() : "0");
        tax.put("taxContribution", moneyAtMostTwoDecimals(l.lineTax(), "taxContribution"));
        if (l.exemption() != null) tax.put("taxExemptionCode", l.exemption());
        line.put("taxes", List.of(tax));
        line.put("settlementAmount", "0");
        return line;
    }

    private Map<String, Object> buildDocumentTotals(Invoice invoice) {
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("taxPayable", moneyAtMostTwoDecimals(invoice.taxTotal(), "taxPayable"));
        totals.put("netTotal", invoice.netTotal().toPlainString());
        totals.put("grossTotal", invoice.grossTotal().toPlainString());
        return totals;
    }

    /** Only AOA and normal documents of a supported type are built. */
    private void requireSupported(Invoice invoice) {
        if (!"AOA".equals(invoice.currency())) {
            throw new ComplianceException(
                    "UNSUPPORTED_DOCUMENT",
                    "only AOA invoices can be submitted; got " + invoice.currency());
        }
        DocumentType type = invoice.documentType();
        if (type == DocumentType.GF || type == DocumentType.NC
                || type == DocumentType.AR || type == DocumentType.RC || type == DocumentType.RG) {
            throw new ComplianceException(
                    "UNSUPPORTED_DOCUMENT",
                    "document type " + type + " is not supported on registarFactura");
        }
    }

    static void requireDocumentStatus(String documentStatus) {
        if (!"N".equals(documentStatus)) {
            throw new ComplianceException(
                    "UNSUPPORTED_DOCUMENT",
                    "document status " + documentStatus + " is not supported; only N is");
        }
    }

    private String deriveDocumentNo(Invoice invoice) {
        // In production: derived from the AGT-issued series range (firstDocumentNo + sequence).
        // Skeleton uses the invoice id for stability.
        return "FT " + invoice.issueDate().getYear() + "/A/" + invoice.id().toString().substring(0, 8);
    }

    private Map<String, String> fetchReportUrl(String documentNo) {
        if (documentNo == null) return Map.of();
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("schemaVersion", SCHEMA_VERSION);
        req.put("submissionUUID", java.util.UUID.randomUUID().toString());
        req.put("taxRegistrationNumber", emitterCredential.nif());
        req.put("submissionTimeStamp", clock.instant().toString());
        req.put("softwareInfo", buildSoftwareInfo());
        req.put("jwsSignature", signRequest(emitterCredential.nif(), documentNo));
        req.put("invoiceNo", documentNo);
        Map<String, Object> resp = agt.consultarFactura(req);
        @SuppressWarnings("unchecked")
        Map<String, Object> document = (Map<String, Object>) resp.get("document");
        if (document == null) return Map.of();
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

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> errorList(Map<String, Object> response) {
        return (List<Map<String, Object>>) response.getOrDefault("errorList", List.of());
    }

    private void reconcileTotals(Invoice invoice) {
        for (Invoice.Line line : invoice.lines()) {
            BigDecimal expected = line.quantity().multiply(line.unitPrice());
            if (expected.compareTo(line.lineNet()) != 0) {
                throw new ComplianceException(
                        "E21",
                        "Line amount " + line.lineNet().toPlainString()
                                + " does not equal quantity * unitPriceBase (" + expected.toPlainString() + ")");
            }
            BigDecimal rate = line.taxPercentage() == null ? BigDecimal.ZERO : line.taxPercentage();
            BigDecimal expectedTax = line.lineNet().multiply(rate).divide(ONE_HUNDRED, 2, RoundingMode.UP);
            if (expectedTax.compareTo(line.lineTax()) != 0) {
                throw new ComplianceException(
                        "TAX_ROUNDING",
                        "taxContribution must be rounded up to the next cent; expected "
                                + expectedTax.toPlainString() + " but was " + line.lineTax().toPlainString());
            }
            boolean exemptionRequired = line.taxCode() == TaxCode.ISE || line.taxType() == TaxType.NS;
            if (exemptionRequired && (line.exemption() == null || line.exemption().isBlank())) {
                throw new ComplianceException(
                        "TAX_EXEMPTION_REQUIRED",
                        "taxExemptionCode is required when taxCode is ISE or taxType is NS");
            }
            if (exemptionRequired && !ExemptionCodes.loaded().validFor(line.taxType(), line.exemption())) {
                throw new ComplianceException(
                        "TAX_EXEMPTION_REQUIRED",
                        "taxExemptionCode is not in the annex for this tax type");
            }
        }
        BigDecimal computedNet = invoice.lines().stream()
                .map(Invoice.Line::lineNet)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal computedTax = invoice.lines().stream()
                .map(Invoice.Line::lineTax)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (computedNet.compareTo(invoice.netTotal()) != 0
                || computedTax.compareTo(invoice.taxTotal()) != 0
                || invoice.netTotal().add(invoice.taxTotal()).compareTo(invoice.grossTotal()) != 0) {
            throw new ComplianceException(
                    "TOTALS_MISMATCH",
                    "Invoice " + invoice.id() + " totals do not reconcile (AGT would reject with E22/E23/E24)");
        }
    }

    // ---- JWS RS256 signing (real, via nimbus-jose-jwt) --------------------
    // DS.120 §4.1.6 mandates three signatures. Each builds the canonical claims
    // map, then delegates to JwsSigner. When the configured private key is null
    // (skeleton, no keystore), JwsSigner returns a deterministic stub so the
    // project runs end-to-end without real keys. Production loads RSA keys via
    // SoftwareCredentialProvider / EmitterCredentialProvider.

    private String signSoftwareInfo(Map<String, Object> softwareInfoDetail) {
        // §4.1.6: signs over productId, productVersion, softwareValidationNumber.
        Map<String, Object> claims = new LinkedHashMap<>(softwareInfoDetail);
        return JwsSigner.sign(claims, softwareCredential.softwarePrivateKey());
    }

    private String signDocument(Invoice invoice, String documentNo) {
        // §4.1.6: signs over documentNo, taxRegistrationNumber, documentType,
        // documentDate, customerTaxID, customerCountry, companyName, documentTotals.
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("documentNo", documentNo);
        claims.put("taxRegistrationNumber", emitterCredential.nif());
        claims.put("documentType", invoice.documentType().name());
        claims.put("documentDate", invoice.issueDate().toString());
        String customerTaxId = customerTaxId(invoice);
        if (customerTaxId != null) {
            claims.put("customerTaxID", customerTaxId);
        }
        claims.put("customerCountry", customerCountry(invoice));
        claims.put("companyName", invoice.issuerName());
        claims.put("documentTotals", buildDocumentTotals(invoice));
        return JwsSigner.sign(claims, emitterCredential.emitterPrivateKey());
    }

    private String signRequest(String nif, String requestId) {
        // §4.2/§4.5/§4.7: signs over taxRegistrationNumber + requestID (or the
        // relevant request fields per service). For solicitarSerie the
        // "requestID" slot carries seriesYear/documentType instead — the adapter
        // passes whatever string is most relevant; AGT verifies against the
        // same canonical concatenation.
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("taxRegistrationNumber", nif);
        claims.put("requestID", requestId);
        return JwsSigner.sign(claims, emitterCredential.emitterPrivateKey());
    }

    /** 999999999 is only for an unidentified domestic (AO) buyer. */
    private static String customerTaxId(Invoice invoice) {
        if (invoice.recipientTaxId() != null) {
            return invoice.recipientTaxId();
        }
        return "AO".equals(customerCountry(invoice)) ? "999999999" : null;
    }

    private static String customerCountry(Invoice invoice) {
        return invoice.recipientCountry() != null ? invoice.recipientCountry() : "AO";
    }

    private void requireSeriesYear(int seriesYear) {
        LocalDate today = LocalDate.now(clock);
        int systemYear = today.getYear();
        boolean nextYearAllowed = today.getMonthValue() == 12
                && today.getDayOfMonth() > SERIES_YEAR_SYSTEM_ONLY_THROUGH_DECEMBER_DAY;
        boolean allowed = seriesYear == systemYear
                || (nextYearAllowed && seriesYear == systemYear + 1);
        if (!allowed) {
            throw new ComplianceException(
                    "E33",
                    "seriesYear " + seriesYear + " is not allowed on " + today
                            + "; system year is " + systemYear);
        }
    }

    /** Rejects a money amount that cannot be written with at most two decimal places. */
    private static String moneyAtMostTwoDecimals(BigDecimal amount, String field) {
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
        } catch (ArithmeticException ex) {
            throw new ComplianceException(
                    "TAX_SCALE",
                    field + " has more than 2 decimal places: " + amount.toPlainString());
        }
    }
}

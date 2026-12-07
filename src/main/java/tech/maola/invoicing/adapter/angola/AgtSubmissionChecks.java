package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.DocumentType;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.domain.TaxCode;
import tech.maola.invoicing.domain.TaxType;
import tech.maola.invoicing.spi.ComplianceException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Pre-flight checks for one registarFactura batch. */
final class AgtSubmissionChecks {

    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    private final EmitterCredentialProvider emitter;
    private final int maxDocuments;

    AgtSubmissionChecks(EmitterCredentialProvider emitter, int maxDocuments) {
        this.emitter = emitter;
        this.maxDocuments = maxDocuments;
    }

    void check(List<Invoice> invoices) {
        if (invoices == null || invoices.isEmpty()) {
            throw new ComplianceException("BATCH_EMPTY", "submitBatch requires at least one invoice");
        }
        if (invoices.size() > maxDocuments) {
            throw new ComplianceException(
                    "AGT_BATCH_TOO_LARGE",
                    "AGT accepts at most " + maxDocuments
                            + " invoices per registarFactura (DS.120 §4.1.6); got " + invoices.size());
        }
        for (Invoice invoice : invoices) {
            if (!emitter.nif().equals(invoice.issuerTaxId())) {
                throw new ComplianceException(
                        "ISSUER_MISMATCH",
                        "invoice issuer " + invoice.issuerTaxId()
                                + " does not match the emitter credential NIF");
            }
        }
        invoices.forEach(this::requireSupported);
        invoices.forEach(this::reconcileTotals);
    }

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
        if (invoice.lines().isEmpty()) {
            throw new ComplianceException(
                    "E26",
                    "document type " + type + " requires lines");
        }
        String status = AgtSuppliedDocument.status(invoice);
        AgtDocumentBuilder.requireDocumentStatus(status);
        if ("C".equals(status)) {
            AgtSuppliedDocument.rejected(invoice);
        }
        String customerTaxId = invoice.recipientTaxId();
        String customerCountry = AgtCustomer.country(invoice);
        if ("999999999".equals(customerTaxId) && !"AO".equals(customerCountry)) {
            throw new ComplianceException(
                    "UNSUPPORTED_DOCUMENT",
                    "customerTaxID 999999999 is only for unidentified domestic buyers");
        }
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
        if (computedNet.compareTo(invoice.netTotal()) != 0) {
            throw new ComplianceException(
                    "E23",
                    "Invoice " + invoice.id() + " netTotal does not equal the sum of line nets");
        }
        if (computedTax.compareTo(invoice.taxTotal()) != 0) {
            throw new ComplianceException(
                    "E22",
                    "Invoice " + invoice.id() + " taxTotal does not equal the sum of line taxes");
        }
        if (invoice.netTotal().add(invoice.taxTotal()).compareTo(invoice.grossTotal()) != 0) {
            throw new ComplianceException(
                    "E24",
                    "Invoice " + invoice.id() + " grossTotal does not equal netTotal + taxTotal");
        }
    }
}

package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.spi.ComplianceException;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One AGT document object, including its document number and signature. */
final class AgtDocumentBuilder {

    private final Clock clock;
    private final AgtSignatures signatures;

    AgtDocumentBuilder(Clock clock, AgtSignatures signatures) {
        this.clock = clock;
        this.signatures = signatures;
    }

    List<Map<String, Object>> documents(List<Invoice> invoices) {
        return invoices.stream().map(this::toDocument).toList();
    }

    String documentNo(Invoice invoice) {
        String supplied = AgtSuppliedDocument.number(invoice);
        if (supplied != null) {
            return supplied;
        }
        return "FT " + invoice.issueDate().getYear() + "/A/" + invoice.id().toString().substring(0, 8);
    }

    static void requireDocumentStatus(String documentStatus) {
        if (!"N".equals(documentStatus) && !"C".equals(documentStatus)) {
            throw new ComplianceException(
                    "UNSUPPORTED_DOCUMENT",
                    "document status " + documentStatus + " is not supported; only N and C are");
        }
    }

    private Map<String, Object> toDocument(Invoice invoice) {
        Map<String, Object> doc = new LinkedHashMap<>();
        String documentNo = documentNo(invoice);
        doc.put("documentNo", documentNo);
        String documentStatus = AgtSuppliedDocument.status(invoice);
        requireDocumentStatus(documentStatus);
        doc.put("documentStatus", documentStatus);
        if ("C".equals(documentStatus)) {
            doc.put("rejectedDocumentNo", AgtSuppliedDocument.rejected(invoice));
        }
        doc.put("jwsDocumentSignature", signatures.signDocument(invoice, documentNo));
        doc.put("documentDate", invoice.issueDate().toString());
        doc.put("documentType", invoice.documentType().name());
        doc.put("systemEntryDate", clock.instant().toString());
        String customerTaxId = AgtCustomer.taxId(invoice);
        if (customerTaxId != null) {
            doc.put("customerTaxID", customerTaxId);
        }
        doc.put("customerCountry", AgtCustomer.country(invoice));
        doc.put("companyName", invoice.issuerName());
        doc.put("lines", toLines(invoice));
        doc.put("documentTotals", AgtDocumentTotals.of(invoice));
        return doc;
    }

    private List<Map<String, Object>> toLines(Invoice invoice) {
        List<Map<String, Object>> lines = new ArrayList<>();
        int lineNumber = 1;
        for (Invoice.Line line : invoice.lines()) {
            lines.add(toLine(line, lineNumber));
            lineNumber++;
        }
        return lines;
    }

    private Map<String, Object> toLine(Invoice.Line l, int lineNumber) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("lineNumber", String.valueOf(lineNumber));
        line.put("productCode", AgtSuppliedDocument.orDefault(l.productCode(), "SVC"));
        line.put("productDescription", l.description());
        line.put("quantity", l.quantity().toPlainString());
        line.put("unitOfMeasure", AgtSuppliedDocument.orDefault(l.unitOfMeasure(), "UN"));
        line.put("unitPrice", l.unitPrice().toPlainString());
        line.put("unitPriceBase", l.unitPrice().toPlainString());
        line.put("creditAmount", l.lineNet().toPlainString());
        Map<String, Object> tax = new LinkedHashMap<>();
        tax.put("taxType", l.taxType().name());
        tax.put("taxCountryRegion", "AO");
        tax.put("taxCode", l.taxCode() != null ? l.taxCode().name() : "NOR");
        tax.put("taxPercentage", l.taxPercentage() != null ? l.taxPercentage().toPlainString() : "0");
        tax.put("taxContribution", AgtMoney.atMostTwoDecimals(l.lineTax(), "taxContribution"));
        if (l.exemption() != null) {
            tax.put("taxExemptionCode", l.exemption());
        }
        line.put("taxes", List.of(tax));
        line.put("settlementAmount", "0");
        return line;
    }
}

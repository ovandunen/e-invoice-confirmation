package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.DocumentIdentity;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.spi.ComplianceException;

/** Reads a caller-supplied document number, status, product code, and unit. */
final class AgtSuppliedDocument {

    private AgtSuppliedDocument() {
    }

    static String number(Invoice invoice) {
        DocumentIdentity identity = invoice.documentIdentity();
        return text(identity == null ? null : identity.documentNo());
    }

    static String status(Invoice invoice) {
        DocumentIdentity identity = invoice.documentIdentity();
        String status = text(identity == null ? null : identity.documentStatus());
        return status == null ? "N" : status;
    }

    static String rejected(Invoice invoice) {
        DocumentIdentity identity = invoice.documentIdentity();
        String rejected = text(identity == null ? null : identity.rejectedDocumentNo());
        if (rejected == null) {
            throw new ComplianceException(
                    "UNSUPPORTED_DOCUMENT",
                    "document status C requires rejectedDocumentNo");
        }
        return rejected;
    }

    static String orDefault(String value, String fallback) {
        String text = text(value);
        return text == null ? fallback : text;
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}

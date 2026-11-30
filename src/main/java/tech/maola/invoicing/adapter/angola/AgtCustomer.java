package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.Invoice;

/** Customer tax id and country as AGT expects them on a document. */
final class AgtCustomer {

    private AgtCustomer() {
    }

    /** 999999999 is only for an unidentified domestic (AO) buyer. */
    static String taxId(Invoice invoice) {
        if (invoice.recipientTaxId() != null) {
            return invoice.recipientTaxId();
        }
        return "AO".equals(country(invoice)) ? "999999999" : null;
    }

    static String country(Invoice invoice) {
        return invoice.recipientCountry() != null ? invoice.recipientCountry() : "AO";
    }
}

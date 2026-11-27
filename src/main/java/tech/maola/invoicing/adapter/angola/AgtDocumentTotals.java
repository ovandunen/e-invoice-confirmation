package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.Invoice;

import java.util.LinkedHashMap;
import java.util.Map;

/** documentTotals object shared by the payload and the document signature. */
final class AgtDocumentTotals {

    private AgtDocumentTotals() {
    }

    static Map<String, Object> of(Invoice invoice) {
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("taxPayable", AgtMoney.atMostTwoDecimals(invoice.taxTotal(), "taxPayable"));
        totals.put("netTotal", invoice.netTotal().toPlainString());
        totals.put("grossTotal", invoice.grossTotal().toPlainString());
        return totals;
    }
}

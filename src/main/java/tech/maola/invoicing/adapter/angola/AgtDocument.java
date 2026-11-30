package tech.maola.invoicing.adapter.angola;

/** Fields read from {@code consultarFactura}: document number, status, and report URL. */
public record AgtDocument(String documentNo, String documentStatus, String reportUrl) {
}

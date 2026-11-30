package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.DocumentType;

/** Series code, document type, year, authorised quantity, and the first and last document numbers. */
public record AgtSeries(
        String seriesCode,
        DocumentType documentType,
        int seriesYear,
        int authorizedQuantity,
        String firstDocumentNo,
        String lastDocumentNo) {
}

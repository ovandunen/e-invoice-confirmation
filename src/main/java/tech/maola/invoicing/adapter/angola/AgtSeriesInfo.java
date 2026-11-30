package tech.maola.invoicing.adapter.angola;

/**
 * One {@code seriesInfo} row from {@code listarSeries} (DS.120 §4.6.35).
 * {@code firstDocumentCreated} is the number of the first billing document created in the series.
 * {@code lastDocumentCreated} is the last invoice created in the series, and is absent until one exists.
 */
public record AgtSeriesInfo(
        String seriesCode,
        Integer seriesYear,
        String documentType,
        String seriesStatus,
        String firstDocumentCreated,
        String lastDocumentCreated) {
}

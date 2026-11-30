package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.DocumentType;
import tech.maola.invoicing.domain.Series;

import java.time.Clock;

/** {@code solicitarSerie}. The year window and establishment number stay in {@link AgtSeriesService}. */
final class AgtSeriesRequest {

    private final AgtSeriesService series;
    private final Clock clock;

    AgtSeriesRequest(AgtSeriesService series, Clock clock) {
        this.series = series;
        this.clock = clock;
    }

    AgtSeries request(DocumentType documentType, int seriesYear, String contingencyIndicator) {
        Series registered = series.register(
                Series.forAngolaRequest(documentType, seriesYear, contingencyIndicator, clock));
        return new AgtSeries(
                registered.code(),
                registered.documentType(),
                registered.seriesYear(),
                registered.authorizedQuantity(),
                registered.firstDocumentNo(),
                registered.lastDocumentNo());
    }
}

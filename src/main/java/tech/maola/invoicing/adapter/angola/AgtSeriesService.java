package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.domain.Series;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;

import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** solicitarSerie, including the series-year window. */
final class AgtSeriesService {

    /**
     * Through this day of December, {@code solicitarSerie} may use only the system year.
     * From the next day, the following year is allowed as well.
     * Reading of DS.120 §4.5.27 ("até 15 de Dezembro"): unverified.
     */
    static final int SERIES_YEAR_SYSTEM_ONLY_THROUGH_DECEMBER_DAY = 15;

    private final AgtClient agt;
    private final EmitterCredentialProvider emitter;
    private final Clock clock;
    private final AgtSignatures signatures;

    AgtSeriesService(AgtClient agt, EmitterCredentialProvider emitter, Clock clock, AgtSignatures signatures) {
        this.agt = agt;
        this.emitter = emitter;
        this.clock = clock;
        this.signatures = signatures;
    }

    Series register(Series series) {
        requireSeriesYear(series.seriesYear());
        Map<String, Object> request = new LinkedHashMap<>();
        AgtCall.envelope(request, emitter.nif(), clock.instant(), signatures.softwareInfo());
        request.put("jwsSignature", signatures.signRequest(emitter.nif(), ""));
        request.put("seriesYear", String.valueOf(series.seriesYear()));
        request.put("documentType", series.documentType().name());
        request.put("establishmentNumber", "1");
        request.put("seriesContingencyIndicator",
                series.contingencyIndicator() != null ? series.contingencyIndicator() : "N");

        Map<String, Object> resp;
        try {
            resp = agt.solicitarSerie(request);
        } catch (UnknownOutcomeException ex) {
            throw new UnknownOutcomeException(
                    ex.service(),
                    String.valueOf(request.get("submissionUUID")),
                    List.of(),
                    series.seriesYear(),
                    series.documentType().name());
        }
        String resultCode = String.valueOf(resp.get("resultCode"));
        if ("9".equals(resultCode)) {
            throw new ComplianceException(
                    "CANCELLED",
                    "AGT resultCode 9: processing cancelled");
        }
        if ("7".equals(resultCode) || "8".equals(resultCode)) {
            throw new ComplianceException(
                    "AGT_SERIES_NOT_FINAL",
                    "AGT series request is not final (resultCode " + resultCode + ")");
        }
        if (!"0".equals(resultCode)) {
            throw new ComplianceException(
                    "AGT_SERIES_REJECTED",
                    "AGT rejected series request with resultCode " + resultCode + ": " + AgtCall.errorList(resp));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> seriesResult = (Map<String, Object>) resp.get("seriesFEResult");
        return new Series(
                String.valueOf(seriesResult.get("seriesCode")),
                series.documentType(),
                series.seriesYear(),
                series.validFrom(),
                null,
                Integer.parseInt(String.valueOf(seriesResult.get("authorizedQuantity"))),
                String.valueOf(seriesResult.get("firstDocumentNo")),
                String.valueOf(seriesResult.get("lastDocumentNo")),
                series.contingencyIndicator()
        );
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
}

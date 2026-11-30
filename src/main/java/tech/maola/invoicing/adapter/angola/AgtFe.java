package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.domain.DocumentType;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.spi.AgtRetryableException;
import tech.maola.invoicing.spi.ComplianceException;

import java.util.List;

/**
 * One taxpayer's AGT calls, each step separate.
 *
 * <p>{@link AgtRetryableException} is a subclass of {@link ComplianceException}.
 * Catch the subclass first when a {@code ComplianceException} should mean a known rejection.
 */
public interface AgtFe {

    void validate(List<Invoice> invoices);

    SignedBatch sign(List<Invoice> invoices);

    String send(SignedBatch batch);

    AgtPoll poll(String requestId);

    AgtSeries requestSeries(DocumentType documentType, int seriesYear, String contingencyIndicator);

    /**
     * {@code listarSeries}. Signed with {@code signRequest} and an empty request id, as
     * {@code solicitarSerie} is signed today. DS.120 §4.6 says the signature fields are
     * {@code taxRegistrationNumber} and {@code requestID}, and this request has no
     * {@code requestID}. Unverified.
     */
    List<AgtSeriesInfo> listSeries();

    AgtDocument consult(String documentNo);
}

package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.domain.DocumentType;
import tech.maola.invoicing.domain.Invoice;

import java.time.Clock;
import java.util.List;

/** {@link AgtFe} for one taxpayer. The fields are final and are not mutated after construction. */
public final class AgtFeClient implements AgtFe {

    private final AgtSubmissionChecks checks;
    private final AgtRegistarService registar;
    private final AgtClient agt;
    private final AgtStatePoll polls;
    private final AgtSeriesRequest series;
    private final AgtSeriesList listedSeries;
    private final AgtConsult documents;

    public AgtFeClient(AgtClient agt, SoftwareCredentialProvider software,
                       EmitterCredentialProvider emitter, Clock clock, int maxDocuments) {
        if (maxDocuments < 1) {
            throw new IllegalArgumentException("max documents per registarFactura must be at least 1");
        }
        AgtSignatures signatures = new AgtSignatures(software, emitter);
        this.checks = new AgtSubmissionChecks(emitter, maxDocuments);
        this.registar = new AgtRegistarService(
                agt, emitter, clock, checks, signatures, new AgtDocumentBuilder(clock, signatures));
        this.agt = agt;
        this.polls = new AgtStatePoll(agt, emitter, clock, signatures);
        this.series = new AgtSeriesRequest(new AgtSeriesService(agt, emitter, clock, signatures), clock);
        this.listedSeries = new AgtSeriesList(agt, emitter, clock, signatures);
        this.documents = new AgtConsult(agt, emitter, clock, signatures);
    }

    @Override
    public void validate(List<Invoice> invoices) {
        checks.check(invoices);
    }

    @Override
    public SignedBatch sign(List<Invoice> invoices) {
        return SignedBatch.signed(registar.built(invoices));
    }

    @Override
    public String send(SignedBatch batch) {
        return AgtBatchSend.requestId(agt, batch);
    }

    @Override
    public AgtPoll poll(String requestId) {
        return polls.poll(requestId);
    }

    @Override
    public AgtSeries requestSeries(DocumentType documentType, int seriesYear, String contingencyIndicator) {
        return series.request(documentType, seriesYear, contingencyIndicator);
    }

    @Override
    public List<AgtSeriesInfo> listSeries() {
        return listedSeries.list();
    }

    @Override
    public AgtDocument consult(String documentNo) {
        return documents.consult(documentNo);
    }
}

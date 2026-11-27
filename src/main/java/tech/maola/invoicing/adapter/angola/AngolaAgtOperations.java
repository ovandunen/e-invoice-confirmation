package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.domain.CountryCode;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.domain.Series;
import tech.maola.invoicing.domain.SubmissionResult;
import tech.maola.invoicing.spi.InvoiceComplianceAdapter;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * The six country operations, wired to the AGT collaborators.
 * Constructors stay on {@link AngolaComplianceAdapter} so existing callers keep working.
 */
class AngolaAgtOperations implements InvoiceComplianceAdapter {

    private final AgtRegistarService registar;
    private final AgtSeriesService seriesService;
    private final AgtStatusService statusService;

    AngolaAgtOperations(AgtClient agt, SoftwareCredentialProvider softwareCredential,
                        EmitterCredentialProvider emitterCredential, Clock clock, int maxDocumentsPerSubmission) {
        if (maxDocumentsPerSubmission < 1) {
            throw new IllegalArgumentException("max documents per registarFactura must be at least 1");
        }
        AgtSignatures signatures = new AgtSignatures(softwareCredential, emitterCredential);
        AgtDocumentBuilder documents = new AgtDocumentBuilder(clock, signatures);
        this.registar = new AgtRegistarService(
                agt, emitterCredential, clock,
                new AgtSubmissionChecks(emitterCredential, maxDocumentsPerSubmission),
                signatures, documents);
        this.seriesService = new AgtSeriesService(agt, emitterCredential, clock, signatures);
        this.statusService = new AgtStatusService(agt, emitterCredential, clock, signatures);
    }

    @Override
    public CountryCode country() {
        return CountryCode.AO;
    }

    @Override
    public SubmissionResult submit(Invoice invoice) {
        return submitBatch(List.of(invoice)).get(0);
    }

    @Override
    public List<SubmissionResult> submitBatch(List<Invoice> invoices) {
        return registar.submit(invoices);
    }

    @Override
    public Series registerSeries(Series series) {
        return seriesService.register(series);
    }

    @Override
    public SubmissionResult queryStatus(String authorityReference) {
        return statusService.query(authorityReference);
    }

    @Override
    public Optional<String> fetchQrCode(String authorityReference) {
        return statusService.fetchQr(authorityReference);
    }
}

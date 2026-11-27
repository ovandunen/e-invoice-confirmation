package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.client.AgtClient;
import tech.maola.invoicing.domain.CountryCode;
import tech.maola.invoicing.spi.CountryQualifier;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Clock;

/**
 * Adapts the AGT e-invoice REST API (DS.120 v1.1) to the country-agnostic
 * {@link tech.maola.invoicing.spi.InvoiceComplianceAdapter} interface.
 *
 * <p>This is the <b>Adapter</b>; the Adaptee is {@link AgtClient}; the Target is
 * {@link tech.maola.invoicing.spi.InvoiceComplianceAdapter}. The request building,
 * checks, series registration, and status mapping live in package collaborators.
 * Behaviour of the three constructors and the six interface methods is unchanged.</p>
 *
 * <h2>What this adapter absorbs (per the real DS.120 spec)</h2>
 * <ul>
 *   <li><b>Synchronous-receipt + deferred-validation model.</b>
 *       {@code registarFactura} is synchronous (§4.1.2) and returns a
 *       {@code requestID} immediately. The actual invoice validation happens
 *       later — the caller polls {@code obterEstado} and maps
 *       {@code resultCode} (0/1/2/7/8/9) to ACCEPTED/PENDING/REJECTED/CANCELLED.
 *       {@code submit} therefore returns PENDING with the requestID;
 *       {@code queryStatus} calls {@code obterEstado}.</li>
 *
 *   <li><b>Two JWS RS256 signatures on every registarFactura.</b>
 *       <ul>
 *         <li>{@code jwsSoftwareSignature} — over {@code softwareInfo}, signed
 *             with the software producer's private key
 *             ({@link SoftwareCredentialProvider}).</li>
 *         <li>{@code jwsDocumentSignature} — over the document fields
 *             (documentNo, taxRegistrationNumber, documentType, documentDate,
 *             customerTaxID, customerCountry, companyName, documentTotals),
 *             signed with the emitter's private key
 *             ({@link EmitterCredentialProvider}).</li>
 *       </ul>
 *       Subsequent calls ({@code obterEstado}, {@code solicitarSerie},
 *       {@code validarDocumento}) carry a third signature,
 *       {@code jwsSignature}, over {@code taxRegistrationNumber + requestID}
 *       (or relevant fields), also with the emitter's key.</li>
 *
 *   <li><b>Batch submission.</b> AGT accepts up to 30 invoices per
 *       {@code registarFactura} call (§4.1.6). The per-invoice
 *       {@code submit} is a batch-of-one.</li>
 *
 *   <li><b>HTTP Basic Auth</b> with per-emitter Username/Password (§4.1.5),
 *       enforced by OWSM. The adapter resolves credentials per-tenant via
 *       {@link EmitterCredentialProvider}.</li>
 *
 *   <li><b>No base64 QR PNG — the artefact is a reportUrl.</b>
 *       {@code consultarFactura} returns a {@code reportUrl} inside the
 *       document object (§4.4); there is no base64 QR in the AGT spec. The
 *       printed QR is generated client-side by the emitter software from the
 *       validated document data. The adapter exposes the reportUrl via the
 *       {@link tech.maola.invoicing.domain.SubmissionResult#artefacts()} map under key {@code "reportUrl"}.</li>
 *
 *   <li><b>Mandatory softwareInfo on every request.</b> Every call carries
 *       the TMS vendor's identity (productId, productVersion,
 *       softwareValidationNumber) plus its JWS signature. Without
 *       softwareValidationNumber, every call fails with error E07.</li>
 *
 *   <li><b>Rich status mapping.</b> {@code obterEstado} resultCode:
 *       0→ACCEPTED, 1→partial (some valid, some invalid), 2→REJECTED (all
 *       invalid), 7→PENDING (premature, retry), 8→PENDING (still processing),
 *       9→CANCELLED.</li>
 * </ul>
 */
@ApplicationScoped
@CountryQualifier(CountryCode.AO)
public class AngolaComplianceAdapter extends AngolaAgtOperations {

    public AngolaComplianceAdapter(AgtClient agt,
                                   SoftwareCredentialProvider softwareCredential,
                                   EmitterCredentialProvider emitterCredential) {
        this(agt, softwareCredential, emitterCredential, Clock.systemUTC(), 30);
    }

    @Inject
    public AngolaComplianceAdapter(AgtClient agt,
                                   SoftwareCredentialProvider softwareCredential,
                                   EmitterCredentialProvider emitterCredential,
                                   @ConfigProperty(name = "tms.compliance.ao.agt.max-documents", defaultValue = "30")
                                   int maxDocumentsPerSubmission) {
        this(agt, softwareCredential, emitterCredential, Clock.systemUTC(), maxDocumentsPerSubmission);
    }

    public AngolaComplianceAdapter(AgtClient agt,
                                   SoftwareCredentialProvider softwareCredential,
                                   EmitterCredentialProvider emitterCredential,
                                   Clock clock,
                                   int maxDocumentsPerSubmission) {
        super(agt, softwareCredential, emitterCredential, clock, maxDocumentsPerSubmission);
    }

    static void requireDocumentStatus(String documentStatus) {
        AgtDocumentBuilder.requireDocumentStatus(documentStatus);
    }
}

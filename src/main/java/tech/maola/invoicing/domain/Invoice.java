package tech.maola.invoicing.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Country-agnostic invoice as the TMS Core knows it.
 *
 * <p>This is the <b>Target</b> data shape that the TMS Core produces and consumes.
 * It contains NO Portuguese-specific fields (no ATCUD, no hash chain) and NO
 * Angola-specific fields (no JWS, no AGT reference). Those are concerns of the
 * Adapters, not of the Core. The whole point of the adapter pattern is that the
 * Core never has to know which country it is invoicing.</p>
 *
 * <p>An optional {@link DocumentIdentity} carries a caller-supplied AGT document
 * number and status. When it is absent, the Angola adapter keeps its previous
 * defaults: a generated number and status {@code N}.</p>
 */
public class Invoice extends Domain{


    /** Issuer's tax id in the issuing country (NIF in PT/AO — same shape, different registry). */
    private final String issuerTaxId;

    /** Recipient's tax id. May be null for B2C retail; "999999999" sentinel for unidentified AO buyers. */
    private final String recipientTaxId;

    /** ISO 3166-1 alpha-2 country of the recipient ("AO" / "PT"). Used by AGT's {@code customerCountry}. */
    private final String recipientCountry;

    /** Issuer's company name (AGT {@code companyName} is mandatory on every document). */
    private final String issuerName;

    /** Document type (FT, FR, NC, ND, ...). See {@link DocumentType}. */
    private final DocumentType documentType;

    /** ISO 4217 currency. EUR for PT, AOA for AO. */
    private final String currency;

    /** Document date (issue date), format YYYY-MM-DD. */
    private final LocalDate issueDate;

    /** Free-form business line items. Tax treatment is resolved by the adapter. */
    private final List<Line> lines;

    /** Pre-tax total, computed by the Core. Adapters MUST re-check and reject on mismatch (AGT E23). */
    private final BigDecimal netTotal;

    /** Tax total. Adapters re-check (AGT E22). */
    private final BigDecimal taxTotal;

    /** Gross total. netTotal + taxTotal must equal this exactly (AGT E24). */
    private final BigDecimal grossTotal;

    /** Caller-supplied AGT number and status. Null keeps the adapter defaults. */
    private final DocumentIdentity documentIdentity;

    public Invoice(UUID id, String issuerTaxId, String issuerName,
                   String recipientTaxId, String recipientCountry,
                   DocumentType documentType, String currency,
                   LocalDate issueDate, List<Line> lines,
                   BigDecimal netTotal, BigDecimal taxTotal, BigDecimal grossTotal) {
        this(id, issuerTaxId, issuerName, recipientTaxId, recipientCountry,
                documentType, currency, issueDate, lines, netTotal, taxTotal, grossTotal, null);
    }

    public Invoice(UUID id, String issuerTaxId, String issuerName,
                   String recipientTaxId, String recipientCountry,
                   DocumentType documentType, String currency,
                   LocalDate issueDate, List<Line> lines,
                   BigDecimal netTotal, BigDecimal taxTotal, BigDecimal grossTotal,
                   DocumentIdentity documentIdentity) {
        super(id);
        this.issuerTaxId = issuerTaxId;
        this.issuerName = issuerName;
        this.recipientTaxId = recipientTaxId;
        this.recipientCountry = recipientCountry;
        this.documentType = documentType;
        this.currency = currency;
        this.issueDate = issueDate;
        this.lines = List.copyOf(lines); // defensive copy; immutability is sacred here
        this.netTotal = netTotal;
        this.taxTotal = taxTotal;
        this.grossTotal = grossTotal;
        this.documentIdentity = documentIdentity;
    }

    public String issuerTaxId()               { return issuerTaxId; }
    public String issuerName()                { return issuerName; }
    public String recipientTaxId()            { return recipientTaxId; }
    public String recipientCountry()          { return recipientCountry; }
    public DocumentType documentType()        { return documentType; }
    public String currency()                  { return currency; }
    public LocalDate issueDate()              { return issueDate; }
    public List<Line> lines()                 { return lines; }
    public BigDecimal netTotal()              { return netTotal; }
    public BigDecimal taxTotal()              { return taxTotal; }
    public BigDecimal grossTotal()            { return grossTotal; }
    public DocumentIdentity documentIdentity() { return documentIdentity; }

    /**
     * A single invoice line. Kept minimal — adapters map it to whatever the backend needs.
     *
     * @param taxType    IVA / IS / IEC / NS (see {@link TaxType})
     * @param taxCode    NOR / INT / RED / ISE / OUT (see {@link TaxCode}); null for NS
     * @param exemption  exemption code (M10..M99) when taxCode = ISE; null otherwise
     */
    public record Line(String description, BigDecimal quantity, BigDecimal unitPrice,
                       TaxType taxType, TaxCode taxCode, String exemption,
                       BigDecimal taxPercentage,
                       BigDecimal lineNet, BigDecimal lineTax,
                       String productCode, String unitOfMeasure) {

        /** Line without a product code or unit. The Angola adapter then sends SVC and UN. */
        public Line(String description, BigDecimal quantity, BigDecimal unitPrice,
                    TaxType taxType, TaxCode taxCode, String exemption,
                    BigDecimal taxPercentage,
                    BigDecimal lineNet, BigDecimal lineTax) {
            this(description, quantity, unitPrice, taxType, taxCode, exemption,
                    taxPercentage, lineNet, lineTax, null, null);
        }
    }
}

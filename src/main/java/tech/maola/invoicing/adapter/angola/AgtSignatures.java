package tech.maola.invoicing.adapter.angola;

import tech.maola.invoicing.adapter.angola.crypto.JwsSigner;
import tech.maola.invoicing.domain.Invoice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds the three AGT JWS claim maps and signs them.
 * The signer and its encoding are unchanged.
 */
final class AgtSignatures {

    private final SoftwareCredentialProvider softwareCredential;
    private final EmitterCredentialProvider emitterCredential;

    AgtSignatures(SoftwareCredentialProvider softwareCredential, EmitterCredentialProvider emitterCredential) {
        this.softwareCredential = softwareCredential;
        this.emitterCredential = emitterCredential;
    }

    Map<String, Object> softwareInfo() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("productId", softwareCredential.productId());
        detail.put("productVersion", softwareCredential.productVersion());
        detail.put("softwareValidationNumber", softwareCredential.softwareValidationNumber());

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("softwareInfoDetail", detail);
        info.put("jwsSoftwareSignature", signSoftwareInfo(detail));
        return info;
    }

    String signDocument(Invoice invoice, String documentNo) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("documentNo", documentNo);
        claims.put("taxRegistrationNumber", emitterCredential.nif());
        claims.put("documentType", invoice.documentType().name());
        claims.put("documentDate", invoice.issueDate().toString());
        String customerTaxId = AgtCustomer.taxId(invoice);
        if (customerTaxId != null) {
            claims.put("customerTaxID", customerTaxId);
        }
        claims.put("customerCountry", AgtCustomer.country(invoice));
        claims.put("companyName", invoice.issuerName());
        claims.put("documentTotals", AgtDocumentTotals.of(invoice));
        return JwsSigner.sign(claims, emitterCredential.emitterPrivateKey());
    }

    String signRequest(String nif, String requestId) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("taxRegistrationNumber", nif);
        claims.put("requestID", requestId);
        return JwsSigner.sign(claims, emitterCredential.emitterPrivateKey());
    }

    private String signSoftwareInfo(Map<String, Object> softwareInfoDetail) {
        Map<String, Object> claims = new LinkedHashMap<>(softwareInfoDetail);
        return JwsSigner.sign(claims, softwareCredential.softwarePrivateKey());
    }
}

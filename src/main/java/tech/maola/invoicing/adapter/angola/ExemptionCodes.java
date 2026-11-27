package tech.maola.invoicing.adapter.angola;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tech.maola.invoicing.domain.TaxType;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;

/**
 * Annexes 9.1, 9.2 and 9.3 of DS.120 v1.1. Loaded once.
 * IVA uses 9.1, IS uses 9.2, IEC uses 9.3.
 * NS may use a code from any of those three annexes (DS.120 §4.1.6).
 */
public final class ExemptionCodes {

    private static final ExemptionCodes LOADED = new ExemptionCodes();

    private final Set<String> iva;
    private final Set<String> stamp;
    private final Set<String> excise;

    private ExemptionCodes() {
        this.iva = codes("/agt/exemption-iva.json");
        this.stamp = codes("/agt/exemption-is.json");
        this.excise = codes("/agt/exemption-iec.json");
    }

    public static ExemptionCodes loaded() {
        return LOADED;
    }

    /** True when {@code code} is listed for {@code taxType}. Blank and unknown codes are false. */
    public boolean validFor(TaxType taxType, String code) {
        if (taxType == null || code == null || code.isBlank()) {
            return false;
        }
        if (taxType == TaxType.NS) {
            return iva.contains(code) || stamp.contains(code) || excise.contains(code);
        }
        Set<String> table = switch (taxType) {
            case IVA -> iva;
            case IS -> stamp;
            case IEC -> excise;
            case NS -> Set.of();
        };
        return table.contains(code);
    }

    private static Set<String> codes(String resource) {
        try (InputStream in = ExemptionCodes.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing exemption table " + resource);
            }
            JsonNode rows = new ObjectMapper().readTree(in).path("rows");
            Set<String> codes = new HashSet<>();
            for (JsonNode row : rows) {
                codes.add(row.path("code").asText());
            }
            return Set.copyOf(codes);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not read exemption table " + resource);
        }
    }
}

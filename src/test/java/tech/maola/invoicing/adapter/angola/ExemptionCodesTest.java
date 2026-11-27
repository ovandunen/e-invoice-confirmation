package tech.maola.invoicing.adapter.angola;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tech.maola.invoicing.domain.TaxType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ExemptionCodesTest {

    @Test
    void acceptsOneCodeFromEachTable() {
        ExemptionCodes codes = ExemptionCodes.loaded();
        assertThat(codes.validFor(TaxType.IVA, "M10")).isTrue();
        assertThat(codes.validFor(TaxType.IS, "S01")).isTrue();
        assertThat(codes.validFor(TaxType.IEC, "I01")).isTrue();
    }

    @Test
    void rejectsUnknownWrongTableAndEmpty() {
        ExemptionCodes codes = ExemptionCodes.loaded();
        assertThat(codes.validFor(TaxType.IVA, "M99")).isFalse();
        assertThat(codes.validFor(TaxType.IVA, "S01")).isFalse();
        assertThat(codes.validFor(TaxType.IS, "I01")).isFalse();
        assertThat(codes.validFor(TaxType.IEC, "M10")).isFalse();
        assertThat(codes.validFor(TaxType.IVA, "")).isFalse();
        assertThat(codes.validFor(TaxType.NS, " ")).isFalse();
        assertThat(codes.validFor(TaxType.IVA, null)).isFalse();
    }

    @Test
    void notSubjectAcceptsACodeFromAnyAnnex() {
        ExemptionCodes codes = ExemptionCodes.loaded();
        assertThat(codes.validFor(TaxType.NS, "M10")).isTrue();
        assertThat(codes.validFor(TaxType.NS, "S01")).isTrue();
        assertThat(codes.validFor(TaxType.NS, "I01")).isTrue();
        assertThat(codes.validFor(TaxType.NS, "NOPE")).isFalse();
    }

    @Test
    void annexSizesMatchDs120() throws IOException {
        // Counts match DS.120 v1.1: 38 IVA (9.1), 3 IS (9.2), 16 IEC (9.3).
        assertThat(rowCount("/agt/exemption-iva.json")).isEqualTo(38);
        assertThat(rowCount("/agt/exemption-is.json")).isEqualTo(3);
        assertThat(rowCount("/agt/exemption-iec.json")).isEqualTo(16);
    }

    @Test
    void everyRowHasCodeAndWordingAndNoDuplicates() throws IOException {
        assertTable("/agt/exemption-iva.json", "9.1", TaxType.IVA);
        assertTable("/agt/exemption-is.json", "9.2", TaxType.IS);
        assertTable("/agt/exemption-iec.json", "9.3", TaxType.IEC);
    }

    private static int rowCount(String resource) throws IOException {
        try (InputStream in = ExemptionCodes.class.getResourceAsStream(resource)) {
            return new ObjectMapper().readTree(in).path("rows").size();
        }
    }

    private static void assertTable(String resource, String section, TaxType taxType) throws IOException {
        try (InputStream in = ExemptionCodes.class.getResourceAsStream(resource)) {
            JsonNode root = new ObjectMapper().readTree(in);
            assertThat(root.path("source").asText())
                    .isEqualTo("DS.120 v1.1, 6 November 2025, section " + section);
            Set<String> seen = new HashSet<>();
            assertThat(root.path("rows").isEmpty()).isFalse();
            for (JsonNode row : root.path("rows")) {
                String code = row.path("code").asText();
                String wording = row.path("wording").asText();
                assertThat(code).isNotBlank();
                assertThat(wording).isNotBlank();
                assertThat(row.has("description")).isTrue();
                assertThat(seen.add(code)).isTrue();
                assertThat(ExemptionCodes.loaded().validFor(taxType, code)).isTrue();
            }
        }
    }
}

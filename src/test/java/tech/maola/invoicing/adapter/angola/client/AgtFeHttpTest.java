package tech.maola.invoicing.adapter.angola.client;

import tech.maola.invoicing.adapter.angola.AgtFe;
import tech.maola.invoicing.adapter.angola.AgtFeClient;
import tech.maola.invoicing.adapter.angola.EmitterCredentialProvider;
import tech.maola.invoicing.adapter.angola.SignedBatch;
import tech.maola.invoicing.adapter.angola.SoftwareCredentialProvider;
import tech.maola.invoicing.domain.DocumentIdentity;
import tech.maola.invoicing.domain.DocumentType;
import tech.maola.invoicing.domain.Invoice;
import tech.maola.invoicing.domain.TaxCode;
import tech.maola.invoicing.domain.TaxType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AgtFeHttpTest {

    @Test
    void restoredBatchIsPostedUnchangedAndFloatsStayBigDecimal() {
        Capture capture = new Capture();
        AgtFe fe = new AgtFeClient(
                new HttpAgtClient(
                        "https://agt.example.test/sigt/fe/v1/",
                        "Username", "Password",
                        Duration.ofSeconds(5), Duration.ofSeconds(20),
                        new EmitterCredentialProvider("AO541700100", "emitter-user-9", "super-secret-value", null),
                        capture),
                new SoftwareCredentialProvider("TMS-Compliance", "0.1.0", "AGT-VALID-TEST"),
                new EmitterCredentialProvider("AO541700100", "emitter-user-9", "super-secret-value", null),
                Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC),
                30);
        SignedBatch signed = fe.sign(List.of(invoice()));
        SignedBatch restored = SignedBatch.restore(signed.requestJson());
        assertThat(restored.requestJson()).isEqualTo(signed.requestJson());
        assertThat(SignedBatch.restore(restored.requestJson()).requestJson()).isEqualTo(signed.requestJson());
        fe.send(restored);
        fe.send(restored);
        assertThat(capture.bodies).containsExactly(signed.requestJson(), signed.requestJson());
        fe.poll("req-9");
        assertThat(capture.urls.get(2)).endsWith("/obterEstado");
        assertThat(capture.bodies.get(2)).isNotEqualTo(signed.requestJson());
        assertThat(capture.bodies.get(2)).doesNotContain("FT 2026/A/1");
        SignedBatch decimal = SignedBatch.restore("{\"b\":true,\"n\":1.50,\"s\":\"x\"}");
        assertThat(decimal.request().keySet()).containsExactly("b", "n", "s");
        assertThat(decimal.request().get("n")).isInstanceOf(BigDecimal.class);
        assertThat(decimal.requestJson()).isEqualTo(AgtJson.write(decimal.request()));
    }

    private static Invoice invoice() {
        Invoice.Line line = new Invoice.Line(
                "service", BigDecimal.ONE, new BigDecimal("10.00"),
                TaxType.IVA, TaxCode.NOR, null, new BigDecimal("14"),
                new BigDecimal("10.00"), new BigDecimal("1.40"));
        return new Invoice(UUID.randomUUID(), "AO541700100", "Demo Courier Angola Lda.",
                null, "AO", DocumentType.FT, "AOA", LocalDate.of(2026, 11, 27),
                List.of(line), new BigDecimal("10.00"), new BigDecimal("1.40"), new BigDecimal("11.40"),
                DocumentIdentity.number("FT 2026/A/1"));
    }

    private static final class Capture implements AgtHttpSender {
        private final java.util.List<String> urls = new java.util.ArrayList<>();
        private final java.util.List<String> bodies = new java.util.ArrayList<>();

        @Override
        public AgtHttpResponse send(String url, java.util.Map<String, String> headers, String jsonBody,
                                    Duration connectTimeout, Duration readTimeout) {
            urls.add(url);
            bodies.add(jsonBody);
            if (url.endsWith("/obterEstado")) {
                return new AgtHttpResponse(200, "{\"resultCode\":\"0\"}");
            }
            return new AgtHttpResponse(200, "{\"requestID\":\"req-9\"}");
        }
    }
}

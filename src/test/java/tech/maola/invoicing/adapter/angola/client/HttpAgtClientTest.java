package tech.maola.invoicing.adapter.angola.client;

import tech.maola.invoicing.adapter.angola.EmitterCredentialProvider;
import tech.maola.invoicing.spi.AgtRetryableException;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The HTTP client is exercised through a fake sender. No socket is opened.
 */
class HttpAgtClientTest {

    private static final String USERNAME = "emitter-user-9";
    private static final String PASSWORD = "super-secret-value";
    private static final Duration CONNECT = Duration.ofSeconds(5);
    private static final Duration READ = Duration.ofSeconds(20);

    @Test
    void postsJsonToEachServiceWithCredentials() throws Exception {
        Script script = new Script();
        HttpAgtClient client = script.client("Username", "Password");
        Map<String, Object> body = Map.of("schemaVersion", "1.0");

        client.registarFactura(body);
        client.obterEstado(body);
        client.consultarFactura(body);
        client.solicitarSerie(body);
        client.listarSeries(body);
        client.listarFacturas(body);
        client.validarDocumento(body);

        assertThat(script.urls).containsExactly(
                "https://agt.example.test/sigt/fe/v1/registarFactura",
                "https://agt.example.test/sigt/fe/v1/obterEstado",
                "https://agt.example.test/sigt/fe/v1/consultarFactura",
                "https://agt.example.test/sigt/fe/v1/solicitarSerie",
                "https://agt.example.test/sigt/fe/v1/listarSeries",
                "https://agt.example.test/sigt/fe/v1/listarFacturas",
                "https://agt.example.test/sigt/fe/v1/validarDocumento");
        assertThat(script.headers).containsEntry("Accept", "application/json")
                .containsEntry("Content-Type", "application/json")
                .containsEntry("Username", USERNAME)
                .containsEntry("Password", PASSWORD);
        assertThat(script.body).contains("\"schemaVersion\":\"1.0\"").doesNotContain(PASSWORD).doesNotContain(USERNAME);
        assertThat(script.connectTimeout).isEqualTo(CONNECT);
        assertThat(script.readTimeout).isEqualTo(READ);
        assertThat(script.credentials.toString()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
    }

    @Test
    void headerNamesAreConfigurableAndDefaultWhenBlank() throws Exception {
        Script script = new Script();
        script.client("X-Agt-User", "X-Agt-Pass").registarFactura(Map.of("schemaVersion", "1.0"));
        assertThat(script.headers).containsEntry("X-Agt-User", USERNAME).containsEntry("X-Agt-Pass", PASSWORD);
        assertThat(script.headers).doesNotContainKey("Username").doesNotContainKey("Password");

        script.client("  ", null).obterEstado(Map.of("schemaVersion", "1.0"));
        assertThat(script.headers).containsEntry("Username", USERNAME).containsEntry("Password", PASSWORD);
    }

    @Test
    void successAndErrorListAreReturnedToTheCaller() {
        Script script = new Script();
        HttpAgtClient client = script.client("Username", "Password");

        script.responseBody = "{\"requestID\":\"req-1\",\"resultCode\":\"0\"}";
        assertThat(client.registarFactura(Map.of("schemaVersion", "1.0")))
                .containsEntry("requestID", "req-1")
                .containsEntry("resultCode", "0");

        script.status = 400;
        script.responseBody = "{\"requestID\":\"req-2\",\"errorList\":[{\"idError\":\"E16\",\"descriptionError\":\"bad line\"}],"
                + "\"idError\":\"E93\",\"descriptionError\":\"documento desconhecido\"}";
        Map<String, Object> rejected = client.registarFactura(Map.of("schemaVersion", "1.0"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> errors = (List<Map<String, Object>>) rejected.get("errorList");
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0)).containsEntry("idError", "E16").containsEntry("descriptionError", "bad line");
    }

    @Test
    void httpErrorsUseIdAndDescriptionWhenBothArePresent() {
        Script script = new Script();
        HttpAgtClient client = script.client("Username", "Password");

        script.status = 400;
        script.responseBody = "{\"idError\":\"E93\",\"descriptionError\":\"documento desconhecido\"}";
        script.assertError(client, "E93", "documento desconhecido");

        script.status = 422;
        script.responseBody = "{\"idError\":\"E94\",\"descriptionError\":\"nif diferente for " + PASSWORD + "\"}";
        script.assertError(client, "E94", "nif diferente for [redacted]");

        script.status = 429;
        script.responseBody = "{\"idError\":\"E98\",\"descriptionError\":\"demasiadas solicitações repetidas\"}";
        script.assertError(client, "E98", "demasiadas solicitações repetidas");
    }

    @Test
    void missingErrorShapeKeepsTheStatusAndARedactedBody() {
        Script script = new Script();
        HttpAgtClient client = script.client("Username", "Password");

        script.status = 422;
        script.responseBody = "{\"idError\":\"E94\"}";
        script.assertError(client, "422", "{\"idError\":\"E94\"}");

        script.status = 429;
        script.responseBody = "<html>" + USERNAME + " " + PASSWORD + "</html>";
        script.assertError(client, "429", "<html>[redacted] [redacted]</html>");

        script.status = 401;
        script.responseBody = "Unauthorized";
        script.assertError(client, "401", "Unauthorized");

        script.status = 404;
        script.responseBody = "<html>not found</html>";
        script.assertError(client, "404", "<html>not found</html>");

        script.status = 400;
        script.responseBody = "not-json " + PASSWORD;
        script.assertError(client, "400", "not-json [redacted]");

        script.status = 422;
        script.responseBody = "{\"note\":\"" + PASSWORD + "\",\"jwsSignature\":\"eyJhbGciOiJub25lIn0\"}";
        ComplianceException error = script.assertError(client, "422", null);
        assertThat(error.getMessage()).doesNotContain(PASSWORD).doesNotContain("eyJhbGciOiJub25lIn0");
        assertThat(error.getMessage()).contains("[redacted]");

        script.status = 422;
        script.responseBody = PASSWORD + "x".repeat(AgtHttpTransport.BODY_LIMIT + 40);
        ComplianceException truncated = script.assertError(client, "422", null);
        assertThat(truncated.getMessage()).hasSize(AgtHttpTransport.BODY_LIMIT)
                .startsWith("[redacted]")
                .doesNotContain(PASSWORD);
    }

    @Test
    void noResponseIsAnUnknownOutcomeAndCarriesNoSecret() {
        Script script = new Script();
        HttpAgtClient client = script.client("Username", "Password");

        script.failure = new HttpTimeoutException("read timed out " + PASSWORD);
        script.assertUnknown(client);
        script.failure = new HttpConnectTimeoutException("connect timed out " + PASSWORD);
        script.assertRetryable(client, "AGT_RETRYABLE");
        script.failure = new IOException("reset " + PASSWORD);
        script.assertUnknown(client);

        script.failure = new InterruptedException("interrupted " + PASSWORD);
        try {
            script.assertUnknown(client);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void baseUrlMustBeHttpsAndMustNotCarryCredentials() {
        Script script = new Script();
        assertThatThrownBy(() -> script.clientAt("http://agt.example.test/v1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("AGT base URL must be https and must not contain credentials");
        assertThatThrownBy(() -> script.clientAt("https://user:" + PASSWORD + "@agt.example.test/v1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(PASSWORD)
                .hasMessageNotContaining(USERNAME);
        assertThatThrownBy(() -> script.clientAt("  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("AGT base URL is required");
        assertThatThrownBy(() -> script.clientAt(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("AGT base URL is required");
        assertThatThrownBy(() -> new HttpAgtClient(
                "https://agt.example.test/v1", "Username", "Password",
                Duration.ZERO, READ, script.credentials, script))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(PASSWORD);
        assertThat(script.calls).isZero();
    }

    @Test
    void jdkClientPostsWithPlatformTlsAndTheConfiguredTimeouts() throws Exception {
        HttpClient http = JdkAgtHttpSender.openClient(CONNECT);
        assertThat(http.connectTimeout()).contains(CONNECT);
        assertThat(http.followRedirects()).isEqualTo(HttpClient.Redirect.NEVER);
        assertThat(http.sslContext()).isSameAs(SSLContext.getDefault());
        assertThat(System.getProperty("jdk.internal.httpclient.disableHostnameVerification"))
                .isNull();

        HttpRequest request = JdkAgtHttpSender.request(
                "https://agt.example.test/sigt/fe/v1/obterEstado",
                Map.of("Accept", "application/json", "Content-Type", "application/json",
                        "Username", USERNAME, "Password", PASSWORD),
                "{}",
                READ);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.timeout()).contains(READ);
        assertThat(request.headers().firstValue("Password")).contains(PASSWORD);
        assertThat(request.headers().firstValue("Content-Type")).contains("application/json");
        assertThatThrownBy(() -> new JdkAgtHttpSender(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static final class Script implements AgtHttpSender {
        private final EmitterCredentialProvider credentials =
                new EmitterCredentialProvider("AO541700100", USERNAME, PASSWORD, null);
        private final java.util.List<String> urls = new java.util.ArrayList<>();
        private Map<String, String> headers = Map.of();
        private String body = "";
        private Duration connectTimeout;
        private Duration readTimeout;
        private int status = 200;
        private String responseBody = "{}";
        private Exception failure;
        private int calls;

        private HttpAgtClient client(String usernameHeader, String passwordHeader) {
            return new HttpAgtClient(
                    "https://agt.example.test/sigt/fe/v1/",
                    usernameHeader, passwordHeader, CONNECT, READ, credentials, this);
        }

        private HttpAgtClient clientAt(String baseUrl) {
            return new HttpAgtClient(baseUrl, "Username", "Password", CONNECT, READ, credentials, this);
        }

        private ComplianceException assertError(HttpAgtClient client, String code, String message) {
            try {
                client.consultarFactura(Map.of("schemaVersion", "1.0"));
            } catch (ComplianceException error) {
                assertThat(error).isNotInstanceOf(AgtRetryableException.class);
                assertThat(error.code()).isEqualTo(code);
                assertThat(error.getMessage()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
                if (message != null) {
                    assertThat(error.getMessage()).isEqualTo(message);
                }
                assertThat(error.getCause()).isNull();
                return error;
            }
            throw new AssertionError("expected ComplianceException");
        }

        private void assertUnknown(HttpAgtClient client) {
            try {
                client.registarFactura(Map.of("schemaVersion", "1.0"));
            } catch (UnknownOutcomeException error) {
                assertThat(error.service()).isEqualTo("registarFactura");
                assertThat(error.getMessage()).contains("unknown").contains("must not be retried");
                assertThat(error.getMessage()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
                assertThat(error.toString()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
                assertThat(error.getCause()).isNull();
                return;
            }
            throw new AssertionError("expected UnknownOutcomeException");
        }

        private void assertRetryable(HttpAgtClient client, String code) {
            try {
                client.registarFactura(Map.of("schemaVersion", "1.0"));
            } catch (AgtRetryableException error) {
                assertThat(error.code()).isEqualTo(code);
                assertThat(error.getMessage()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
                assertThat(error.toString()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
                assertThat(error.getCause()).isNull();
                return;
            }
            throw new AssertionError("expected AgtRetryableException");
        }

        @Override
        public AgtHttpResponse send(String url, Map<String, String> headers, String jsonBody,
                                    Duration connectTimeout, Duration readTimeout)
                throws IOException, InterruptedException {
            this.urls.add(url);
            this.headers = new LinkedHashMap<>(headers);
            this.body = jsonBody;
            this.connectTimeout = connectTimeout;
            this.readTimeout = readTimeout;
            this.calls++;
            if (failure instanceof InterruptedException interrupted) {
                throw interrupted;
            }
            if (failure instanceof IOException io) {
                throw io;
            }
            return new AgtHttpResponse(status, responseBody);
        }
    }
}

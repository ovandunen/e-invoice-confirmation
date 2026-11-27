package tech.maola.invoicing.adapter.angola.client;

import tech.maola.invoicing.adapter.angola.EmitterCredentialProvider;
import tech.maola.invoicing.spi.AgtRetryableException;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Classification of scripted HTTP and I/O failures. No socket is opened. */
class AgtHttpFailureTest {

    private static final String USERNAME = "emitter-user-9";
    private static final String PASSWORD = "super-secret-value";
    private static final Duration CONNECT = Duration.ofSeconds(5);
    private static final Duration READ = Duration.ofSeconds(20);

    @Test
    void mutatingHttpFailuresAreUnknownAndCarryNoSecret() {
        for (String service : new String[] {"registarFactura", "solicitarSerie"}) {
            for (int status : new int[] {500, 502, 503, 504}) {
                Script script = script();
                script.status = status;
                script.responseBody = "{\"idError\":\"E99\",\"descriptionError\":\"boom " + PASSWORD + "\"}";
                UnknownOutcomeException error = assertUnknown(script, service);
                assertThat(error.service()).isEqualTo(service);
                assertThat(error.submissionUUID()).isNull();
                assertThat(error.documentNumbers()).isEmpty();
            }
            Script blank = script();
            blank.status = 200;
            blank.responseBody = "  ";
            assertUnknown(blank, service);

            Script html = script();
            html.status = 200;
            html.responseBody = "<html>" + PASSWORD + "</html>";
            assertUnknown(html, service);
        }
    }

    @Test
    void mutatingTransportFailuresSplitRetryableFromUnknown() {
        for (String service : new String[] {"registarFactura", "solicitarSerie"}) {
            assertRetryable(service, new ConnectException("refused " + PASSWORD), "AGT_RETRYABLE");
            assertRetryable(service, new UnknownHostException("agt.example.test"), "AGT_RETRYABLE");
            assertRetryable(service, new HttpConnectTimeoutException("connect " + PASSWORD), "AGT_RETRYABLE");
            assertRetryable(service, new SSLHandshakeException("handshake " + PASSWORD), "AGT_RETRYABLE");
            assertUnknown(service, new HttpTimeoutException("read " + PASSWORD));
            assertUnknown(service, new SocketException("Connection reset " + PASSWORD));
            assertUnknown(service, new IOException("broken pipe " + PASSWORD));
        }
    }

    @Test
    void validarDocumentoReadTimeoutAnd503AreUnknown() {
        assertUnknown("validarDocumento", new HttpTimeoutException("read " + PASSWORD));

        Script unavailable = script();
        unavailable.status = 503;
        unavailable.responseBody = "down " + PASSWORD;
        assertUnknown(unavailable, "validarDocumento");
    }

    @Test
    void readOnlyFailuresAreRetryable() {
        for (String service : new String[] {
                "obterEstado", "consultarFactura", "listarSeries", "listarFacturas"}) {
            Script http = script();
            http.status = 503;
            http.responseBody = "down " + PASSWORD;
            assertRetryable(http, service, "503");

            assertRetryable(service, new HttpTimeoutException("read " + PASSWORD), "AGT_RETRYABLE");
            assertRetryable(service, new ConnectException("refused " + PASSWORD), "AGT_RETRYABLE");
        }
    }

    @Test
    void blankOrShortCredentialsAreRejectedBeforeSend() {
        for (String username : new String[] {null, "  ", "abc"}) {
            for (String password : new String[] {null, "", "xyz"}) {
                Script script = new Script(username, password);
                assertThatThrownBy(() -> script.client().registarFactura(Map.of("schemaVersion", "1.0")))
                        .isInstanceOf(ComplianceException.class)
                        .isNotInstanceOf(AgtRetryableException.class)
                        .extracting(error -> ((ComplianceException) error).code())
                        .isEqualTo("AGT_CREDENTIALS");
                ComplianceException error = caught(script);
                assertThat(error.getMessage()).isEqualTo("AGT username and password must be configured");
                assertThat(error.getMessage()).doesNotContain("abc").doesNotContain("xyz");
                assertThat(error.toString()).doesNotContain("abc").doesNotContain("xyz");
                assertThat(script.calls).isZero();
            }
        }
    }

    @Test
    void interruptedMutatingCallIsUnknownAndReadOnlyCallIsRetryable() {
        Script mutating = script();
        mutating.failure = new InterruptedException("interrupted " + PASSWORD);
        try {
            assertUnknown(mutating, "registarFactura");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }

        Script reading = script();
        reading.failure = new InterruptedException("interrupted " + PASSWORD);
        try {
            assertRetryable(reading, "listarSeries", "AGT_RETRYABLE");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private static UnknownOutcomeException assertUnknown(Script script, String service) {
        try {
            call(script, service);
        } catch (UnknownOutcomeException error) {
            assertNoSecret(error);
            return error;
        }
        throw new AssertionError("expected UnknownOutcomeException");
    }

    private static void assertUnknown(String service, IOException failure) {
        Script script = script();
        script.failure = failure;
        assertUnknown(script, service);
    }

    private static void assertRetryable(Script script, String service, String code) {
        try {
            call(script, service);
        } catch (AgtRetryableException error) {
            assertThat(error.code()).isEqualTo(code);
            assertNoSecret(error);
            assertThat(error.getCause()).isNull();
            return;
        }
        throw new AssertionError("expected AgtRetryableException");
    }

    private static void assertRetryable(String service, IOException failure, String code) {
        Script script = script();
        script.failure = failure;
        assertRetryable(script, service, code);
    }

    private static void assertNoSecret(Throwable error) {
        assertThat(error.getMessage()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
        assertThat(error.toString()).doesNotContain(PASSWORD).doesNotContain(USERNAME);
    }

    private static ComplianceException caught(Script script) {
        try {
            script.client().registarFactura(Map.of("schemaVersion", "1.0"));
        } catch (ComplianceException error) {
            return error;
        }
        throw new AssertionError("expected ComplianceException");
    }

    private static void call(Script script, String service) {
        HttpAgtClient client = script.client();
        Map<String, Object> body = Map.of("schemaVersion", "1.0");
        switch (service) {
            case "registarFactura" -> client.registarFactura(body);
            case "solicitarSerie" -> client.solicitarSerie(body);
            case "obterEstado" -> client.obterEstado(body);
            case "consultarFactura" -> client.consultarFactura(body);
            case "listarSeries" -> client.listarSeries(body);
            case "listarFacturas" -> client.listarFacturas(body);
            case "validarDocumento" -> client.validarDocumento(body);
            default -> throw new IllegalArgumentException(service);
        }
    }

    private static Script script() {
        return new Script(USERNAME, PASSWORD);
    }

    private static final class Script implements AgtHttpSender {
        private final EmitterCredentialProvider credentials;
        private int status = 200;
        private String responseBody = "{}";
        private Exception failure;
        private int calls;

        private Script(String username, String password) {
            this.credentials = new EmitterCredentialProvider("AO541700100", username, password, null);
        }

        private HttpAgtClient client() {
            return new HttpAgtClient(
                    "https://agt.example.test/sigt/fe/v1/",
                    "Username", "Password", CONNECT, READ, credentials, this);
        }

        @Override
        public AgtHttpResponse send(String url, Map<String, String> headers, String jsonBody,
                                    Duration connectTimeout, Duration readTimeout)
                throws IOException, InterruptedException {
            calls++;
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

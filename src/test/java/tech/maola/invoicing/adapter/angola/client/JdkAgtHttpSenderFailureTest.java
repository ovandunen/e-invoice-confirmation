package tech.maola.invoicing.adapter.angola.client;

import com.sun.net.httpserver.HttpServer;
import tech.maola.invoicing.adapter.angola.EmitterCredentialProvider;
import tech.maola.invoicing.spi.AgtRetryableException;
import tech.maola.invoicing.spi.UnknownOutcomeException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The JDK sender against a local server. No remote host is contacted.
 * HttpServer writes HTTP 500 when a handler returns without a response, so the
 * closed-socket case accepts the request on a {@link ServerSocket} and closes it.
 */
class JdkAgtHttpSenderFailureTest {

    private static final String PASSWORD = "super-secret-value";
    private static final Duration CONNECT = Duration.ofMillis(400);
    private static final Duration READ = Duration.ofMillis(200);

    @Test
    void jdkSenderProducesTheClassifiedFailures() throws Exception {
        IOException refused = closedPort();
        assertThat(refused).isInstanceOf(ConnectException.class);
        assertClassified(refused, "registarFactura", AgtRetryableException.class);
        assertClassified(refused, "obterEstado", AgtRetryableException.class);

        IOException timedOut = readTimeout();
        assertThat(timedOut).isInstanceOf(HttpTimeoutException.class)
                .isNotInstanceOf(HttpConnectTimeoutException.class);
        assertClassified(timedOut, "registarFactura", UnknownOutcomeException.class);
        assertClassified(timedOut, "consultarFactura", AgtRetryableException.class);

        IOException closed = socketClosedAfterRead();
        assertThat(closed).isInstanceOf(IOException.class)
                .isNotInstanceOf(ConnectException.class)
                .isNotInstanceOf(UnknownHostException.class)
                .isNotInstanceOf(HttpConnectTimeoutException.class)
                .isNotInstanceOf(javax.net.ssl.SSLHandshakeException.class);
        assertClassified(closed, "solicitarSerie", UnknownOutcomeException.class);
        assertClassified(closed, "listarSeries", AgtRetryableException.class);
    }

    private static IOException closedPort() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.start();
        server.stop(0);
        return capture("http://127.0.0.1:" + port + "/registarFactura");
    }

    private static IOException readTimeout() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService executor = daemonPool();
        server.setExecutor(executor);
        server.createContext("/slow", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            return capture("http://127.0.0.1:" + server.getAddress().getPort() + "/slow");
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    private static IOException socketClosedAfterRead() throws IOException {
        try (ServerSocket listener = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            Thread accepter = new Thread(() -> {
                try (Socket socket = listener.accept()) {
                    InputStream in = socket.getInputStream();
                    byte[] buffer = new byte[4096];
                    while (in.read(buffer) != -1) {
                        // Read until the client finishes the request, then close.
                        if (endsRequest(buffer)) {
                            break;
                        }
                    }
                } catch (IOException ignored) {
                    // The client may already have given up.
                }
            }, "agt-close-after-read");
            accepter.setDaemon(true);
            accepter.start();
            return capture("http://127.0.0.1:" + listener.getLocalPort() + "/drop");
        }
    }

    private static boolean endsRequest(byte[] buffer) {
        String chunk = new String(buffer, StandardCharsets.ISO_8859_1);
        return chunk.contains("\r\n\r\n");
    }

    private static IOException capture(String url) throws IOException {
        try {
            new JdkAgtHttpSender(CONNECT).send(url, Map.of(
                    "Accept", "application/json",
                    "Content-Type", "application/json",
                    "Username", "emitter-user-9",
                    "Password", PASSWORD), "{}", CONNECT, READ);
        } catch (IOException ex) {
            return ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        throw new IOException("the JDK sender returned a response");
    }

    private static void assertClassified(IOException failure, String service, Class<?> type) {
        HttpAgtClient client = new HttpAgtClient(
                "https://agt.example.test/sigt/fe/v1",
                "Username", "Password", CONNECT, READ,
                new EmitterCredentialProvider("AO541700100", "emitter-user-9", PASSWORD, null),
                (url, headers, json, connect, read) -> {
                    throw failure;
                });
        Map<String, Object> body = Map.of("schemaVersion", "1.0");
        Throwable thrown = catchThrowable(() -> {
            switch (service) {
                case "registarFactura" -> client.registarFactura(body);
                case "solicitarSerie" -> client.solicitarSerie(body);
                case "obterEstado" -> client.obterEstado(body);
                case "consultarFactura" -> client.consultarFactura(body);
                case "listarSeries" -> client.listarSeries(body);
                default -> throw new IllegalArgumentException(service);
            }
        });
        assertThat(thrown).isInstanceOf(type);
        assertThat(thrown.getMessage()).doesNotContain(PASSWORD);
        assertThat(thrown.toString()).doesNotContain(PASSWORD);
        assertThat(thrown.getCause()).isNull();
    }

    private static ExecutorService daemonPool() {
        return Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "agt-http-test");
            thread.setDaemon(true);
            return thread;
        });
    }
}

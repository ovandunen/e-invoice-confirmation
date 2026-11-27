package tech.maola.invoicing.adapter.angola.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * JDK client for AGT. TLS verification is the platform default.
 * Redirects are not followed. Nothing here disables certificate checks.
 */
public final class JdkAgtHttpSender implements AgtHttpSender {

    private final HttpClient client;
    private final Duration connectTimeout;

    public JdkAgtHttpSender(Duration connectTimeout) {
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("AGT connect timeout is required");
        }
        this.connectTimeout = connectTimeout;
        this.client = openClient(connectTimeout);
    }

    @Override
    public AgtHttpResponse send(String url, Map<String, String> headers, String jsonBody,
                                Duration connectTimeout, Duration readTimeout)
            throws IOException, InterruptedException {
        HttpClient http = this.connectTimeout.equals(connectTimeout) ? client : openClient(connectTimeout);
        HttpResponse<String> response = http.send(
                request(url, headers, jsonBody, readTimeout),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String responseBody = response.body();
        return new AgtHttpResponse(response.statusCode(), responseBody == null ? "" : responseBody);
    }

    static HttpClient openClient(Duration connectTimeout) {
        return HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    static HttpRequest request(String url, Map<String, String> headers, String jsonBody, Duration readTimeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(readTimeout)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        headers.forEach(builder::header);
        return builder.build();
    }
}

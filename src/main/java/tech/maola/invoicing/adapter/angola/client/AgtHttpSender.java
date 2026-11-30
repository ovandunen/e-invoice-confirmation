package tech.maola.invoicing.adapter.angola.client;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

/**
 * One HTTPS POST. Tests substitute a fake so no socket is opened.
 * The platform TLS defaults stay in force. Do not install a trust-all context.
 */
public interface AgtHttpSender {

    AgtHttpResponse send(String url, Map<String, String> headers, String jsonBody,
                         Duration connectTimeout, Duration readTimeout)
            throws IOException, InterruptedException;
}

/** Status and body of one AGT response. The body is not part of {@code toString}. */
final class AgtHttpResponse {

    private final int status;
    private final String body;

    AgtHttpResponse(int status, String body) {
        this.status = status;
        this.body = body == null ? "" : body;
    }

    int status() {
        return status;
    }

    String body() {
        return body;
    }
}

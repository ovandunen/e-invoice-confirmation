package tech.maola.invoicing.adapter.angola.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tech.maola.invoicing.adapter.angola.EmitterCredentialProvider;
import tech.maola.invoicing.spi.ComplianceException;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Posts JSON to {@code {baseUrl}/{service}} and maps the HTTP status.
 * Credential values are read from the emitter provider on each call and are
 * never written into an exception message.
 */
final class AgtHttpTransport {

    static final int BODY_LIMIT = 200;

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };

    private final String baseUrl;
    private final String usernameHeader;
    private final String passwordHeader;
    private final Duration connectTimeout;
    private final Duration readTimeout;
    private final EmitterCredentialProvider credentials;
    private final AgtHttpSender sender;
    private final ObjectMapper mapper = new ObjectMapper();

    AgtHttpTransport(String baseUrl, String usernameHeader, String passwordHeader,
                     Duration connectTimeout, Duration readTimeout,
                     EmitterCredentialProvider credentials, AgtHttpSender sender) {
        this.baseUrl = httpsBase(baseUrl);
        this.usernameHeader = usernameHeader == null || usernameHeader.isBlank()
                ? "Username" : usernameHeader.trim();
        this.passwordHeader = passwordHeader == null || passwordHeader.isBlank()
                ? "Password" : passwordHeader.trim();
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()
                || readTimeout == null || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("AGT connect and read timeouts are required");
        }
        if (credentials == null || sender == null) {
            throw new IllegalArgumentException("AGT credentials and HTTP sender are required");
        }
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
        this.credentials = credentials;
        this.sender = sender;
    }

    Map<String, Object> post(String service, Map<String, Object> body) {
        try {
            AgtHttpResponse response = sender.send(
                    baseUrl + "/" + service, headers(), write(body), connectTimeout, readTimeout);
            return interpret(service, response.status(), response.body());
        } catch (InterruptedException ex) {
            throw AgtOutcomeClassifier.interrupted(service);
        } catch (IOException ex) {
            throw AgtOutcomeClassifier.io(service, ex);
        }
    }

    private Map<String, String> headers() {
        String username = credentials.username();
        String password = credentials.password();
        if (username == null || username.isBlank() || username.length() < 4
                || password == null || password.isBlank() || password.length() < 4) {
            throw new ComplianceException(
                    "AGT_CREDENTIALS",
                    "AGT username and password must be configured");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        headers.put(usernameHeader, username);
        headers.put(passwordHeader, password);
        return headers;
    }

    private Map<String, Object> interpret(String service, int status, String body) {
        return AgtOutcomeClassifier.http(
                service, status, body, parseObject(body), credentials.username(), credentials.password());
    }

    private String write(Map<String, Object> body) {
        try {
            return mapper.writeValueAsString(body == null ? Map.of() : body);
        } catch (IOException ex) {
            throw new ComplianceException("AGT_REQUEST", "Could not encode the AGT request");
        }
    }

    private Map<String, Object> parseObject(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode node = mapper.readTree(body);
            if (node == null || !node.isObject()) {
                return null;
            }
            return mapper.convertValue(node, MAP);
        } catch (IOException ex) {
            return null;
        }
    }

    private static String httpsBase(String baseUrl) {
        String trimmed = baseUrl == null ? "" : baseUrl.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("AGT base URL is required");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("AGT base URL must be https and must not contain credentials");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("AGT base URL must be https and must not contain credentials");
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}

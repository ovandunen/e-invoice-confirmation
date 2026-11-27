package com.tms.compliance.adapter.angola.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tms.compliance.adapter.angola.EmitterCredentialProvider;
import com.tms.compliance.spi.ComplianceException;
import com.tms.compliance.spi.UnknownOutcomeException;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Posts JSON to {@code {baseUrl}/{service}} and maps the HTTP status.
 * Credential values are read from the emitter provider on each call and are
 * never written into an exception message.
 */
final class AgtHttpTransport {

    static final int BODY_LIMIT = 200;

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };

    private static final Pattern SENSITIVE_JSON = Pattern.compile(
            "(\"(?:password|username|authorization|token|secret|accesstoken|privatekey"
                    + "|jwssignature|jwssoftwaresignature|jwsdocumentsignature)\"\\s*:\\s*)"
                    + "\"(?:\\\\.|[^\"\\\\])*\"",
            Pattern.CASE_INSENSITIVE);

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
            return interpret(response.status(), response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UnknownOutcomeException(service);
        } catch (IOException ex) {
            throw new UnknownOutcomeException(service);
        }
    }

    private Map<String, String> headers() {
        Map<String, String> headers = new LinkedHashMap<>();
        String username = credentials.username();
        String password = credentials.password();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        headers.put(usernameHeader, username == null ? "" : username);
        headers.put(passwordHeader, password == null ? "" : password);
        return headers;
    }

    private Map<String, Object> interpret(int status, String body) {
        Map<String, Object> parsed = parseObject(body);
        if (status == 200) {
            if (parsed != null) {
                return parsed;
            }
            if (body == null || body.isBlank()) {
                return Map.of();
            }
            throw new ComplianceException("200", redact(body));
        }
        if (status == 400 && parsed != null && parsed.get("errorList") != null) {
            return parsed;
        }
        if (parsed != null) {
            Object id = parsed.get("idError");
            Object description = parsed.get("descriptionError");
            if (id instanceof String idText && description instanceof String descriptionText
                    && !idText.isBlank() && !descriptionText.isBlank()) {
                throw new ComplianceException(redact(idText), redact(descriptionText));
            }
        }
        throw new ComplianceException(Integer.toString(status), redact(body));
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

    private String redact(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = raw;
        String[] secrets = {credentials.password(), credentials.username()};
        for (String secret : secrets) {
            if (secret == null || secret.isEmpty()) {
                continue;
            }
            if (secret.length() < 4) {
                cleaned = cleaned.equals(secret) ? "[redacted]" : cleaned;
            } else {
                cleaned = cleaned.replace(secret, "[redacted]");
            }
        }
        cleaned = SENSITIVE_JSON.matcher(cleaned).replaceAll("$1\"[redacted]\"");
        return cleaned.length() > BODY_LIMIT ? cleaned.substring(0, BODY_LIMIT) : cleaned;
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

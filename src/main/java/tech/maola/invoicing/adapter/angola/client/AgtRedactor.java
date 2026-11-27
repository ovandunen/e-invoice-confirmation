package tech.maola.invoicing.adapter.angola.client;

import java.util.regex.Pattern;

/** Removes credential and signature values from a body copied into an exception. */
final class AgtRedactor {

    private static final Pattern SENSITIVE_JSON = Pattern.compile(
            "(\"(?:password|username|authorization|token|secret|accesstoken|privatekey"
                    + "|jwssignature|jwssoftwaresignature|jwsdocumentsignature)\"\\s*:\\s*)"
                    + "\"(?:\\\\.|[^\"\\\\])*\"",
            Pattern.CASE_INSENSITIVE);

    private AgtRedactor() {
    }

    static String redact(String raw, String username, String password) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = replace(replace(raw, password), username);
        cleaned = SENSITIVE_JSON.matcher(cleaned).replaceAll("$1\"[redacted]\"");
        return cleaned.length() > AgtHttpTransport.BODY_LIMIT
                ? cleaned.substring(0, AgtHttpTransport.BODY_LIMIT)
                : cleaned;
    }

    /** Secrets shorter than 4 characters are rejected before send and are not copied here. */
    private static String replace(String cleaned, String secret) {
        if (secret == null || secret.length() < 4) {
            return cleaned;
        }
        return cleaned.replace(secret, "[redacted]");
    }
}

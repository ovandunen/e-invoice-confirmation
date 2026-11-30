package tech.maola.invoicing.adapter.angola.client;

import tech.maola.invoicing.spi.AgtRetryableException;
import tech.maola.invoicing.spi.ComplianceException;
import tech.maola.invoicing.spi.UnknownOutcomeException;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.util.Map;

/**
 * Decides whether an AGT HTTP call returned a body, failed in a way that may be
 * retried, or ended with an unknown outcome.
 */
final class AgtOutcomeClassifier {

    private AgtOutcomeClassifier() {
    }

    static Map<String, Object> http(String service, int status, String body, Map<String, Object> parsed,
                                    String username, String password) {
        if (status >= 500 && status <= 599) {
            throw httpFailure(service, status);
        }
        if (status == 200) {
            if (parsed != null) {
                return parsed;
            }
            throw httpFailure(service, status);
        }
        if (status == 400 && parsed != null && parsed.get("errorList") != null) {
            return parsed;
        }
        if (parsed != null) {
            Object id = parsed.get("idError");
            Object description = parsed.get("descriptionError");
            if (id instanceof String idText && description instanceof String descriptionText
                    && !idText.isBlank() && !descriptionText.isBlank()) {
                throw new ComplianceException(
                        AgtRedactor.redact(idText, username, password),
                        AgtRedactor.redact(descriptionText, username, password));
            }
        }
        throw new ComplianceException(
                Integer.toString(status), AgtRedactor.redact(body, username, password));
    }

    static RuntimeException io(String service, IOException failure) {
        if (mutating(service) && !notSent(failure)) {
            return new UnknownOutcomeException(service);
        }
        return retryable(service, "AGT_RETRYABLE",
                "AGT " + service + " failed before a response and may be retried");
    }

    static RuntimeException interrupted(String service) {
        Thread.currentThread().interrupt();
        if (mutating(service)) {
            return new UnknownOutcomeException(service);
        }
        return retryable(service, "AGT_RETRYABLE",
                "AGT " + service + " failed before a response and may be retried");
    }

    private static RuntimeException httpFailure(String service, int status) {
        if (mutating(service)) {
            return new UnknownOutcomeException(service);
        }
        return retryable(service, Integer.toString(status),
                "AGT " + service + " failed with HTTP " + status + " and may be retried");
    }

    private static AgtRetryableException retryable(String service, String code, String message) {
        return new AgtRetryableException(code, message);
    }

    private static boolean mutating(String service) {
        return "registarFactura".equals(service)
                || "solicitarSerie".equals(service)
                || "validarDocumento".equals(service);
    }

    /** True when the failure happened before request bytes could reach AGT. */
    private static boolean notSent(IOException failure) {
        return failure instanceof ConnectException
                || failure instanceof UnknownHostException
                || failure instanceof HttpConnectTimeoutException
                || failure instanceof SSLHandshakeException;
    }
}

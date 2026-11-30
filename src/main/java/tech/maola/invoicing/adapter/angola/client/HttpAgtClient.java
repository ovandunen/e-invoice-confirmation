package tech.maola.invoicing.adapter.angola.client;

import tech.maola.invoicing.adapter.angola.EmitterCredentialProvider;

import java.time.Duration;
import java.util.Map;

/**
 * HTTPS JSON transport for the AGT DS.120 services.
 * Every call is a POST to {@code {baseUrl}/{service}}. The base URL comes from
 * configuration. There is no production host in this class.
 */
public final class HttpAgtClient implements AgtClient {

    private final AgtHttpTransport transport;

    public HttpAgtClient(String baseUrl, String usernameHeader, String passwordHeader,
                         Duration connectTimeout, Duration readTimeout,
                         EmitterCredentialProvider credentials, AgtHttpSender sender) {
        this.transport = new AgtHttpTransport(
                baseUrl, usernameHeader, passwordHeader, connectTimeout, readTimeout, credentials, sender);
    }

    @Override
    public Map<String, Object> registarFactura(Map<String, Object> fullRequest) {
        return transport.post("registarFactura", fullRequest);
    }

    @Override
    public Map<String, Object> obterEstado(Map<String, Object> fullRequest) {
        return transport.post("obterEstado", fullRequest);
    }

    @Override
    public Map<String, Object> listarFacturas(Map<String, Object> fullRequest) {
        return transport.post("listarFacturas", fullRequest);
    }

    @Override
    public Map<String, Object> consultarFactura(Map<String, Object> fullRequest) {
        return transport.post("consultarFactura", fullRequest);
    }

    @Override
    public Map<String, Object> solicitarSerie(Map<String, Object> fullRequest) {
        return transport.post("solicitarSerie", fullRequest);
    }

    @Override
    public Map<String, Object> listarSeries(Map<String, Object> fullRequest) {
        return transport.post("listarSeries", fullRequest);
    }

    @Override
    public Map<String, Object> validarDocumento(Map<String, Object> fullRequest) {
        return transport.post("validarDocumento", fullRequest);
    }
}

package tech.maola.invoicing.adapter.angola;

import java.util.List;

/** Typed {@code obterEstado} result. {@code consultarFactura} is not called. */
public record AgtPoll(
        String requestId,
        String resultCode,
        AgtPollStatus status,
        List<AgtDocumentOutcome> documents,
        List<AgtError> requestErrors) {

    public AgtPoll {
        documents = List.copyOf(documents);
        requestErrors = List.copyOf(requestErrors);
    }
}

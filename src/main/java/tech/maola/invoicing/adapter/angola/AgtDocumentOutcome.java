package tech.maola.invoicing.adapter.angola;

import java.util.List;

/** One document in {@code documentStatusList}: status {@code V} or {@code I}, plus its errors. */
public record AgtDocumentOutcome(String documentNo, String documentStatus, List<AgtError> errors) {

    public AgtDocumentOutcome {
        errors = List.copyOf(errors);
    }
}

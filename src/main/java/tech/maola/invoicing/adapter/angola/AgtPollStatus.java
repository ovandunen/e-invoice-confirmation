package tech.maola.invoicing.adapter.angola;

/** Aggregate {@code obterEstado} result. Result code 1 is {@link #PER_DOCUMENT}. */
public enum AgtPollStatus {
    ACCEPTED,
    REJECTED,
    PENDING,
    CANCELLED,
    PER_DOCUMENT
}

package tech.maola.invoicing.domain;

import java.util.UUID;

public abstract class Domain {

    private UUID id;

    public Domain(UUID id) {
       this.id = id;
    }

    public UUID id() {
        return id;
    }

    public UUID getId() {
        return id();
    }
}

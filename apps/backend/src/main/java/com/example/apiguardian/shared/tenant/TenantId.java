package com.example.apiguardian.shared.tenant;

import java.util.Objects;
import java.util.UUID;

/**
 * The organization the current request acts for. Application services take it explicitly so
 * tenant scoping is enforced in the backend query layer, never only in the UI.
 */
public record TenantId(UUID value) {

    public TenantId {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}

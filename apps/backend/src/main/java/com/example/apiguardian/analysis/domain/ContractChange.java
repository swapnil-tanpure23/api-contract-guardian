package com.example.apiguardian.analysis.domain;

import java.util.Map;
import java.util.Objects;

/**
 * One semantic difference between two contracts, before classification.
 *
 * @param operation     display name of the affected operation, e.g. {@code POST /payments}
 * @param location      human-readable element path inside the operation, e.g.
 *                      {@code request.body[application/json].reference}
 * @param basePointer   JSON Pointer in the base document (null if the element is new)
 * @param headPointer   JSON Pointer in the head document (null if the element was removed)
 * @param attributes    extra classification inputs, e.g. {@code required=true}
 */
public record ContractChange(
        ChangeType type,
        Direction direction,
        String operation,
        String location,
        String basePointer,
        String headPointer,
        String baseValue,
        String headValue,
        Map<String, String> attributes) {

    public ContractChange {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(direction, "direction");
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    public String attribute(String name) {
        return attributes.get(name);
    }

    public boolean flag(String name) {
        return Boolean.parseBoolean(attributes.get(name));
    }

    /** Stable identity used for deduplication and finding fingerprints. */
    public String identity() {
        return String.join("|", type.name(), direction.name(), String.valueOf(operation), String.valueOf(location),
                String.valueOf(baseValue), String.valueOf(headValue));
    }
}

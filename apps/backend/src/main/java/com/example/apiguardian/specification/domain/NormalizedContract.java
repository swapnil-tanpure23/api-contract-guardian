package com.example.apiguardian.specification.domain;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Canonical, parser-independent representation of an OpenAPI contract.
 *
 * <p>Everything that does not affect the wire contract (formatting, key order, comments,
 * descriptions, examples, info metadata) is dropped, so two documents that describe the same
 * contract normalize to equal values. Maps are sorted to make iteration order deterministic.
 */
public record NormalizedContract(
        String openApiVersion,
        SortedMap<OperationKey, Operation> operations,
        SortedMap<String, SecurityScheme> securitySchemes) {

    public NormalizedContract {
        Objects.requireNonNull(openApiVersion, "openApiVersion");
        operations = Collections.unmodifiableSortedMap(new TreeMap<>(operations));
        securitySchemes = Collections.unmodifiableSortedMap(new TreeMap<>(securitySchemes));
    }

    public static NormalizedContract of(String version, Map<OperationKey, Operation> ops) {
        return new NormalizedContract(version, new TreeMap<>(ops), new TreeMap<>());
    }
}

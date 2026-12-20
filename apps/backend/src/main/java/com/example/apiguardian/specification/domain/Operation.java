package com.example.apiguardian.specification.domain;

import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A single API operation in canonical form.
 *
 * @param rawPath           the path as written in the source document (for display)
 * @param pointer           JSON Pointer of the operation in the source document
 * @param security          effective security requirements; {@code null} means "none declared",
 *                          an empty list means "explicitly anonymous"
 */
public record Operation(
        String rawPath,
        String method,
        String operationId,
        String pointer,
        SortedSet<String> tags,
        SortedMap<ParameterKey, Parameter> parameters,
        RequestBody requestBody,
        SortedMap<String, Response> responses,
        List<SecurityRequirement> security,
        boolean deprecated) {

    public Operation {
        tags = Collections.unmodifiableSortedSet(new TreeSet<>(tags));
        parameters = Collections.unmodifiableSortedMap(new TreeMap<>(parameters));
        responses = Collections.unmodifiableSortedMap(new TreeMap<>(responses));
        security = security == null ? null : List.copyOf(security);
    }

    public String displayName() {
        return method + " " + rawPath;
    }
}

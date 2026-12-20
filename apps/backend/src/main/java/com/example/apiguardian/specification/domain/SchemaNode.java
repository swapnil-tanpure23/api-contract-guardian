package com.example.apiguardian.specification.domain;

import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Canonical JSON Schema subset used for comparison.
 *
 * @param types        JSON types; OpenAPI 3.0 {@code nullable: true} is represented as an extra
 *                     {@code "null"} type so 3.0 and 3.1 documents compare uniformly
 * @param refName      component name when this node came from a {@code $ref} (for evidence)
 * @param pointer      JSON Pointer of the schema definition in the source document
 * @param circularRef  true when this node is a back-reference in a recursive schema; its
 *                     children are intentionally not expanded
 * @param additionalProperties {@code "true"}, {@code "false"}, {@code "schema"} or {@code null} (unspecified)
 * @param compositionKinds which of allOf/oneOf/anyOf/not are present, with member counts
 */
public record SchemaNode(
        SortedSet<String> types,
        String format,
        SortedMap<String, SchemaNode> properties,
        SortedSet<String> required,
        List<String> enumValues,
        SchemaNode items,
        Boolean readOnly,
        Boolean writeOnly,
        String additionalProperties,
        SortedMap<String, Integer> compositionKinds,
        String refName,
        String pointer,
        boolean circularRef) {

    public SchemaNode {
        types = Collections.unmodifiableSortedSet(new TreeSet<>(types));
        properties = Collections.unmodifiableSortedMap(new TreeMap<>(properties));
        required = Collections.unmodifiableSortedSet(new TreeSet<>(required));
        enumValues = enumValues == null ? null : List.copyOf(enumValues);
        compositionKinds = Collections.unmodifiableSortedMap(new TreeMap<>(compositionKinds));
    }

    public boolean isNullable() {
        return types.contains("null");
    }

    /** Types without the synthetic {@code null}. */
    public SortedSet<String> nonNullTypes() {
        TreeSet<String> result = new TreeSet<>(types);
        result.remove("null");
        return result;
    }

    public boolean isReadOnly() {
        return Boolean.TRUE.equals(readOnly);
    }

    public boolean isWriteOnly() {
        return Boolean.TRUE.equals(writeOnly);
    }
}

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
 * @param constraints  value constraints (bounds, lengths, pattern, item counts)
 * @param additionalProperties {@code "true"}, {@code "false"}, {@code "schema"} or {@code null} (unspecified)
 * @param variants     members of {@code oneOf}, {@code anyOf} and {@code not}, keyed by keyword;
 *                     {@code allOf} is flattened into this node instead
 * @param refName      component name when this node came from a {@code $ref} (for evidence)
 * @param pointer      JSON Pointer of the schema definition in the source document
 * @param circularRef  true when this node is a back-reference in a recursive schema; its
 *                     children are intentionally not expanded
 */
public record SchemaNode(
        SortedSet<String> types,
        String format,
        SortedMap<String, SchemaNode> properties,
        SortedSet<String> required,
        List<String> enumValues,
        SchemaNode items,
        Constraints constraints,
        Boolean readOnly,
        Boolean writeOnly,
        Boolean deprecated,
        String additionalProperties,
        SortedMap<String, List<SchemaNode>> variants,
        String refName,
        String pointer,
        boolean circularRef) {

    public SchemaNode {
        types = Collections.unmodifiableSortedSet(new TreeSet<>(types));
        properties = Collections.unmodifiableSortedMap(new TreeMap<>(properties));
        required = Collections.unmodifiableSortedSet(new TreeSet<>(required));
        enumValues = enumValues == null ? null : List.copyOf(enumValues);
        constraints = constraints == null ? Constraints.NONE : constraints;
        TreeMap<String, List<SchemaNode>> v = new TreeMap<>();
        variants.forEach((k, list) -> v.put(k, List.copyOf(list)));
        variants = Collections.unmodifiableSortedMap(v);
    }

    /** Back-reference placeholder for a recursive schema. */
    public static SchemaNode circular(String refName, String pointer) {
        return new SchemaNode(new TreeSet<>(), null, new TreeMap<>(), new TreeSet<>(), null, null, Constraints.NONE,
                null, null, null, null, new TreeMap<>(), refName, pointer, true);
    }

    public SchemaNode withRef(String name) {
        return new SchemaNode(types, format, properties, required, enumValues, items, constraints, readOnly, writeOnly,
                deprecated, additionalProperties, variants, name, pointer, circularRef);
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

    public boolean isDeprecated() {
        return Boolean.TRUE.equals(deprecated);
    }
}

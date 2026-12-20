package com.example.apiguardian.specification.domain;

/**
 * Request parameter in canonical form.
 *
 * @param style   serialization style (form, simple, ...), {@code null} when using the default
 * @param explode serialization explode flag, {@code null} when using the default
 */
public record Parameter(
        ParameterKey key,
        boolean required,
        boolean deprecated,
        String style,
        Boolean explode,
        SchemaNode schema,
        String pointer) {
}

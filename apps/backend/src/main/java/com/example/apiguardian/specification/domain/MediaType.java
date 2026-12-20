package com.example.apiguardian.specification.domain;

/** A media type entry; {@code schema} may be {@code null} when the document declares none. */
public record MediaType(String name, SchemaNode schema, String pointer) {
}

package com.example.apiguardian.specification.domain;

/** Response header in canonical form; names are lower-cased (HTTP headers are case-insensitive). */
public record Header(String name, boolean required, boolean deprecated, SchemaNode schema, String pointer) {
}

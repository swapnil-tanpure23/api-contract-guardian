package com.example.apiguardian.specification.domain;

/** Security scheme definition (only fields that affect clients). */
public record SecurityScheme(String name, String type, String scheme, String in, String parameterName) {
}

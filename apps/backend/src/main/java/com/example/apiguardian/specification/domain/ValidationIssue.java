package com.example.apiguardian.specification.domain;

/**
 * A structured validation problem.
 *
 * @param code    stable machine-readable code, e.g. {@code SPEC_UNSUPPORTED_VERSION}
 * @param pointer JSON Pointer to the offending location, or {@code null} if document-level
 */
public record ValidationIssue(String code, String message, String pointer) {
}

package com.example.apiguardian.specification.domain;

import java.util.List;

/** Thrown when a specification cannot be safely analyzed. Carries all issues found. */
public class SpecificationValidationException extends RuntimeException {

    private final transient List<ValidationIssue> issues;

    public SpecificationValidationException(List<ValidationIssue> issues) {
        super(issues.isEmpty() ? "Specification is invalid" : issues.getFirst().message());
        this.issues = List.copyOf(issues);
    }

    public static SpecificationValidationException of(String code, String message, String pointer) {
        return new SpecificationValidationException(List.of(new ValidationIssue(code, message, pointer)));
    }

    public List<ValidationIssue> issues() {
        return issues;
    }
}

package com.example.apiguardian.specification.domain;

/**
 * Port: parse, validate and normalize an OpenAPI document.
 *
 * <p>Implementations must be deterministic, must not perform network I/O (remote {@code $ref}s are
 * rejected until an allowlisted resolver exists) and must enforce size limits.
 */
public interface ContractParser {

    /**
     * @throws SpecificationValidationException when the document is malformed, unsupported or unsafe
     */
    ParsedContract parse(String content);

    record ParsedContract(String openApiVersion, NormalizedContract contract, java.util.List<ValidationIssue> warnings) {
    }
}

package com.example.apiguardian.dependency.domain;

import com.example.apiguardian.specification.domain.OperationKey;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One consumer's use of one provider specification.
 *
 * @param operation     the operation, for scope {@code OPERATION}
 * @param fields        response field locations the consumer reads, in the engine's location syntax
 *                      (e.g. {@code response 200[application/json].status}); empty = the whole operation
 * @param openFields    locations the consumer reads as a whole (free-form or recursive): anything under them counts
 * @param schemaPointer JSON Pointer of a component schema or property, for scope {@code SCHEMA}
 */
public record Dependency(UUID id, UUID consumerId, UUID providerSpecificationId, DependencyScope scope,
                         OperationKey operation, String operationDisplay, Set<String> fields, Set<String> openFields,
                         String schemaPointer, VerificationStatus verification, EvidenceSource source,
                         String evidenceReference, Instant lastObservedAt, String lastObservedRevision) {

    public Dependency {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(verification, "verification");
        fields = fields == null ? Set.of() : Set.copyOf(fields);
        openFields = openFields == null ? Set.of() : Set.copyOf(openFields);
        if (scope == DependencyScope.OPERATION && operation == null) {
            throw new IllegalArgumentException("OPERATION dependencies need an operation");
        }
        if (scope == DependencyScope.SCHEMA && schemaPointer == null) {
            throw new IllegalArgumentException("SCHEMA dependencies need a schema pointer");
        }
    }

    /** Human-readable description of what the consumer uses. */
    public String describe() {
        return switch (scope) {
            case API -> "the whole API";
            case OPERATION -> operationDisplay + (fields.isEmpty() && openFields.isEmpty() ? ""
                    : " (" + (fields.size() + openFields.size()) + " response fields)");
            case SCHEMA -> SchemaPointers.display(schemaPointer);
        };
    }
}

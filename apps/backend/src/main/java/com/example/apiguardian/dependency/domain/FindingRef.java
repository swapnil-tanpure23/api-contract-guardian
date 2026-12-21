package com.example.apiguardian.dependency.domain;

import com.example.apiguardian.specification.domain.OperationKey;
import java.util.Optional;
import java.util.UUID;

/** The parts of a stored finding that impact matching needs. */
public record FindingRef(UUID id, String ruleId, String compatibility, String title, String direction,
                         String operation, String location, String basePointer, String headPointer) {

    /** Findings without an operation (e.g. a security scheme change) concern the whole API. */
    public boolean global() {
        return operation == null || operation.isBlank();
    }

    /** Parses the engine's {@code METHOD /path} display name into the normalized operation identity. */
    public Optional<OperationKey> operationKey() {
        return parseOperation(operation);
    }

    public static Optional<OperationKey> parseOperation(String display) {
        if (display == null) {
            return Optional.empty();
        }
        String s = display.strip();
        int space = s.indexOf(' ');
        if (space <= 0 || space == s.length() - 1) {
            return Optional.empty();
        }
        String method = s.substring(0, space);
        String path = s.substring(space + 1).strip();
        if (!method.matches("(?i)get|put|post|delete|options|head|patch|trace") || !path.startsWith("/")) {
            return Optional.empty();
        }
        return Optional.of(OperationKey.of(path, method));
    }
}

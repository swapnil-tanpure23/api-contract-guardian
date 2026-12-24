package com.example.apiguardian.testing.application;

import com.example.apiguardian.testing.domain.TestStatus;
import java.util.List;

/** What the runner reports about one test. */
public record ReportedResult(String id, TestStatus status, String reason, String message, Integer httpStatus,
                             String contentType, String bodyExcerpt, Long durationMs, List<Assertion> assertions) {

    /** One check the runner made; {@code outcome} is PASSED, FAILED or NOT_CHECKED. */
    public record Assertion(String name, String outcome, String detail) {
    }
}

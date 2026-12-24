package com.example.apiguardian.testing.application;

import com.example.apiguardian.agent.application.Redactor;
import com.example.apiguardian.testing.application.ReportedResult.Assertion;
import com.example.apiguardian.testing.domain.TestDefinition;
import com.example.apiguardian.testing.domain.TestStatus;
import com.example.apiguardian.testing.infrastructure.TestStore.CaseResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Turns what the runner reported about one test into a stored result. It can only downgrade: a
 * claim its own evidence does not support becomes {@code ERROR}, and nothing becomes {@code PASSED}.
 */
@Component
class ResultAssessor {

    private final ObjectMapper json;

    ResultAssessor(ObjectMapper json) {
        this.json = json;
    }

    CaseResult assess(TestDefinition test, int position, String requestLine, ReportedResult r) {
        if (r == null || r.status() == null) {
            return error(test.id(), position, requestLine, "NOT_REPORTED", "The runner reported no result");
        }
        List<Assertion> assertions = r.assertions() == null ? List.of()
                : r.assertions().stream().limit(20).toList();
        boolean statusOk = r.httpStatus() != null
                && TestDefinition.statusMatches(test.expect().statuses(), r.httpStatus());
        boolean noneFailed = assertions.stream().allMatch(a -> "PASSED".equals(a.outcome()));
        boolean consistent = switch (r.status()) {
            case PASSED -> statusOk && !assertions.isEmpty() && noneFailed;
            case FAILED -> r.httpStatus() != null && assertions.stream().anyMatch(a -> "FAILED".equals(a.outcome()));
            case ERROR, SKIPPED -> true;
        };
        TestStatus status = consistent ? r.status() : TestStatus.ERROR;
        String reason = consistent ? r.reason() : "INCONSISTENT_RESULT";
        String message = consistent ? r.message() : "The reported status does not match the recorded response";
        return new CaseResult(test.id(), position, requestLine, status, text(reason, 32), text(message, 500),
                r.httpStatus(), text(r.contentType(), 200),
                status == TestStatus.PASSED ? null : text(r.bodyExcerpt(), 2000), write(assertions),
                r.durationMs() == null ? null : Math.max(0, r.durationMs()));
    }

    static CaseResult error(String id, int position, String requestLine, String reason, String message) {
        return new CaseResult(id, position, requestLine, TestStatus.ERROR, reason, message, null, null, null, "[]",
                null);
    }

    private String write(List<Assertion> assertions) {
        try {
            return json.writeValueAsString(assertions.stream().map(a -> new Assertion(text(a.name(), 100),
                    text(a.outcome(), 16), text(a.detail(), 500))).toList());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Response text belongs to someone else's service: credentials masked, control characters removed. */
    static String text(String value, int max) {
        if (value == null) {
            return null;
        }
        String clean = Redactor.redact(value).replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        return clean.length() <= max ? clean : clean.substring(0, max - 1) + "…";
    }
}

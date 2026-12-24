package com.example.apiguardian.testing.domain;

import java.util.Collection;

/** Run status and counts, computed only from per-test results (spec §4.5: no invented passes). */
public record RunOutcome(String status, int total, int passed, int failed, int errored, int skipped) {

    public static RunOutcome of(Collection<TestStatus> results) {
        int passed = count(results, TestStatus.PASSED);
        int failed = count(results, TestStatus.FAILED);
        int errored = count(results, TestStatus.ERROR);
        String status = failed > 0 ? "FAILED" : errored > 0 ? "ERROR" : passed > 0 ? "PASSED" : "INCONCLUSIVE";
        return new RunOutcome(status, results.size(), passed, failed, errored, count(results, TestStatus.SKIPPED));
    }

    private static int count(Collection<TestStatus> results, TestStatus status) {
        return (int) results.stream().filter(status::equals).count();
    }
}

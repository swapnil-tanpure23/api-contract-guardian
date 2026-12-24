package com.example.apiguardian.testing.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Groups failed and errored tests by what the runner observed and suggests a likely cause. It reads
 * results; it cannot change them.
 */
public final class FailureAnalyzer {

    /**
     * @param httpStatus status received, or null when there was no response
     * @param reason     the runner's machine-readable reason, e.g. {@code STATUS} or {@code SCHEMA}
     */
    public record Failure(String testId, TestDefinition.Kind kind, TestStatus status, Integer httpStatus,
                          String reason, List<String> findings) {
    }

    /** @param predicted true when a finding of this analysis explains the failure */
    public record Group(String category, String title, String likelyCause, boolean predicted, List<String> tests,
                        List<String> findings) {
    }

    private enum Category {
        UNREACHABLE("The service could not be reached",
                "The target is down, the address is wrong, or the runner may not connect to it."),
        TIMEOUT("The service did not answer in time", "The target is slow or overloaded."),
        NOT_COMPLETED("The tests were not completed", "The run was cut short, or the runner reported no usable result."),
        AUTHENTICATION_NOT_ENFORCED("A request without credentials was not refused",
                "The operation does not check credentials, although the base contract requires them."),
        INVALID_REQUEST_ACCEPTED("An incomplete request was not refused as invalid",
                "The service does not validate this input, or it reports the problem with another status."),
        CREDENTIALS_REJECTED("Credentials were refused",
                "The runner has no valid credentials for this target, or the required permissions changed."),
        OPERATION_MISSING("The operation or resource was not found",
                "The operation was removed or moved, or the test uses an ID that does not exist in the target."),
        REQUEST_REJECTED("A request that used to be valid was refused",
                "The service now requires or limits something that existing clients do not send."),
        SERVER_ERROR("The service failed", "The service returned a server error for a valid request."),
        RESPONSE_CHANGED("The response no longer matches what clients read",
                "A field was removed, or a type or value changed, compared with the base contract."),
        OTHER("Unexpected answer", "The service answered with a status the base contract does not document.");

        private final String title;
        private final String cause;

        Category(String title, String cause) {
            this.title = title;
            this.cause = cause;
        }
    }

    private FailureAnalyzer() {
    }

    public static List<Group> analyze(List<Failure> failures) {
        record Key(Category category, boolean predicted) {
        }
        Map<Key, List<Failure>> groups = new LinkedHashMap<>();
        failures.stream().filter(f -> f.status() == TestStatus.FAILED || f.status() == TestStatus.ERROR)
                .forEach(f -> {
                    Category c = categorize(f);
                    boolean predicted = !f.findings().isEmpty() && f.status() == TestStatus.FAILED
                            && (c == Category.REQUEST_REJECTED || c == Category.OPERATION_MISSING
                            || c == Category.RESPONSE_CHANGED || c == Category.CREDENTIALS_REJECTED);
                    groups.computeIfAbsent(new Key(c, predicted), k -> new ArrayList<>()).add(f);
                });
        return groups.entrySet().stream().map(e -> new Group(e.getKey().category().name(),
                e.getKey().category().title,
                e.getKey().predicted() ? e.getKey().category().cause + " This analysis found such a change."
                        : e.getKey().category().cause + (observed(e.getKey().category())
                        ? " No finding predicts this, so check the test data and the environment first." : ""),
                e.getKey().predicted(),
                e.getValue().stream().map(Failure::testId).toList(),
                e.getKey().predicted() ? e.getValue().stream().flatMap(f -> f.findings().stream()).distinct().toList()
                        : List.of())).toList();
    }

    /** Categories where the service gave an answer a finding could have predicted. */
    private static boolean observed(Category c) {
        return c == Category.REQUEST_REJECTED || c == Category.OPERATION_MISSING || c == Category.RESPONSE_CHANGED
                || c == Category.OTHER;
    }

    private static Category categorize(Failure f) {
        if (f.status() == TestStatus.ERROR) {
            return switch (String.valueOf(f.reason())) {
                case "TIMEOUT" -> Category.TIMEOUT;
                case "CONNECTION", "TARGET_NOT_ALLOWED" -> Category.UNREACHABLE;
                default -> Category.NOT_COMPLETED;
            };
        }
        if (f.httpStatus() == null) {
            return Category.OTHER;
        }
        int status = f.httpStatus();
        if (status >= 500) {
            return Category.SERVER_ERROR;
        }
        if (f.kind() == TestDefinition.Kind.AUTHENTICATION) {
            return Category.AUTHENTICATION_NOT_ENFORCED;
        }
        if (status == 401 || status == 403) {
            return Category.CREDENTIALS_REJECTED;
        }
        if (f.kind() == TestDefinition.Kind.NEGATIVE) {
            return Category.INVALID_REQUEST_ACCEPTED;
        }
        return switch (status) {
            case 404, 405, 410 -> Category.OPERATION_MISSING;
            case 400, 409, 415, 422 -> Category.REQUEST_REJECTED;
            default -> status < 300 && !"STATUS".equals(f.reason()) ? Category.RESPONSE_CHANGED : Category.OTHER;
        };
    }
}

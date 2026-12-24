package com.example.apiguardian.agent.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** Every tool the gateway knows. {@link #write} tools change something outside the platform. */
public enum ToolName {
    GET_ANALYSIS(false, 16_000),
    GET_FINDINGS(false, 256_000),
    GET_CONSUMER_IMPACT(false, 128_000),
    GET_EXPLANATIONS(false, 256_000),
    GET_EXPLANATION_CONTEXT(false, 256_000),
    EXPLAIN_RULE(false, 32_000),
    VALIDATE_OPENAPI(false, 32_000),
    SEARCH_DOCUMENTATION(false, 64_000),
    GENERATE_TEST_PLAN(false, 128_000),
    GET_PULL_REQUEST(false, 16_000),
    GET_CHECK_STATUS(false, 16_000),
    READ_FILE_AT_COMMIT(false, 200_000),
    REQUEST_PR_COMMENT_APPROVAL(false, 16_000),
    POST_PR_COMMENT(true, 16_000);

    private final boolean write;
    private final int maxOutputBytes;

    ToolName(boolean write, int maxOutputBytes) {
        this.write = write;
        this.maxOutputBytes = maxOutputBytes;
    }

    public boolean write() {
        return write;
    }

    public int maxOutputBytes() {
        return maxOutputBytes;
    }

    /** Wire name, e.g. {@code get_findings}. */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<ToolName> fromWire(String name) {
        return Arrays.stream(values()).filter(t -> t.wireName().equals(name)).findFirst();
    }
}

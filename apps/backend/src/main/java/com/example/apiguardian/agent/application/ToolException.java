package com.example.apiguardian.agent.application;

/** A tool call that cannot proceed. {@code denied}: refused by policy (recorded as DENIED), else FAILED. */
public class ToolException extends RuntimeException {

    private final String code;
    private final int httpStatus;
    private final boolean denied;
    private final String approvalStatus;

    public ToolException(String code, String message, int httpStatus, boolean denied) {
        this(code, message, httpStatus, denied, null);
    }

    public ToolException(String code, String message, int httpStatus, boolean denied, String approvalStatus) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
        this.denied = denied;
        this.approvalStatus = approvalStatus;
    }

    public static ToolException denied(String code, String message) {
        return new ToolException(code, message, 403, true);
    }

    public static ToolException invalid(String message) {
        return new ToolException("INVALID_ARGUMENTS", message, 400, true);
    }

    public static ToolException notFound(String message) {
        return new ToolException("NOT_FOUND", message, 404, false);
    }

    public String code() {
        return code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public boolean denied() {
        return denied;
    }

    public String approvalStatus() {
        return approvalStatus;
    }
}

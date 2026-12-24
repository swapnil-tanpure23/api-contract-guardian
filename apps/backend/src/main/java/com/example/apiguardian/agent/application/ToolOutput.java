package com.example.apiguardian.agent.application;

import java.util.UUID;

/** A tool's result plus the approval facts to record with it. */
public record ToolOutput(Object value, String approvalStatus, UUID approvalId) {

    public static ToolOutput of(Object value) {
        return new ToolOutput(value, "NOT_REQUIRED", null);
    }
}

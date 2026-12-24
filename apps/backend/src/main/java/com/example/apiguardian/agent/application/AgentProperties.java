package com.example.apiguardian.agent.application;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Agent workflows and the tool gateway (ADR 0010).
 *
 * @param enabled        accept and run workflows
 * @param internalToken  shared secret for {@code /internal/**} (AI service, MCP server); internal API is
 *                       disabled (503) while blank
 * @param toolTimeout    per tool call
 * @param runTimeout     per call to the AI service's workflow endpoint
 * @param readablePaths  globs the {@code read_file_at_commit} tool may read, besides registered specs
 */
@Validated
@ConfigurationProperties(prefix = "guardian.agents")
public record AgentProperties(
        boolean enabled,
        String internalToken,
        @NotNull Duration toolTimeout,
        @NotNull Duration runTimeout,
        @NotNull List<String> readablePaths,
        @Valid @NotNull Worker worker) {

    public record Worker(boolean enabled, @NotNull Duration pollInterval, @NotNull Duration lease,
                         @Min(1) @Max(10) int maxAttempts, @NotNull Duration retryBaseDelay) {
    }

    public boolean internalApiEnabled() {
        return internalToken != null && !internalToken.isBlank();
    }
}

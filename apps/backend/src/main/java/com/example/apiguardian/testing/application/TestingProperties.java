package com.example.apiguardian.testing.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Contract test runs (ADR 0011).
 *
 * @param enabled          accept runs; generating and exporting tests works regardless
 * @param runnerToken      secret of the test runner; its API is disabled (503) while blank
 * @param requireIsolation refuse runners that do not report a verified container
 * @param allowHttpTargets accept {@code http://} targets, for local development
 * @param lease            how long a runner may stay silent before its run is ended
 * @param queueTimeout     how long a run waits for a runner
 */
@Validated
@ConfigurationProperties(prefix = "guardian.testing")
public record TestingProperties(boolean enabled, String runnerToken, boolean requireIsolation,
                                boolean allowHttpTargets, @NotNull Duration runTimeout,
                                @NotNull Duration requestTimeout, @NotNull Duration lease,
                                @NotNull Duration queueTimeout, @NotNull Duration sweepInterval) {

    public boolean runnerApiEnabled() {
        return runnerToken != null && !runnerToken.isBlank();
    }
}

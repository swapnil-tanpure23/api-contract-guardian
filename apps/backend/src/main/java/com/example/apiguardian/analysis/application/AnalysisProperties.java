package com.example.apiguardian.analysis.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "guardian.analysis.worker")
public record AnalysisProperties(
        boolean enabled,
        @NotNull Duration pollInterval,
        @NotNull Duration lease,
        @Min(1) @Max(10) int maxAttempts,
        @NotNull Duration retryBaseDelay) {
}

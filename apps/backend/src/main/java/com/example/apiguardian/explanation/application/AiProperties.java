package com.example.apiguardian.explanation.application;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * AI stage configuration (ADR 0009).
 *
 * @param enabled        queue an AI explanation stage after each completed analysis
 * @param serviceUrl     base URL of the AI service
 * @param serviceToken   shared secret sent as {@code X-Internal-Token}; empty only for local use
 * @param embeddings     {@code hashing} (built in, default) or {@code ai-service}
 * @param embeddingModel the model the AI service is configured with, when {@code embeddings=ai-service}
 */
@Validated
@ConfigurationProperties(prefix = "guardian.ai")
public record AiProperties(
        boolean enabled,
        String serviceUrl,
        String serviceToken,
        @NotNull Duration timeout,
        @NotNull String embeddings,
        String embeddingModel,
        @Min(1) @Max(500) int maxRootCauses,
        @Min(1) @Max(100) int batchSize,
        @Valid @NotNull Worker worker) {

    public record Worker(boolean enabled, @NotNull Duration pollInterval, @NotNull Duration lease,
                         @Min(1) @Max(10) int maxAttempts, @NotNull Duration retryBaseDelay) {
    }

    public boolean useAiServiceEmbeddings() {
        return "ai-service".equalsIgnoreCase(embeddings);
    }
}

package com.example.apiguardian.specification.infrastructure.openapi;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Safety limits applied to every parsed specification. */
@Validated
@ConfigurationProperties(prefix = "guardian.parser")
public record ParserLimits(
        @Positive int maxDocumentChars,
        @Positive int maxSchemaDepth,
        @Positive int maxSchemaNodes) {

    public static ParserLimits defaults() {
        return new ParserLimits(5_000_000, 64, 200_000);
    }
}

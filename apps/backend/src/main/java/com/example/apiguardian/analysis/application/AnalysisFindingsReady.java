package com.example.apiguardian.analysis.application;

import java.util.UUID;

/**
 * Published inside the transaction that stores an analysis's deterministic findings. Follow-up stages
 * (the AI explanation stage) enqueue themselves atomically with the result they build on.
 */
public record AnalysisFindingsReady(UUID analysisId, UUID organizationId) {
}

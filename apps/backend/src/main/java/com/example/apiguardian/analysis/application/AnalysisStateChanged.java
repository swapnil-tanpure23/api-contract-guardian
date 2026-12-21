package com.example.apiguardian.analysis.application;

import java.util.UUID;

/**
 * Published synchronously, inside the transaction that changed the analysis state (completed,
 * failed, re-queued). Listeners that record follow-up work (e.g. a pending PR check publication)
 * therefore commit atomically with the state change: a transactional outbox without a broker.
 */
public record AnalysisStateChanged(UUID analysisId, UUID organizationId, String status) {
}

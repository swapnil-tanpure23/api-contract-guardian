package com.example.apiguardian.explanation.application;

import com.example.apiguardian.analysis.application.AnalysisFindingsReady;
import com.example.apiguardian.explanation.infrastructure.ExplanationQueue;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Queues the AI stage in the same transaction that stores the deterministic findings, so a completed
 * analysis is never left without its follow-up stage. Disabled: {@code ai_status} stays NOT_REQUESTED.
 */
@Component
public class AiStageListener {

    private final ExplanationQueue queue;
    private final AiProperties properties;

    public AiStageListener(ExplanationQueue queue, AiProperties properties) {
        this.queue = queue;
        this.properties = properties;
    }

    @EventListener
    public void on(AnalysisFindingsReady event) {
        if (properties.enabled()) {
            queue.enqueue(event.analysisId());
        }
    }
}

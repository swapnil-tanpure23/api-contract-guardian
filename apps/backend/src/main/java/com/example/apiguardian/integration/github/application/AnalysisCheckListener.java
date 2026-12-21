package com.example.apiguardian.integration.github.application;

import com.example.apiguardian.analysis.application.AnalysisStateChanged;
import com.example.apiguardian.integration.github.infrastructure.PullRequestCheckStore;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Outbox write: runs synchronously inside the transaction that changed the analysis, so the
 * "publish the PR check" intent commits (or rolls back) together with the state change.
 */
@Component
public class AnalysisCheckListener {

    private final PullRequestCheckStore checks;

    public AnalysisCheckListener(PullRequestCheckStore checks) {
        this.checks = checks;
    }

    @EventListener
    public void on(AnalysisStateChanged event) {
        checks.requestPublishForAnalysis(event.analysisId());
    }
}

package com.example.apiguardian.agent.domain;

import java.util.List;

/**
 * A structured test plan. Nothing here has been executed: every scenario is {@code PLANNED}
 * (spec §13.1: the planning agent does not claim tests were executed).
 *
 * @param findings fingerprints of the findings the scenario exercises; never empty
 * @param source   {@code BASELINE} (deterministic, from the rule) or {@code AGENT}
 */
public record TestPlan(String analysisId, String generator, List<Scenario> scenarios) {

    public record Scenario(String id, String title, String operation, String kind, String priority,
                           List<String> findings, List<String> steps, String expected, String status,
                           String source) {
    }
}

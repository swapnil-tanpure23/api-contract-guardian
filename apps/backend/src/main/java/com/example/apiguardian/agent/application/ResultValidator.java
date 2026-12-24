package com.example.apiguardian.agent.application;

import com.example.apiguardian.agent.domain.TestPlan;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore.Scope;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Validates what a workflow returns before it is stored (ADR 0010 §6). The baseline test plan is
 * always recomputed here and kept whole; agent scenarios are added only if they cite real findings
 * of this analysis and claim nothing was executed.
 */
@Component
public class ResultValidator {

    public static final int MAX_AGENT_SCENARIOS = 50;
    private static final Set<String> KINDS = Set.of("BACKWARD_COMPATIBLE_REQUEST", "CONSUMER_DESERIALIZATION",
            "OPERATION_AVAILABILITY", "CONTRACT_EXAMPLE", "NEGATIVE", "REGRESSION");
    private static final Set<String> PRIORITIES = Set.of("HIGH", "MEDIUM", "LOW");

    private final AgentTools tools;

    public ResultValidator(AgentTools tools) {
        this.tools = tools;
    }

    public Map<String, Object> validate(Scope run, Map<String, Object> raw) {
        Map<String, Object> in = raw == null ? Map.of() : raw;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", text(in.get("summary"), 4000));
        Set<String> fingerprints = tools.allFindings(run).stream().map(ContractFindingEntity::getFingerprint)
                .collect(Collectors.toSet());
        TestPlan baseline = tools.baselinePlan(run);
        List<TestPlan.Scenario> scenarios = new ArrayList<>(baseline.scenarios());
        int rejected = 0;
        int accepted = 0;
        for (Object o : scenarios(in.get("testPlan"))) {
            if (!(o instanceof Map<?, ?> m) || !"AGENT".equals(m.get("source"))) {
                continue; // baseline scenarios come from the backend, never from the agent
            }
            TestPlan.Scenario s = agentScenario(m, fingerprints, scenarios.size() + 1);
            if (s == null || accepted >= MAX_AGENT_SCENARIOS) {
                rejected++;
            } else {
                scenarios.add(s);
                accepted++;
            }
        }
        out.put("testPlan", new TestPlan(baseline.analysisId(), baseline.generator()
                + (accepted > 0 ? "+agent" : ""), scenarios));
        out.put("agentScenariosAccepted", accepted);
        out.put("agentScenariosRejected", rejected);
        if (in.get("comment") instanceof Map<?, ?> c) {
            Map<String, Object> comment = new LinkedHashMap<>();
            for (String key : List.of("status", "approvalId", "commentId", "payloadSha256")) {
                Object v = c.get(key);
                if (v instanceof String || v instanceof Number) {
                    comment.put(key, v instanceof String str ? text(str, 100) : v);
                }
            }
            out.put("comment", comment);
        }
        if (in.get("explanationsUsed") instanceof Number n) {
            out.put("explanationsUsed", n.intValue());
        }
        if (in.get("steps") instanceof List<?> steps) {
            out.put("steps", steps.stream().filter(String.class::isInstance).map(x -> text(x, 64)).limit(20)
                    .toList());
        }
        out.values().removeIf(java.util.Objects::isNull);
        return out;
    }

    private static List<?> scenarios(Object plan) {
        if (plan instanceof Map<?, ?> m && m.get("scenarios") instanceof List<?> list) {
            return list;
        }
        return List.of();
    }

    private static TestPlan.Scenario agentScenario(Map<?, ?> m, Set<String> fingerprints, int n) {
        if (!"PLANNED".equals(m.get("status")) || !(m.get("findings") instanceof List<?> f) || f.isEmpty()
                || f.size() > 50 || !f.stream().allMatch(x -> x instanceof String s && fingerprints.contains(s))
                || !(m.get("steps") instanceof List<?> steps) || steps.isEmpty() || steps.size() > 12
                || !steps.stream().allMatch(String.class::isInstance)) {
            return null;
        }
        String title = text(m.get("title"), 200);
        String expected = text(m.get("expected"), 1000);
        String kind = String.valueOf(m.get("kind"));
        String priority = String.valueOf(m.get("priority"));
        if (title == null || title.isBlank() || expected == null || !KINDS.contains(kind)
                || !PRIORITIES.contains(priority)) {
            return null;
        }
        return new TestPlan.Scenario("A" + n, title, text(m.get("operation"), 300), kind, priority,
                f.stream().map(String.class::cast).toList(),
                steps.stream().map(x -> text(x, 500)).toList(), expected, "PLANNED", "AGENT");
    }

    private static String text(Object value, int max) {
        if (!(value instanceof String s)) {
            return null;
        }
        String clean = s.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        return clean.length() <= max ? clean : clean.substring(0, max - 1) + "…";
    }
}

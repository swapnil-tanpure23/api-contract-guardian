package com.example.apiguardian.testing.application;

import com.example.apiguardian.agent.domain.Capability;
import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.Actor;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.application.ArtifactStore;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.testing.domain.FailureAnalyzer;
import com.example.apiguardian.testing.domain.RequestResolver;
import com.example.apiguardian.testing.domain.RequestResolver.Resolved;
import com.example.apiguardian.testing.domain.RunOutcome;
import com.example.apiguardian.testing.domain.TestDefinition;
import com.example.apiguardian.testing.domain.TestStatus;
import com.example.apiguardian.testing.infrastructure.TestStore;
import com.example.apiguardian.testing.infrastructure.TestStore.CaseResult;
import com.example.apiguardian.testing.infrastructure.TestStore.Run;
import com.example.apiguardian.testing.infrastructure.TestStore.Suite;
import com.example.apiguardian.testing.infrastructure.TestStore.Target;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Test runs (ADR 0011). The backend only queues, hands out and records them. Requests to the target
 * are made by the runner, and every status here comes from what the runner reported.
 */
@Service
public class TestRunService {

    private static final Logger log = LoggerFactory.getLogger(TestRunService.class);

    /** A run with its results and what the failures have in common. */
    public record Detail(Run run, List<CaseResult> results, List<FailureAnalyzer.Group> failureGroups) {
    }

    public record Started(Run run, boolean created) {
    }

    /** One request for the runner. {@code path} is appended to the job's base URL. */
    public record JobTest(String id, String method, String path, Map<String, String> headers, String contentType,
                          JsonNode body, boolean sendCredentials, TestDefinition.Expect expect) {
    }

    public record Job(UUID runId, String lease, String baseUrl, long leaseSeconds, long runTimeoutSeconds,
                      long requestTimeoutSeconds, List<JobTest> tests) {
    }

    private final TestStore store;
    private final TestSuiteService suites;
    private final ResultAssessor assessor;
    private final ArtifactStore artifacts;
    private final AuditLog audit;
    private final TestingProperties properties;
    private final ObjectMapper json;

    public TestRunService(TestStore store, TestSuiteService suites, ResultAssessor assessor, ArtifactStore artifacts,
                          AuditLog audit, TestingProperties properties, ObjectMapper json) {
        this.store = store;
        this.suites = suites;
        this.assessor = assessor;
        this.artifacts = artifacts;
        this.audit = audit;
        this.properties = properties;
        this.json = json;
    }

    public boolean enabled() {
        return properties.enabled();
    }

    // ------------------------------------------------------------------ user operations

    /**
     * Queues a run of a reviewed suite, or returns the one already active for the analysis.
     *
     * @param expectedSha256 the hash of the suite the caller reviewed
     */
    @Transactional
    public Started request(TenantId tenant, UUID suiteId, String expectedSha256, UUID targetId) {
        if (!properties.enabled()) {
            throw new ConflictException("TEST_RUNS_DISABLED", "Test runs are not enabled on this deployment");
        }
        Suite suite = suites.suite(tenant, suiteId);
        if (!suite.contentSha256().equals(expectedSha256)) {
            throw new ConflictException("SUITE_CHANGED", "These are not the tests that were reviewed");
        }
        AnalysisEntity analysis = suites.analysis(tenant, suite.analysisId());
        Target target = store.target(tenant.value(), targetId)
                .filter(t -> t.repositoryId().equals(analysis.getRepositoryId()))
                .orElseThrow(() -> new NotFoundException("Test target", targetId));
        Optional<Run> active = store.activeRun(tenant.value(), suite.analysisId());
        if (active.isPresent()) {
            return new Started(active.get(), false);
        }
        if (suite.testCount() == 0) {
            throw new ConflictException("NO_TESTS", "This suite contains no tests");
        }
        UUID id = UUID.randomUUID();
        store.insertRun(id, tenant.value(), suite, target, CurrentActor.get().label());
        List<TestDefinition> tests = suites.read(suite).tests();
        List<CaseResult> skipped = new ArrayList<>();
        for (int i = 0; i < tests.size(); i++) {
            Resolved r = RequestResolver.resolve(tests.get(i), target.allowMutations(), target.parameterValues());
            if (r.skipped()) {
                skipped.add(new CaseResult(tests.get(i).id(), i, null, TestStatus.SKIPPED, r.skipReason(),
                        r.skipMessage(), null, null, null, "[]", null));
            }
        }
        store.insertResults(id, skipped);
        audit.success(tenant, "test_run.requested", "test_run", id, Map.of("testSuiteId", suiteId.toString(),
                "suiteSha256", expectedSha256, "target", target.baseUrl(), "skipped", skipped.size()));
        if (skipped.size() == tests.size()) {
            finish(store.run(tenant.value(), id).orElseThrow(), null, "NOTHING_TO_RUN");
        }
        store.updateAnalysisStatus(suite.analysisId());
        return new Started(store.run(tenant.value(), id).orElseThrow(), true);
    }

    public List<Run> runs(TenantId tenant, UUID analysisId) {
        suites.analysis(tenant, analysisId);
        return store.runs(tenant.value(), analysisId);
    }

    public Detail get(TenantId tenant, UUID runId) {
        Run run = run(tenant, runId);
        List<CaseResult> results = store.results(runId);
        Map<String, TestDefinition> tests = definitions(run);
        return new Detail(run, results, FailureAnalyzer.analyze(results.stream().map(r -> {
            TestDefinition t = tests.get(r.testId());
            return new FailureAnalyzer.Failure(r.testId(), t.kind(), r.status(), r.httpStatus(), r.reason(),
                    t.findings());
        }).toList()));
    }

    /** The stored report of a finished run. */
    public byte[] report(TenantId tenant, UUID runId) {
        Run run = run(tenant, runId);
        if (run.reportUri() == null) {
            throw new ConflictException("NO_REPORT", "This run has no report");
        }
        return artifacts.get(run.reportUri()).orElseThrow(() -> new NotFoundException("Test report", runId));
    }

    @Transactional
    public Run cancel(TenantId tenant, UUID runId) {
        Run run = run(tenant, runId);
        if (!store.cancel(tenant.value(), runId)) {
            throw new ConflictException("TEST_RUN_NOT_ACTIVE", "The run has already finished");
        }
        store.updateAnalysisStatus(run.analysisId());
        audit.success(tenant, "test_run.cancelled", "test_run", runId, Map.of());
        return run(tenant, runId);
    }

    private Run run(TenantId tenant, UUID runId) {
        return store.run(tenant.value(), runId).orElseThrow(() -> new NotFoundException("Test run", runId));
    }

    // ------------------------------------------------------------------ runner operations

    /** Hands the next run to a runner. {@code isolation} is what the runner verified about itself. */
    @Transactional
    public Optional<Job> claim(String runnerId, String version, String isolation) {
        if (properties.requireIsolation() && !"container".equals(isolation)) {
            throw new ConflictException("RUNNER_NOT_ISOLATED", "This deployment requires an isolated test runner");
        }
        String lease = Capability.generate();
        Optional<Run> claimed = store.claim(Capability.sha256(lease), properties.lease(), runnerId, version,
                isolation);
        if (claimed.isEmpty()) {
            return Optional.empty();
        }
        Run run = claimed.get();
        store.updateAnalysisStatus(run.analysisId());
        Optional<Target> target = target(run);
        if (target.isEmpty()) {
            finish(run, null, "TARGET_DELETED");
            return Optional.empty();
        }
        Map<String, Integer> done = positions(store.results(run.id()));
        List<JobTest> tests = new ArrayList<>();
        for (TestDefinition t : definitions(run).values()) {
            if (!done.containsKey(t.id())) {
                Resolved r = resolve(t, target.get());
                TestDefinition.Request q = t.request();
                tests.add(new JobTest(t.id(), q.method(), r.pathAndQuery(), r.headers(), q.contentType(), q.body(),
                        q.sendCredentials(), t.expect()));
            }
        }
        return Optional.of(new Job(run.id(), lease, run.baseUrl(), properties.lease().toSeconds(),
                properties.runTimeout().toSeconds(), properties.requestTimeout().toSeconds(), tests));
    }

    /** False tells the runner to stop: the run was cancelled or ended. */
    public boolean heartbeat(UUID runId, String lease) {
        return store.heartbeat(runId, Capability.sha256(lease), properties.lease());
    }

    /** Records results once. Tests the runner left out are recorded as errors, not dropped. */
    @Transactional
    public void complete(UUID runId, String lease, List<ReportedResult> reported, Long durationMs) {
        Run run = store.lockForResults(runId, Capability.sha256(lease))
                .orElseThrow(() -> new ConflictException("LEASE_INVALID", "This run is not held by the caller"));
        Map<String, TestDefinition> tests = definitions(run);
        Map<String, Integer> done = positions(store.results(runId));
        Map<String, ReportedResult> byId = new HashMap<>();
        for (ReportedResult r : reported) {
            if (!tests.containsKey(r.id()) || done.containsKey(r.id()) || byId.put(r.id(), r) != null) {
                throw new IllegalArgumentException("Results name a test that was not handed out, or name one twice");
            }
        }
        Optional<Target> target = target(run);
        List<CaseResult> results = new ArrayList<>();
        int position = 0;
        for (TestDefinition t : tests.values()) {
            if (!done.containsKey(t.id())) {
                results.add(assessor.assess(t, position, requestLine(t, target), byId.get(t.id())));
            }
            position++;
        }
        store.insertResults(runId, results);
        finish(run, durationMs, null);
    }

    /** Ends runs whose runner went silent or that no runner picked up. They are never repeated. */
    @Scheduled(fixedDelayString = "${guardian.testing.sweep-interval}")
    @Transactional
    public void sweep() {
        for (Run run : store.overdue(properties.queueTimeout())) {
            boolean lost = "RUNNING".equals(run.status());
            log.warn("Test run {} ended: {}", run.id(), lost ? "runner lost" : "no runner");
            finish(run, null, lost ? "RUNNER_LOST" : "NO_RUNNER");
        }
    }

    /** Fills in what is missing as errors, computes the outcome from the stored rows and stores the report. */
    private void finish(Run run, Long durationMs, String errorCode) {
        List<CaseResult> results = new ArrayList<>(store.results(run.id()));
        Map<String, Integer> done = positions(results);
        Optional<Target> target = target(run);
        List<CaseResult> missing = new ArrayList<>();
        int position = 0;
        for (TestDefinition t : definitions(run).values()) {
            if (!done.containsKey(t.id())) {
                missing.add(ResultAssessor.error(t.id(), position, requestLine(t, target),
                        errorCode == null ? "NOT_REPORTED" : errorCode, message(errorCode)));
            }
            position++;
        }
        store.insertResults(run.id(), missing);
        results.addAll(missing);
        RunOutcome outcome = RunOutcome.of(results.stream().map(CaseResult::status).toList());
        store.finish(run.id(), outcome, durationMs, writeReport(run, outcome, errorCode), errorCode);
        store.updateAnalysisStatus(run.analysisId());
        audit.record(run.organizationId(), Actor.SYSTEM, "test_run.finished", "test_run", run.id(),
                AuditLog.Outcome.SUCCESS, Map.of("status", outcome.status(), "runnerId",
                        String.valueOf(run.runnerId())));
    }

    private static String message(String errorCode) {
        return switch (String.valueOf(errorCode)) {
            case "RUNNER_LOST" -> "The test runner stopped responding. The run was not repeated";
            case "NO_RUNNER" -> "No test runner picked up the run in time";
            case "TARGET_DELETED" -> "The target was deleted before the run started";
            default -> "The runner reported no result";
        };
    }

    private String writeReport(Run run, RunOutcome outcome, String errorCode) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testRunId", run.id());
        report.put("analysisId", run.analysisId());
        report.put("testSuiteId", run.testSuiteId());
        report.put("baseUrl", run.baseUrl());
        report.put("runnerId", run.runnerId());
        report.put("runnerVersion", run.runnerVersion());
        report.put("isolation", run.isolation());
        report.put("errorCode", errorCode);
        report.put("outcome", outcome);
        report.put("tests", definitions(run).values());
        report.put("results", store.results(run.id()));
        try {
            byte[] bytes = json.writeValueAsBytes(report);
            return artifacts.put(SpecificationService.sha256(bytes), bytes);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Optional<Target> target(Run run) {
        return run.targetId() == null ? Optional.empty() : store.target(run.organizationId(), run.targetId());
    }

    /** Tests in suite order, by ID. */
    private Map<String, TestDefinition> definitions(Run run) {
        Suite suite = store.suite(run.organizationId(), run.testSuiteId()).orElseThrow();
        return suites.read(suite).tests().stream().collect(Collectors.toMap(TestDefinition::id, Function.identity(),
                (a, b) -> a, LinkedHashMap::new));
    }

    private static Resolved resolve(TestDefinition t, Target target) {
        return RequestResolver.resolve(t, target.allowMutations(), target.parameterValues());
    }

    private static String requestLine(TestDefinition t, Optional<Target> target) {
        String line = t.request().method() + " " + target.map(x -> resolve(t, x).pathAndQuery())
                .orElse(t.request().path());
        return line.length() <= 2000 ? line : line.substring(0, 2000);
    }

    private static Map<String, Integer> positions(List<CaseResult> results) {
        return results.stream().collect(Collectors.toMap(CaseResult::testId, CaseResult::position));
    }
}

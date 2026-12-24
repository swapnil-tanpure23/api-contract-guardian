package com.example.apiguardian.agent.application;

import com.example.apiguardian.agent.domain.Capability;
import com.example.apiguardian.agent.domain.TestPlan;
import com.example.apiguardian.agent.domain.TestPlanGenerator;
import com.example.apiguardian.agent.domain.ToolName;
import com.example.apiguardian.agent.infrastructure.ApprovalStore;
import com.example.apiguardian.agent.infrastructure.ApprovalStore.Approval;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore.Scope;
import com.example.apiguardian.analysis.domain.rules.DeclarativeRule;
import com.example.apiguardian.analysis.domain.rules.RuleCatalog;
import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import com.example.apiguardian.analysis.infrastructure.ContractFindingJpaRepository;
import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.dependency.application.ImpactService;
import com.example.apiguardian.explanation.application.ExplanationService;
import com.example.apiguardian.explanation.infrastructure.ExplanationQueue;
import com.example.apiguardian.explanation.infrastructure.ExplanationStore;
import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubClient;
import com.example.apiguardian.integration.github.application.GitHubClient.RepoRef;
import com.example.apiguardian.knowledge.application.KnowledgeService;
import com.example.apiguardian.shared.tenant.Actor;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.domain.ContractParser;
import com.example.apiguardian.specification.domain.SpecificationValidationException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The tools behind the gateway (ADR 0010). Every handler receives the run's {@link Scope} and may
 * touch only the run's organization and analysis: there is no argument that names another one.
 */
@Component
public class AgentTools {

    public static final int MAX_FINDINGS = 200;
    public static final int MAX_FILE_CHARS = 150_000;
    private static final Set<String> DENIED_PATH_PARTS = Set.of(".env", ".git", ".ssh", "id_rsa", "id_ed25519",
            "credentials", "secret", "secrets", ".npmrc", ".pypirc", ".netrc");
    private static final List<String> DENIED_SUFFIXES = List.of(".pem", ".key", ".p12", ".pfx", ".jks", ".keystore");

    // ------------------------------------------------------------------ argument types (strict)

    public record NoArgs() {
    }

    public record FindingsArgs(@Size(max = 5) List<@Pattern(regexp =
            "BREAKING|POTENTIALLY_BREAKING|NON_BREAKING|INFORMATIONAL|UNKNOWN") String> compatibility,
                               @Min(1) @Max(MAX_FINDINGS) Integer limit, @Min(0) @Max(100_000) Integer offset) {
    }

    public record ExplanationContextArgs(@Min(1) @Max(20) Integer maxRootCauses) {
    }

    public record RuleArgs(@NotBlank @Pattern(regexp = "CG-[A-Z]{2,4}-[0-9]{3}") String ruleId) {
    }

    public record ValidateArgs(@NotBlank @Size(max = 1_000_000) String content) {
    }

    public record SearchArgs(@NotBlank @Size(max = 500) String query, @Min(1) @Max(10) Integer limit) {
    }

    public record ReadFileArgs(@NotBlank @Size(max = 512) String path,
                               @NotNull @Pattern(regexp = "BASE|HEAD") String side) {
    }

    public record CommentArgs(@NotBlank @Size(max = 60_000) String body) {
    }

    public record ApprovalIdArgs(@NotNull UUID approvalId) {
    }

    // ------------------------------------------------------------------ registry

    record Handler(Class<?> argsType, BiFunction<Scope, Object, ToolOutput> run) {
    }

    private final Map<ToolName, Handler> handlers = new EnumMap<>(ToolName.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AnalysisJpaRepository analyses;
    private final ContractFindingJpaRepository findings;
    private final ImpactService impact;
    private final ExplanationQueue explanationQueue;
    private final ExplanationStore explanationStore;
    private final ExplanationService explanationService;
    private final KnowledgeService knowledge;
    private final ContractParser parser;
    private final GitHubClient github;
    private final ApprovalStore approvals;
    private final WorkflowRunStore runs;
    private final AuditLog audit;
    private final List<PathMatcher> readable;
    private final TestPlanGenerator planGenerator = new TestPlanGenerator();

    public AgentTools(JdbcTemplate jdbc, ObjectMapper json, AnalysisJpaRepository analyses,
                      ContractFindingJpaRepository findings, ImpactService impact, ExplanationQueue explanationQueue,
                      ExplanationStore explanationStore, ExplanationService explanationService,
                      KnowledgeService knowledge, ContractParser parser, GitHubClient github, ApprovalStore approvals,
                      WorkflowRunStore runs, AuditLog audit, AgentProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.analyses = analyses;
        this.findings = findings;
        this.impact = impact;
        this.explanationQueue = explanationQueue;
        this.explanationStore = explanationStore;
        this.explanationService = explanationService;
        this.knowledge = knowledge;
        this.parser = parser;
        this.github = github;
        this.approvals = approvals;
        this.runs = runs;
        this.audit = audit;
        this.readable = properties.readablePaths().stream()
                .map(glob -> FileSystems.getDefault().getPathMatcher("glob:" + glob)).toList();

        register(ToolName.GET_ANALYSIS, NoArgs.class, (s, a) -> getAnalysis(s));
        register(ToolName.GET_FINDINGS, FindingsArgs.class, (s, a) -> getFindings(s, (FindingsArgs) a));
        register(ToolName.GET_CONSUMER_IMPACT, NoArgs.class, (s, a) -> getImpact(s));
        register(ToolName.GET_EXPLANATIONS, NoArgs.class, (s, a) -> getExplanations(s));
        register(ToolName.GET_EXPLANATION_CONTEXT, ExplanationContextArgs.class,
                (s, a) -> getExplanationContext(s, (ExplanationContextArgs) a));
        register(ToolName.EXPLAIN_RULE, RuleArgs.class, (s, a) -> explainRule((RuleArgs) a));
        register(ToolName.VALIDATE_OPENAPI, ValidateArgs.class, (s, a) -> validate((ValidateArgs) a));
        register(ToolName.SEARCH_DOCUMENTATION, SearchArgs.class, (s, a) -> search(s, (SearchArgs) a));
        register(ToolName.GENERATE_TEST_PLAN, NoArgs.class, (s, a) -> testPlan(s));
        register(ToolName.GET_PULL_REQUEST, NoArgs.class, (s, a) -> pullRequest(s));
        register(ToolName.GET_CHECK_STATUS, NoArgs.class, (s, a) -> checkStatus(s));
        register(ToolName.READ_FILE_AT_COMMIT, ReadFileArgs.class, (s, a) -> readFile(s, (ReadFileArgs) a));
        register(ToolName.REQUEST_PR_COMMENT_APPROVAL, CommentArgs.class,
                (s, a) -> requestCommentApproval(s, (CommentArgs) a));
        register(ToolName.POST_PR_COMMENT, ApprovalIdArgs.class, (s, a) -> postComment(s, (ApprovalIdArgs) a));
    }

    private void register(ToolName name, Class<?> argsType, BiFunction<Scope, Object, ToolOutput> run) {
        handlers.put(name, new Handler(argsType, run));
    }

    Handler handler(ToolName name) {
        return handlers.get(name);
    }

    // ------------------------------------------------------------------ contract tools

    private AnalysisEntity analysis(Scope s) {
        return analyses.findByIdAndOrganizationId(s.analysisId(), s.organizationId())
                .orElseThrow(() -> ToolException.notFound("The run's analysis no longer exists"));
    }

    private ToolOutput getAnalysis(Scope s) {
        AnalysisEntity a = analysis(s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("analysisId", a.getId());
        out.put("status", a.getStatus().name());
        out.put("repository", repositoryName(a.getRepositoryId()));
        out.put("specPath", jdbc.queryForObject("SELECT spec_path FROM api_specification WHERE id = ?", String.class,
                a.getSpecificationId()));
        out.put("pullRequestNumber", a.getPullRequestNumber());
        out.put("baseCommit", a.getBaseCommitSha());
        out.put("headCommit", a.getHeadCommitSha());
        out.put("summary", Map.of("breaking", a.getBreakingCount(), "potentiallyBreaking",
                a.getPotentiallyBreakingCount(), "nonBreaking", a.getNonBreakingCount(), "informational",
                a.getInformationalCount(), "unknown", a.getUnknownCount()));
        out.put("ruleSetVersion", a.getRuleSetVersion());
        out.put("aiStatus", explanationQueue.state(s.organizationId(), s.analysisId())
                .map(ExplanationQueue.State::status).orElse(null));
        return ToolOutput.of(out);
    }

    public List<ContractFindingEntity> allFindings(Scope s) {
        return findings.findByAnalysisIdAndOrganizationId(s.analysisId(), s.organizationId(),
                PageRequest.of(0, 5000, Sort.by("position"))).getContent();
    }

    private ToolOutput getFindings(Scope s, FindingsArgs args) {
        int limit = args.limit() == null ? 100 : args.limit();
        int offset = args.offset() == null ? 0 : args.offset();
        List<ContractFindingEntity> all = allFindings(s).stream()
                .filter(f -> args.compatibility() == null || args.compatibility().isEmpty()
                        || args.compatibility().contains(f.getCompatibility()))
                .toList();
        List<Map<String, Object>> items = all.stream().skip(offset).limit(limit).map(AgentTools::finding).toList();
        return ToolOutput.of(Map.of("total", all.size(), "offset", offset, "items", items));
    }

    static Map<String, Object> finding(ContractFindingEntity f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fingerprint", f.getFingerprint());
        m.put("ruleId", f.getRuleId());
        m.put("changeType", f.getChangeType());
        m.put("direction", f.getDirection());
        m.put("compatibility", f.getCompatibility());
        m.put("severity", f.getSeverity());
        m.put("title", f.getTitle());
        m.put("operation", f.getOperation());
        m.put("location", f.getLocation());
        m.put("basePointer", f.getBasePointer());
        m.put("headPointer", f.getHeadPointer());
        m.put("baseValue", f.getBaseValue());
        m.put("headValue", f.getHeadValue());
        m.put("rootCauseKey", f.getRootCauseKey());
        Map<String, Object> evidence = f.getEvidence() == null ? Map.of() : f.getEvidence();
        m.put("clientImpact", evidence.get("clientImpact"));
        m.put("remediation", evidence.get("remediation"));
        m.values().removeIf(java.util.Objects::isNull);
        return m;
    }

    private ToolOutput getImpact(Scope s) {
        ImpactService.Impact i = impact.forAnalysis(new TenantId(s.organizationId()), s.analysisId());
        List<Map<String, Object>> consumers = i.consumers().stream().limit(100).map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.consumer().name());
            m.put("serviceIdentifier", c.consumer().serviceIdentifier());
            m.put("confidence", c.confidence().name());
            m.put("matchedFindings", c.matchedFindings());
            m.put("breakingFindings", c.breakingFindings());
            return m;
        }).toList();
        return ToolOutput.of(Map.of("status", i.status().name(), "registeredConsumers", i.registeredConsumers(),
                "consumers", consumers, "transitiveConsumers", i.transitive().size(),
                "findingsWithoutKnownConsumers", i.findingsWithoutKnownConsumers().size()));
    }

    private ToolOutput getExplanations(Scope s) {
        String status = explanationQueue.state(s.organizationId(), s.analysisId())
                .map(ExplanationQueue.State::status).orElse("NOT_REQUESTED");
        Map<UUID, String> fingerprints = new HashMap<>();
        allFindings(s).forEach(f -> fingerprints.put(f.getId(), f.getFingerprint()));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ExplanationStore.Row r : explanationStore.forAnalysis(s.organizationId(), s.analysisId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fingerprint", fingerprints.get(r.findingId()));
            m.put("rootCauseKey", r.rootCauseKey());
            m.put("summary", r.summary());
            m.put("consumerImpact", r.consumerImpact());
            m.put("suggestedTests", r.suggestedTests());
            m.put("evidenceStatus", r.evidenceStatus());
            m.put("generatedBy", r.generatedBy());
            m.put("citations", r.citations());
            rows.add(m);
        }
        return ToolOutput.of(Map.of("aiStatus", status, "explanations", rows));
    }

    private ToolOutput getExplanationContext(Scope s, ExplanationContextArgs args) {
        int max = args.maxRootCauses() == null ? 10 : args.maxRootCauses();
        return ToolOutput.of(explanationService.contextRequest(s.organizationId(), s.analysisId(), max));
    }

    private ToolOutput explainRule(RuleArgs args) {
        List<Map<String, Object>> variants = RuleCatalog.builtIn().stream()
                .filter(r -> r instanceof DeclarativeRule d && d.ruleId().equals(args.ruleId()))
                .map(r -> {
                    DeclarativeRule d = (DeclarativeRule) r;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("changeType", d.changeType().name());
                    m.put("direction", d.direction() == null ? "ANY" : d.direction().name());
                    m.put("defaultCompatibility", d.compatibility().name());
                    m.put("title", d.title());
                    m.put("clientImpact", d.clientImpact());
                    m.put("assumptions", d.assumptions());
                    m.put("remediation", d.remediation());
                    return m;
                }).toList();
        if (variants.isEmpty()) {
            throw ToolException.notFound("Unknown rule " + args.ruleId());
        }
        return ToolOutput.of(Map.of("ruleId", args.ruleId(), "ruleSetVersion", RuleCatalog.VERSION,
                "documentation", "docs/architecture/compatibility-rules.md", "variants", variants));
    }

    private ToolOutput validate(ValidateArgs args) {
        try {
            ContractParser.ParsedContract parsed = parser.parse(args.content());
            return ToolOutput.of(Map.of("valid", true, "openApiVersion", parsed.openApiVersion(),
                    "operationCount", parsed.contract().operations().size(), "warnings", parsed.warnings()));
        } catch (SpecificationValidationException e) {
            return ToolOutput.of(Map.of("valid", false, "errors", e.issues().stream().limit(50).toList()));
        }
    }

    private ToolOutput search(Scope s, SearchArgs args) {
        int limit = args.limit() == null ? 5 : args.limit();
        List<Map<String, Object>> hits = knowledge.search(new TenantId(s.organizationId()), s.analysisId(),
                args.query(), limit).stream().map(h -> {
                    var c = h.chunk();
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("kind", c.kind().name());
                    m.put("documentTitle", c.source().documentTitle());
                    m.put("section", c.section());
                    m.put("path", c.source().documentTitle() == null ? c.source().sourcePath() : null);
                    m.put("pointer", c.pointer());
                    m.put("line", c.line());
                    m.put("commitSha", c.source().commitSha());
                    m.put("text", c.text().length() > 1500 ? c.text().substring(0, 1499) + "…" : c.text());
                    m.values().removeIf(java.util.Objects::isNull);
                    return m;
                }).toList();
        return ToolOutput.of(Map.of("hits", hits));
    }

    private ToolOutput testPlan(Scope s) {
        return ToolOutput.of(baselinePlan(s));
    }

    /** The deterministic baseline plan for the run's analysis. */
    public TestPlan baselinePlan(Scope s) {
        List<TestPlanGenerator.FindingInput> inputs = allFindings(s).stream()
                .map(f -> new TestPlanGenerator.FindingInput(f.getFingerprint(), f.getRootCauseKey(), f.getRuleId(),
                        f.getCompatibility(), f.getDirection(), f.getChangeType(), f.getTitle(), f.getOperation(),
                        f.getLocation(), f.getBaseValue(), f.getHeadValue(),
                        f.getEvidence() == null ? null : (String) f.getEvidence().get("remediation")))
                .toList();
        return planGenerator.generate(s.analysisId().toString(), inputs);
    }

    // ------------------------------------------------------------------ GitHub read tools

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PullRequestRow(String repository, String installationId, int number, String baseSha, String headSha,
                          String specPath, String conclusion, String title, boolean published, String errorCode,
                          boolean deadLettered) {
    }

    private Optional<PullRequestRow> pullRequestRow(Scope s) {
        return jdbc.query("""
                SELECT r.owner || '/' || r.name, r.installation_id, p.pull_request_number, p.base_sha, p.head_sha,
                       sp.spec_path, p.conclusion, p.title, p.published_seq >= p.publish_requested_seq, p.error_code,
                       p.dead_lettered_at IS NOT NULL
                  FROM pull_request_check p
                  JOIN code_repository r ON r.id = p.repository_id
                  JOIN api_specification sp ON sp.id = p.specification_id
                 WHERE p.organization_id = ? AND p.analysis_id = ?
                 ORDER BY p.created_at DESC LIMIT 1
                """, (rs, i) -> new PullRequestRow(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9),
                rs.getString(10), rs.getBoolean(11)), s.organizationId(), s.analysisId()).stream().findFirst();
    }

    private ToolOutput pullRequest(Scope s) {
        Optional<PullRequestRow> pr = pullRequestRow(s);
        if (pr.isEmpty()) {
            return ToolOutput.of(Map.of("pullRequest", Map.of()));
        }
        PullRequestRow p = pr.get();
        return ToolOutput.of(Map.of("pullRequest", Map.of("repository", p.repository(), "number", p.number(),
                "baseSha", p.baseSha(), "headSha", p.headSha(), "specPath", p.specPath())));
    }

    private ToolOutput checkStatus(Scope s) {
        Optional<PullRequestRow> pr = pullRequestRow(s);
        if (pr.isEmpty()) {
            return ToolOutput.of(Map.of("check", Map.of()));
        }
        PullRequestRow p = pr.get();
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("conclusion", p.conclusion());
        check.put("title", p.title());
        check.put("publication", p.deadLettered() ? "DEAD_LETTERED" : p.published() ? "PUBLISHED" : "PENDING");
        check.put("errorCode", p.errorCode());
        check.values().removeIf(java.util.Objects::isNull);
        return ToolOutput.of(Map.of("check", check));
    }

    private ToolOutput readFile(Scope s, ReadFileArgs args) {
        String path = normalizePath(args.path());
        AnalysisEntity a = analysis(s);
        String commit = "BASE".equals(args.side()) ? a.getBaseCommitSha() : a.getHeadCommitSha();
        if (commit == null || !commit.matches("[0-9a-f]{7,64}")) {
            throw new ToolException("NO_COMMIT", "This analysis has no " + args.side().toLowerCase(Locale.ROOT)
                    + " commit to read from", 409, false);
        }
        List<String> specPaths = jdbc.queryForList("SELECT spec_path FROM api_specification WHERE repository_id = ?",
                String.class, a.getRepositoryId());
        if (!specPaths.contains(path) && readable.stream().noneMatch(m -> m.matches(Path.of(path)))) {
            throw ToolException.denied("PATH_NOT_ALLOWED", "Path is outside the readable allowlist");
        }
        Map<String, Object> repo = jdbc.queryForMap("SELECT owner, name, installation_id FROM code_repository "
                + "WHERE id = ? AND organization_id = ?", a.getRepositoryId(), s.organizationId());
        RepoRef ref = new RepoRef((String) repo.get("installation_id"), (String) repo.get("owner"),
                (String) repo.get("name"));
        Optional<String> content;
        try {
            content = github.readFile(ref, path, commit);
        } catch (GitHubApiException e) {
            throw new ToolException(e.code(), "The file could not be read from the code host", 502, false);
        }
        if (content.isEmpty()) {
            throw ToolException.notFound("No file at that path and commit");
        }
        if (content.get().length() > MAX_FILE_CHARS) {
            throw new ToolException("OUTPUT_TOO_LARGE", "File exceeds " + MAX_FILE_CHARS + " characters", 413, false);
        }
        return ToolOutput.of(Map.of("path", path, "commitSha", commit, "content", content.get()));
    }

    static String normalizePath(String raw) {
        String p = raw.strip().replace('\\', '/');
        if (p.startsWith("/") || p.contains("..") || p.contains("//") || !p.matches("[\\w./@+ -]+")) {
            throw ToolException.invalid("Path must be relative to the repository root");
        }
        String lower = p.toLowerCase(Locale.ROOT);
        for (String segment : lower.split("/")) {
            String stem = segment.lastIndexOf('.') > 0 ? segment.substring(0, segment.lastIndexOf('.')) : segment;
            if (DENIED_PATH_PARTS.contains(segment) || DENIED_PATH_PARTS.contains(stem) || segment.startsWith(".env")) {
                throw ToolException.denied("PATH_NOT_ALLOWED", "Path looks like a secret and is never readable");
            }
        }
        if (DENIED_SUFFIXES.stream().anyMatch(lower::endsWith)) {
            throw ToolException.denied("PATH_NOT_ALLOWED", "Path looks like a key file and is never readable");
        }
        return p;
    }

    // ------------------------------------------------------------------ write tools (approval-gated)

    private ToolOutput requestCommentApproval(Scope s, CommentArgs args) {
        WorkflowRunStore.Run run = runs.find(s.organizationId(), s.runId()).orElseThrow();
        if (!run.publishComment()) {
            throw ToolException.denied("PUBLISH_NOT_REQUESTED", "This run was not started with publishing enabled");
        }
        PullRequestRow pr = pullRequestRow(s).orElseThrow(() -> new ToolException("NO_PULL_REQUEST",
                "This analysis is not attached to a pull request", 409, false));
        String scope = writeJson(Map.of("repository", pr.repository(), "pullRequestNumber", pr.number(),
                "headSha", pr.headSha()));
        String body = args.body();
        ApprovalStore.Requested requested = approvals.requestOnce(s.organizationId(), s.runId(), s.analysisId(),
                "POST_PR_COMMENT", scope, body, Capability.sha256(body));
        Approval approval = requested.approval();
        if (requested.created()) {
            audit.record(s.organizationId(), workflowActor(s), "approval.requested",
                    "approval_request", approval.id(), AuditLog.Outcome.SUCCESS,
                    Map.of("action", "POST_PR_COMMENT", "payloadSha256", approval.payloadSha256()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("approvalId", approval.id());
        out.put("status", approval.status());
        out.put("payloadSha256", approval.payloadSha256());
        // A replayed step may produce different text; the stored payload is what will be posted.
        out.put("payloadMatchesRequest", approval.payloadSha256().equals(Capability.sha256(body)));
        return new ToolOutput(out, approval.status(), approval.id());
    }

    private ToolOutput postComment(Scope s, ApprovalIdArgs args) {
        Approval approval = approvals.find(s.organizationId(), args.approvalId())
                .filter(a -> a.workflowRunId().equals(s.runId()) && "POST_PR_COMMENT".equals(a.action()))
                .orElseThrow(() -> new ToolException("APPROVAL_MISSING",
                        "No approval for this action belongs to this run", 403, true, "MISSING"));
        switch (approval.status()) {
            case "EXECUTED" -> {
                return new ToolOutput(Map.of("status", "EXECUTED", "alreadyExecuted", true,
                        "result", readJson(approval.executionResult())), "EXECUTED", approval.id());
            }
            case "PENDING" -> throw new ToolException("APPROVAL_PENDING", "Waiting for a human decision", 409, true,
                    "PENDING");
            case "REJECTED", "EXPIRED" -> throw new ToolException("APPROVAL_REJECTED", "The action was not approved",
                    403, true, "REJECTED");
            case "EXECUTING" -> throw new ToolException("EXECUTION_IN_DOUBT", "A previous attempt may have posted "
                    + "this comment; it will not be posted again automatically", 409, false, "APPROVED");
            default -> {
                // APPROVED
            }
        }
        Map<String, Object> scope = readJson(approval.scope());
        String repository = (String) scope.get("repository");
        int number = ((Number) scope.get("pullRequestNumber")).intValue();
        Map<String, Object> repo = jdbc.queryForMap("""
                SELECT owner, name, installation_id FROM code_repository
                 WHERE organization_id = ? AND owner || '/' || name = ?
                   AND id = (SELECT repository_id FROM analysis WHERE id = ?)
                """, s.organizationId(), repository, s.analysisId());
        // Everything that can fail locally is done: from here on, a failure may mean "posted".
        if (!approvals.claimForExecution(approval.id())) {
            throw new ToolException("EXECUTION_IN_DOUBT", "Another attempt claimed this approval", 409, false,
                    "APPROVED");
        }
        long commentId;
        try {
            commentId = github.createIssueComment(new RepoRef((String) repo.get("installation_id"),
                    (String) repo.get("owner"), (String) repo.get("name")), number, approval.payload());
        } catch (GitHubApiException e) {
            if (!!e.permanent()) {
                approvals.releaseClaim(approval.id());
            }
            // A retryable failure (timeout) may still have created the comment: leave it EXECUTING (in doubt).
            throw new ToolException(!e.permanent() ? "EXECUTION_IN_DOUBT" : "GITHUB_REJECTED",
                    "The code host did not confirm the comment", 502, false, "APPROVED");
        }
        Map<String, Object> result = Map.of("commentId", commentId, "repository", repository,
                "pullRequestNumber", number);
        approvals.markExecuted(approval.id(), writeJson(result));
        audit.record(s.organizationId(), workflowActor(s), "approval.executed",
                "approval_request", approval.id(), AuditLog.Outcome.SUCCESS,
                Map.of("action", "POST_PR_COMMENT", "commentId", commentId, "payloadSha256", approval.payloadSha256()));
        return new ToolOutput(Map.of("status", "EXECUTED", "alreadyExecuted", false, "result", result), "EXECUTED",
                approval.id());
    }

    // ------------------------------------------------------------------ helpers

    static Actor workflowActor(Scope s) {
        return new Actor(Actor.Type.SYSTEM, null, "workflow:" + s.runId());
    }

    private String repositoryName(UUID repositoryId) {
        return jdbc.queryForObject("SELECT owner || '/' || name FROM code_repository WHERE id = ?", String.class,
                repositoryId);
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJson(String text) {
        try {
            return text == null ? Map.of() : json.readValue(text, Map.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}

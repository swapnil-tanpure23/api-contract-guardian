package com.example.apiguardian.explanation.application;

import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import com.example.apiguardian.analysis.infrastructure.ContractFindingJpaRepository;
import com.example.apiguardian.explanation.application.AiServiceClient.Citation;
import com.example.apiguardian.explanation.application.AiServiceClient.ContextItem;
import com.example.apiguardian.explanation.application.AiServiceClient.ContextSource;
import com.example.apiguardian.explanation.application.AiServiceClient.Explanation;
import com.example.apiguardian.explanation.application.AiServiceClient.ExplanationRequest;
import com.example.apiguardian.explanation.application.AiServiceClient.ExplanationResponse;
import com.example.apiguardian.explanation.application.AiServiceClient.FindingInput;
import com.example.apiguardian.explanation.infrastructure.ExplanationStore;
import com.example.apiguardian.knowledge.application.KnowledgeIndexer;
import com.example.apiguardian.knowledge.application.KnowledgeRetriever;
import com.example.apiguardian.knowledge.application.KnowledgeRetriever.Hit;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.StoredChunk;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryJpaRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Generates grounded explanations for one analysis (ADR 0009). Reads the deterministic findings,
 * retrieves evidence for one representative finding per root cause (worst first), asks the AI service
 * in bounded batches, and stores the result. It never modifies findings or the analysis outcome.
 */
@Service
public class ExplanationService {

    static final int CHUNKS_PER_FINDING = 4;
    static final int CHUNKS_PER_REQUEST = 40;
    static final int CHUNK_CHARS = 1500;
    static final int MAX_FINDINGS_READ = 5000;
    private static final Logger log = LoggerFactory.getLogger(ExplanationService.class);
    private static final List<String> COMPATIBILITY_ORDER = List.of("BREAKING", "POTENTIALLY_BREAKING", "UNKNOWN",
            "NON_BREAKING", "INFORMATIONAL");
    private static final List<String> SEVERITY_ORDER = List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO");

    /** Outcome for the AI stage: COMPLETED when every batch came from the model, FALLBACK otherwise. */
    public record Outcome(String status, String provider, String model, String promptVersion, int explained,
                          int grounded, int unsupportedCitations) {
    }

    private final AnalysisJpaRepository analyses;
    private final ContractFindingJpaRepository findings;
    private final CodeRepositoryJpaRepository repositories;
    private final KnowledgeIndexer indexer;
    private final KnowledgeRetriever retriever;
    private final AiServiceClient client;
    private final ExplanationStore store;
    private final AiProperties properties;
    private final TransactionTemplate tx;

    public ExplanationService(AnalysisJpaRepository analyses, ContractFindingJpaRepository findings,
                              CodeRepositoryJpaRepository repositories, KnowledgeIndexer indexer,
                              KnowledgeRetriever retriever, AiServiceClient client, ExplanationStore store,
                              AiProperties properties, TransactionTemplate tx) {
        this.analyses = analyses;
        this.findings = findings;
        this.repositories = repositories;
        this.indexer = indexer;
        this.retriever = retriever;
        this.client = client;
        this.store = store;
        this.properties = properties;
        this.tx = tx;
    }

    public Outcome explain(UUID organizationId, UUID analysisId) {
        AnalysisEntity analysis = analyses.findByIdAndOrganizationId(analysisId, organizationId)
                .orElseThrow(() -> new IllegalStateException("Analysis " + analysisId + " not found"));
        List<ContractFindingEntity> representatives = representatives(organizationId, analysisId);
        if (representatives.isEmpty()) {
            tx.executeWithoutResult(s -> store.replace(organizationId, analysisId, List.of()));
            return new Outcome("COMPLETED", null, null, null, 0, 0, 0);
        }

        indexer.indexSnapshot(organizationId, analysis.getBaseSnapshotId());
        indexer.indexSnapshot(organizationId, analysis.getHeadSnapshotId());
        KnowledgeRetriever.Scope scope = retriever.scope(organizationId, analysis.getRepositoryId(),
                analysis.getBaseSnapshotId(), analysis.getHeadSnapshotId());
        String repository = repositories.findById(analysis.getRepositoryId())
                .map(r -> r.getOwner() + "/" + r.getName()).orElse(null);

        Map<String, ContractFindingEntity> byFingerprint = new HashMap<>();
        List<ExplanationStore.Row> rows = new ArrayList<>();
        boolean allModel = true;
        String provider = null;
        String model = null;
        String promptVersion = null;
        int unsupported = 0;
        for (int from = 0; from < representatives.size(); from += properties.batchSize()) {
            List<ContractFindingEntity> batch = representatives.subList(from,
                    Math.min(representatives.size(), from + properties.batchSize()));
            ExplanationRequest request = request(analysis, repository, batch, scope);
            batch.forEach(f -> byFingerprint.put(f.getFingerprint(), f));
            ExplanationResponse response = client.explain(request);
            allModel &= "COMPLETED".equals(response.status());
            provider = response.provider();
            model = response.model();
            promptVersion = response.promptVersion();
            unsupported += response.unsupportedCitations();
            for (Explanation e : response.explanations()) {
                ContractFindingEntity finding = byFingerprint.get(e.fingerprint());
                if (finding != null) {
                    rows.add(row(finding, e));
                }
            }
        }
        List<ExplanationStore.Row> expanded = shareWithRootCause(organizationId, analysisId, rows);
        tx.executeWithoutResult(s -> store.replace(organizationId, analysisId, expanded));
        int grounded = (int) rows.stream().filter(r -> "GROUNDED".equals(r.evidenceStatus())).count();
        log.info("explained analysis rootCauses={} grounded={} unsupportedCitations={} chunksInScope={}",
                rows.size(), grounded, unsupported, scope.size());
        return new Outcome(allModel ? "COMPLETED" : "FALLBACK", provider, model, promptVersion, rows.size(), grounded,
                unsupported);
    }

    /**
     * The grounded request the AI stage would send for the worst {@code maxRootCauses} root causes:
     * findings plus their linked, tenant-scoped context. Used by agent workflows (ADR 0010).
     */
    public ExplanationRequest contextRequest(UUID organizationId, UUID analysisId, int maxRootCauses) {
        AnalysisEntity analysis = analyses.findByIdAndOrganizationId(analysisId, organizationId)
                .orElseThrow(() -> new IllegalStateException("Analysis " + analysisId + " not found"));
        List<ContractFindingEntity> representatives = representatives(organizationId, analysisId).stream()
                .limit(maxRootCauses).toList();
        if (representatives.isEmpty()) {
            return new ExplanationRequest(analysisId.toString(), null, null, List.of(), List.of());
        }
        indexer.indexSnapshot(organizationId, analysis.getBaseSnapshotId());
        indexer.indexSnapshot(organizationId, analysis.getHeadSnapshotId());
        KnowledgeRetriever.Scope scope = retriever.scope(organizationId, analysis.getRepositoryId(),
                analysis.getBaseSnapshotId(), analysis.getHeadSnapshotId());
        String repository = repositories.findById(analysis.getRepositoryId())
                .map(r -> r.getOwner() + "/" + r.getName()).orElse(null);
        return request(analysis, repository, representatives, scope);
    }

    /** One finding per root cause, worst first, at most {@code maxRootCauses}. */
    List<ContractFindingEntity> representatives(UUID organizationId, UUID analysisId) {
        List<ContractFindingEntity> all = findings.findByAnalysisIdAndOrganizationId(analysisId, organizationId,
                PageRequest.of(0, MAX_FINDINGS_READ, Sort.by("position"))).getContent();
        Map<String, ContractFindingEntity> first = new LinkedHashMap<>();
        all.stream()
                .sorted(Comparator.comparingInt((ContractFindingEntity f) -> rank(COMPATIBILITY_ORDER, f.getCompatibility()))
                        .thenComparingInt(f -> rank(SEVERITY_ORDER, f.getSeverity()))
                        .thenComparingInt(ContractFindingEntity::getPosition))
                .forEach(f -> first.putIfAbsent(f.getRootCauseKey(), f));
        return first.values().stream().limit(properties.maxRootCauses()).toList();
    }

    ExplanationRequest request(AnalysisEntity analysis, String repository, List<ContractFindingEntity> batch,
                               KnowledgeRetriever.Scope scope) {
        Map<UUID, String> contextIds = new LinkedHashMap<>();
        List<ContextItem> context = new ArrayList<>();
        List<FindingInput> inputs = new ArrayList<>();
        for (ContractFindingEntity f : batch) {
            List<Hit> hits = retriever.retrieve(scope, new KnowledgeRetriever.Query(queryText(f), f.getOperation(),
                    f.getBasePointer(), f.getHeadPointer()), CHUNKS_PER_FINDING);
            List<String> ids = new ArrayList<>();
            for (Hit hit : hits) {
                // Vector similarity alone (the hashing embedder especially) is too weak to cite as evidence:
                // a linked chunk must match the finding's location or share its terms.
                if (hit.structuralRank() == null && hit.keywordRank() == null) {
                    continue;
                }
                StoredChunk c = hit.chunk();
                String id = contextIds.get(c.id());
                if (id == null && context.size() < CHUNKS_PER_REQUEST) {
                    id = "C" + (context.size() + 1);
                    contextIds.put(c.id(), id);
                    context.add(new ContextItem(id, c.kind().name(), clip(c.text(), CHUNK_CHARS), source(c, repository)));
                }
                if (id != null) {
                    ids.add(id);
                }
            }
            inputs.add(input(f, ids));
        }
        String head = analysis.getHeadCommitSha();
        return new ExplanationRequest(analysis.getId().toString(), clip(repository, 200),
                head != null && head.matches("[0-9a-f]{7,40}") ? head : null, inputs, context);
    }

    private static String queryText(ContractFindingEntity f) {
        return String.join(" ", java.util.stream.Stream.of(f.getTitle(), f.getLocation(), f.getHeadPointer(),
                f.getBasePointer(), f.getDescription()).filter(Objects::nonNull).toList());
    }

    private static ContextSource source(StoredChunk c, String repository) {
        boolean document = "DOCUMENT".equals(c.source().sourceType());
        return new ContextSource(document ? null : clip(repository, 200), c.source().commitSha(),
                document ? null : clip(c.source().sourcePath(), 512), clip(c.pointer(), 1000), c.line(),
                document ? clip(c.source().documentTitle(), 300) : null, clip(c.section(), 300));
    }

    private static FindingInput input(ContractFindingEntity f, List<String> contextIds) {
        Map<String, Object> evidence = f.getEvidence() == null ? Map.of() : f.getEvidence();
        return new FindingInput(f.getFingerprint(), clip(f.getRuleId(), 32), f.getCompatibility(), clip(f.getSeverity(), 16),
                clip(f.getTitle(), 200), clip(f.getDescription(), 2000), clip(f.getOperation(), 300),
                clip(f.getLocation(), 500), clip(f.getBasePointer(), 500), clip(f.getHeadPointer(), 500),
                clip(f.getBaseValue(), 500), clip(f.getHeadValue(), 500), clip(text(evidence.get("clientImpact")), 1000),
                clip(text(evidence.get("remediation")), 1000), contextIds);
    }

    private static ExplanationStore.Row row(ContractFindingEntity f, Explanation e) {
        List<Map<String, Object>> citations = new ArrayList<>();
        for (Citation c : e.citations() == null ? List.<Citation>of() : e.citations()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", c.kind());
            m.put("id", c.id());
            putIfPresent(m, "ruleId", c.ruleId());
            putIfPresent(m, "pointer", c.pointer());
            if (c.source() != null) {
                Map<String, Object> s = new LinkedHashMap<>();
                putIfPresent(s, "repository", c.source().repository());
                putIfPresent(s, "commitSha", c.source().commitSha());
                putIfPresent(s, "path", c.source().path());
                putIfPresent(s, "pointer", c.source().pointer());
                putIfPresent(s, "line", c.source().line());
                putIfPresent(s, "documentTitle", c.source().documentTitle());
                putIfPresent(s, "section", c.source().section());
                m.put("source", s);
            }
            citations.add(m);
        }
        String evidenceStatus = "GROUNDED".equals(e.evidenceStatus()) ? "GROUNDED" : "INSUFFICIENT";
        String generatedBy = "TEMPLATE".equals(e.generatedBy()) ? "TEMPLATE" : "MODEL";
        return new ExplanationStore.Row(f.getId(), f.getRootCauseKey(), e.summary(), e.consumerImpact(),
                e.suggestedTests() == null ? List.of() : e.suggestedTests().stream().limit(5).toList(),
                evidenceStatus, citations, generatedBy, null);
    }

    /** Findings sharing a root cause with an explained finding receive the same explanation. */
    private List<ExplanationStore.Row> shareWithRootCause(UUID org, UUID analysisId, List<ExplanationStore.Row> rows) {
        Map<String, ExplanationStore.Row> byRoot = new HashMap<>();
        rows.forEach(r -> byRoot.put(r.rootCauseKey(), r));
        List<ExplanationStore.Row> out = new ArrayList<>();
        for (ContractFindingEntity f : findings.findByAnalysisIdAndOrganizationId(analysisId, org,
                PageRequest.of(0, MAX_FINDINGS_READ, Sort.by("position"))).getContent()) {
            ExplanationStore.Row r = byRoot.get(f.getRootCauseKey());
            if (r != null) {
                out.add(new ExplanationStore.Row(f.getId(), r.rootCauseKey(), r.summary(), r.consumerImpact(),
                        r.suggestedTests(), r.evidenceStatus(), r.citations(), r.generatedBy(), null));
            }
        }
        return out;
    }

    private static void putIfPresent(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value);
        }
    }

    private static String text(Object o) {
        return o == null ? null : o.toString();
    }

    private static int rank(List<String> order, String value) {
        int i = order.indexOf(value);
        return i < 0 ? order.size() : i;
    }

    static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}

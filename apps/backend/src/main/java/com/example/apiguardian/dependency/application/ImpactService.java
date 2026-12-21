package com.example.apiguardian.dependency.application;

import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import com.example.apiguardian.analysis.infrastructure.ContractFindingJpaRepository;
import com.example.apiguardian.dependency.domain.Confidence;
import com.example.apiguardian.dependency.domain.Dependency;
import com.example.apiguardian.dependency.domain.FindingRef;
import com.example.apiguardian.dependency.domain.ImpactMatcher;
import com.example.apiguardian.dependency.infrastructure.ConsumerStore;
import com.example.apiguardian.dependency.infrastructure.ConsumerStore.ConsumerRow;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Computes which registered consumers a contract analysis affects, with the evidence for each.
 * Deterministic: every listed consumer traces to a dependency record. See ADR 0008.
 */
@Service
public class ImpactService {

    /** Compatibility classes that can affect a consumer; non-breaking and informational ones cannot. */
    static final Set<String> RELEVANT = Set.of("BREAKING", "POTENTIALLY_BREAKING", "UNKNOWN");
    static final int MAX_FINDINGS = 5_000;
    static final int MAX_TRANSITIVE_DEPTH = 3;
    static final int MAX_MATCHES_PER_CONSUMER = 200;

    public enum Status {
        /** The analysis has not completed; impact cannot be assessed yet. */
        NOT_READY,
        /** No consumer has registered a dependency on this API: impact is unknown. */
        NO_CONSUMERS_REGISTERED,
        /** No finding can affect a consumer (only non-breaking or informational changes). */
        NO_RELEVANT_FINDINGS,
        /** Consumers are registered, but none of their known usage is touched. */
        NO_KNOWN_IMPACT,
        IMPACT_FOUND
    }

    public record DependencyEvidence(UUID id, String scope, String uses, String verification, String source,
                                     String evidenceReference, Instant lastObservedAt, String lastObservedRevision) {
        static DependencyEvidence of(Dependency d) {
            return new DependencyEvidence(d.id(), d.scope().name(), d.describe(), d.verification().name(),
                    d.source().name(), d.evidenceReference(), d.lastObservedAt(), d.lastObservedRevision());
        }
    }

    public record FindingSummary(UUID findingId, String ruleId, String compatibility, String title, String operation,
                                 String location) {
        static FindingSummary of(FindingRef f) {
            return new FindingSummary(f.id(), f.ruleId(), f.compatibility(), f.title(), f.operation(), f.location());
        }
    }

    public record MatchedFinding(FindingSummary finding, Confidence confidence, String reason,
                                 DependencyEvidence dependency) {
    }

    public record ConsumerRef(UUID consumerId, String name, String serviceIdentifier) {
        static ConsumerRef of(ConsumerRow c) {
            return new ConsumerRef(c.id(), c.name(), c.serviceIdentifier());
        }
    }

    /** A directly affected consumer; {@code findings} is capped, {@code matchedFindings} is the full count. */
    public record AffectedConsumer(ConsumerRef consumer, Confidence confidence, int matchedFindings,
                                   int breakingFindings, List<MatchedFinding> findings) {
    }

    /**
     * Reached through {@code path}: each hop is a consumer whose own API the next one depends on.
     * {@code via} is the dependency of the last hop on the previous consumer's API.
     */
    public record TransitiveConsumer(ConsumerRef consumer, List<ConsumerRef> path, DependencyEvidence via,
                                     Confidence confidence) {
        TransitiveConsumer(ConsumerRef consumer, List<ConsumerRef> path, DependencyEvidence via) {
            this(consumer, path, via, Confidence.TRANSITIVE);
        }
    }

    public record Impact(UUID analysisId, UUID specificationId, Status status, int registeredConsumers,
                         int relevantFindings, boolean findingsTruncated, List<AffectedConsumer> consumers,
                         List<TransitiveConsumer> transitive, List<FindingSummary> findingsWithoutKnownConsumers) {

        public long count(Confidence confidence) {
            return consumers.stream().filter(c -> c.confidence() == confidence).count();
        }
    }

    private final AnalysisJpaRepository analyses;
    private final ContractFindingJpaRepository findings;
    private final ConsumerStore store;

    public ImpactService(AnalysisJpaRepository analyses, ContractFindingJpaRepository findings, ConsumerStore store) {
        this.analyses = analyses;
        this.findings = findings;
        this.store = store;
    }

    /**
     * Read-only. {@code noRollbackFor}: when the PR check publisher calls this inside its own
     * read transaction and catches a failure, the outer transaction must not be poisoned.
     */
    @Transactional(readOnly = true, noRollbackFor = RuntimeException.class)
    public Impact forAnalysis(TenantId tenant, UUID analysisId) {
        AnalysisEntity analysis = analyses.findByIdAndOrganizationId(analysisId, tenant.value())
                .orElseThrow(() -> new NotFoundException("Analysis", analysisId));
        UUID org = tenant.value();
        UUID specificationId = analysis.getSpecificationId();
        List<Dependency> direct = store.dependenciesOn(org, List.of(specificationId));
        int registered = (int) direct.stream().map(Dependency::consumerId).distinct().count();

        if (analysis.getStatus() != AnalysisEntity.Status.COMPLETED
                && analysis.getStatus() != AnalysisEntity.Status.PARTIALLY_COMPLETED) {
            return new Impact(analysisId, specificationId, Status.NOT_READY, registered, 0, false, List.of(),
                    List.of(), List.of());
        }

        List<FindingRef> relevant = new ArrayList<>();
        var page = findings.findByAnalysisIdAndOrganizationIdAndCompatibilityIn(analysisId, org, RELEVANT,
                PageRequest.of(0, MAX_FINDINGS, Sort.by("position")));
        page.forEach(f -> relevant.add(ref(f)));
        boolean truncated = page.getTotalElements() > relevant.size();

        if (relevant.isEmpty()) {
            return new Impact(analysisId, specificationId, Status.NO_RELEVANT_FINDINGS, registered, 0, false,
                    List.of(), List.of(), List.of());
        }
        List<FindingSummary> unknown = relevant.stream().map(FindingSummary::of).toList();
        if (direct.isEmpty()) {
            return new Impact(analysisId, specificationId, Status.NO_CONSUMERS_REGISTERED, 0, relevant.size(),
                    truncated, List.of(), List.of(), unknown);
        }

        // Direct impact: every (finding, dependency) pair the matcher accepts.
        Map<UUID, List<MatchedFinding>> byConsumer = new LinkedHashMap<>();
        Set<UUID> matchedFindings = new LinkedHashSet<>();
        for (FindingRef f : relevant) {
            Map<UUID, MatchedFinding> best = new LinkedHashMap<>();
            for (Dependency d : direct) {
                Optional<ImpactMatcher.Match> m = ImpactMatcher.match(d, f);
                if (m.isEmpty()) {
                    continue;
                }
                MatchedFinding candidate = new MatchedFinding(FindingSummary.of(f), m.get().confidence(),
                        m.get().reason(), DependencyEvidence.of(d));
                best.merge(d.consumerId(), candidate,
                        (a, b) -> b.confidence().ordinal() < a.confidence().ordinal() ? b : a);
            }
            if (!best.isEmpty()) {
                matchedFindings.add(f.id());
            }
            best.forEach((consumer, match) -> byConsumer.computeIfAbsent(consumer, k -> new ArrayList<>()).add(match));
        }

        Map<UUID, ConsumerRow> consumers = new HashMap<>(store.consumersById(org,
                direct.stream().map(Dependency::consumerId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(ConsumerRow::id, Function.identity())));
        List<AffectedConsumer> affected = new ArrayList<>();
        byConsumer.forEach((consumerId, matches) -> {
            Confidence confidence = matches.stream().map(MatchedFinding::confidence)
                    .min(Comparator.naturalOrder()).orElseThrow();
            int breaking = (int) matches.stream().filter(m -> "BREAKING".equals(m.finding().compatibility())).count();
            List<MatchedFinding> sorted = matches.stream()
                    .sorted(Comparator.comparing(MatchedFinding::confidence)).limit(MAX_MATCHES_PER_CONSUMER).toList();
            affected.add(new AffectedConsumer(ConsumerRef.of(consumers.get(consumerId)), confidence, matches.size(),
                    breaking, sorted));
        });
        affected.sort(Comparator.comparing(AffectedConsumer::confidence)
                .thenComparing(a -> -a.breakingFindings())
                .thenComparing(a -> a.consumer().name().toLowerCase(java.util.Locale.ROOT)));

        List<TransitiveConsumer> transitive = transitive(org, affected, consumers);
        List<FindingSummary> withoutConsumers = relevant.stream().filter(f -> !matchedFindings.contains(f.id()))
                .map(FindingSummary::of).toList();
        return new Impact(analysisId, specificationId, affected.isEmpty() ? Status.NO_KNOWN_IMPACT : Status.IMPACT_FOUND,
                registered, relevant.size(), truncated, affected, transitive, withoutConsumers);
    }

    /**
     * Breadth-first walk from the directly affected consumers that own a registered repository to
     * the consumers of that repository's APIs. Cycles and consumers already listed are skipped.
     */
    private List<TransitiveConsumer> transitive(UUID org, List<AffectedConsumer> affected,
                                                Map<UUID, ConsumerRow> known) {
        record Hop(ConsumerRow consumer, List<ConsumerRef> path) {
        }
        Set<UUID> seen = new LinkedHashSet<>();
        affected.forEach(a -> seen.add(a.consumer().consumerId()));
        Deque<Hop> queue = new ArrayDeque<>();
        for (AffectedConsumer a : affected) {
            ConsumerRow row = known.get(a.consumer().consumerId());
            queue.add(new Hop(row, List.of(ConsumerRef.of(row))));
        }
        List<TransitiveConsumer> result = new ArrayList<>();
        while (!queue.isEmpty()) {
            Hop hop = queue.poll();
            if (hop.consumer().repositoryId() == null || hop.path().size() > MAX_TRANSITIVE_DEPTH) {
                continue;
            }
            List<UUID> apis = store.specificationsOfRepository(org, hop.consumer().repositoryId());
            List<Dependency> next = store.dependenciesOn(org, apis);
            Map<UUID, Dependency> firstByConsumer = new LinkedHashMap<>();
            next.stream().sorted(Comparator.comparing(Dependency::verification))
                    .forEach(d -> firstByConsumer.putIfAbsent(d.consumerId(), d));
            firstByConsumer.keySet().removeIf(seen::contains);
            if (firstByConsumer.isEmpty()) {
                continue;
            }
            for (ConsumerRow row : store.consumersById(org, firstByConsumer.keySet())) {
                seen.add(row.id());
                List<ConsumerRef> path = new ArrayList<>(hop.path());
                result.add(new TransitiveConsumer(ConsumerRef.of(row), List.copyOf(path),
                        DependencyEvidence.of(firstByConsumer.get(row.id()))));
                path.add(ConsumerRef.of(row));
                queue.add(new Hop(row, path));
            }
        }
        return result;
    }

    private static FindingRef ref(ContractFindingEntity f) {
        return new FindingRef(f.getId(), f.getRuleId(), f.getCompatibility(), f.getTitle(), f.getDirection(),
                f.getOperation(), f.getLocation(), f.getBasePointer(), f.getHeadPointer());
    }
}

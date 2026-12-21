package com.example.apiguardian.knowledge.application;

import com.example.apiguardian.dependency.domain.FindingRef;
import com.example.apiguardian.knowledge.domain.RankFusion;
import com.example.apiguardian.knowledge.domain.Tokenizer;
import com.example.apiguardian.knowledge.domain.Vectors;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.StoredChunk;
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
import org.springframework.stereotype.Service;

/**
 * Hybrid retrieval for one analysis (ADR 0009): structural matches on JSON Pointer and operation
 * identity, PostgreSQL full-text ranking, and vector similarity, fused with weighted reciprocal-rank
 * fusion. The candidate set is filtered by tenant, snapshots and repository before anything is ranked.
 */
@Service
public class KnowledgeRetriever {

    public static final int LIST_DEPTH = 20;
    static final double STRUCTURAL_WEIGHT = 3.0;
    private static final Logger log = LoggerFactory.getLogger(KnowledgeRetriever.class);

    /** What a finding (or a free-text question) asks about. Pointers belong to the base / head snapshot. */
    public record Query(String text, String operation, String basePointer, String headPointer) {
    }

    /** Ranks are 1-based positions in each signal's list; null when the signal did not return the chunk. */
    public record Hit(StoredChunk chunk, double score, Integer structuralRank, Integer keywordRank,
                      Integer vectorRank) {
    }

    /** Candidates for one analysis, loaded once and reused for each of its findings. */
    public static final class Scope {
        private final UUID organizationId;
        private final UUID repositoryId;
        private final UUID baseSnapshotId;
        private final UUID headSnapshotId;
        private final List<StoredChunk> chunks;
        private final Map<UUID, StoredChunk> canonical = new HashMap<>();

        Scope(UUID organizationId, UUID repositoryId, UUID baseSnapshotId, UUID headSnapshotId,
              List<StoredChunk> chunks) {
            this.organizationId = organizationId;
            this.repositoryId = repositoryId;
            this.baseSnapshotId = baseSnapshotId;
            this.headSnapshotId = headSnapshotId;
            this.chunks = chunks;
            // Unchanged entities appear in both snapshots: rank them once, as the head's copy (listed first).
            Map<String, StoredChunk> first = new HashMap<>();
            for (StoredChunk c : chunks) {
                canonical.put(c.id(), first.computeIfAbsent(c.contentSha256() + "|" + c.kind(), k -> c));
            }
        }

        public int size() {
            return chunks.size();
        }

        List<UUID> snapshotIds() {
            return headSnapshotId.equals(baseSnapshotId) ? List.of(headSnapshotId)
                    : List.of(headSnapshotId, baseSnapshotId);
        }
    }

    private final KnowledgeStore store;
    private final Embedder embedder;

    public KnowledgeRetriever(KnowledgeStore store, Embedder embedder) {
        this.store = store;
        this.embedder = embedder;
    }

    public Scope scope(UUID org, UUID repositoryId, UUID baseSnapshotId, UUID headSnapshotId) {
        List<UUID> ids = headSnapshotId.equals(baseSnapshotId) ? List.of(headSnapshotId)
                : List.of(headSnapshotId, baseSnapshotId);
        return new Scope(org, repositoryId, baseSnapshotId, headSnapshotId,
                store.candidates(org, ids, repositoryId, KnowledgeIndexer.INDEX_VERSION, embedder.model()));
    }

    public List<Hit> retrieve(Scope scope, Query query, int limit) {
        if (scope.chunks.isEmpty()) {
            return List.of();
        }
        List<StoredChunk> structural = canonical(scope, structural(scope, query));
        List<StoredChunk> keyword = canonical(scope, keyword(scope, query));
        List<StoredChunk> vector = canonical(scope, vector(scope, query));
        List<RankFusion.Ranked<StoredChunk>> fused = RankFusion.fuse(List.of(structural, keyword, vector),
                List.of(STRUCTURAL_WEIGHT, 1.0, 1.0));
        List<Hit> hits = new ArrayList<>();
        java.util.Set<String> entities = new java.util.HashSet<>();
        for (RankFusion.Ranked<StoredChunk> r : fused) {
            if (hits.size() == limit) {
                break;
            }
            // The base and head versions of one entity are one piece of evidence: keep the better-ranked one.
            if (!entities.add(entity(r.item()))) {
                continue;
            }
            hits.add(new Hit(r.item(), r.score(), rank(structural, r.item()), rank(keyword, r.item()),
                    rank(vector, r.item())));
        }
        return hits;
    }

    /** Exact matches: chunks containing the finding's pointers, then the finding's operation. Head side first. */
    List<StoredChunk> structural(Scope scope, Query query) {
        List<StoredChunk> out = new ArrayList<>();
        addPointerMatches(out, scope, query.headPointer(), scope.headSnapshotId);
        addPointerMatches(out, scope, query.basePointer(), scope.baseSnapshotId);
        String operationKey = FindingRef.parseOperation(query.operation()).map(Object::toString).orElse(null);
        if (operationKey != null) {
            // The operation as it is now; its base version only when the operation no longer exists.
            for (UUID snapshot : scope.snapshotIds()) {
                List<StoredChunk> matches = scope.chunks.stream()
                        .filter(c -> snapshot.equals(c.source().snapshotId()) && operationKey.equals(c.operationKey()))
                        .toList();
                if (!matches.isEmpty()) {
                    out.addAll(matches);
                    break;
                }
            }
        }
        return out.stream().distinct().toList();
    }

    private static void addPointerMatches(List<StoredChunk> out, Scope scope, String pointer, UUID snapshot) {
        if (pointer == null || pointer.isBlank()) {
            return;
        }
        // Deepest containing entity first; for a split schema, the part that mentions the property.
        String leaf = Tokenizer.normalizedText(pointer.substring(pointer.lastIndexOf('/') + 1));
        scope.chunks.stream()
                .filter(c -> snapshot.equals(c.source().snapshotId()) && c.pointer() != null
                        && (pointer.equals(c.pointer()) || pointer.startsWith(c.pointer() + "/")))
                .sorted(Comparator.comparingInt((StoredChunk c) -> -c.pointer().length())
                        .thenComparing(c -> leaf.isEmpty() || !(" " + c.searchText() + " ").contains(" " + leaf + " ")))
                .limit(2)
                .forEach(out::add);
    }

    private List<StoredChunk> keyword(Scope scope, Query query) {
        List<String> tokens = Tokenizer.tokens(String.join(" ", nonNull(query.text(), query.operation())));
        List<UUID> ids = store.keyword(scope.organizationId, scope.snapshotIds(), scope.repositoryId,
                KnowledgeIndexer.INDEX_VERSION, embedder.model(), tokens, LIST_DEPTH);
        Map<UUID, StoredChunk> byId = new LinkedHashMap<>();
        scope.chunks.forEach(c -> byId.put(c.id(), c));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    private List<StoredChunk> vector(Scope scope, Query query) {
        float[] q;
        try {
            q = embedder.embed(List.of(String.join(" ", nonNull(query.text(), query.operation())))).getFirst();
        } catch (RuntimeException e) {
            // Structural and keyword retrieval still work; the vector signal is simply absent.
            log.warn("query embedding failed; retrieving without the vector signal: {}", e.getMessage());
            return List.of();
        }
        return scope.chunks.stream()
                .map(c -> Map.entry(c, Vectors.cosine(q, c.embedding())))
                .filter(e -> e.getValue() > 0.05)
                .sorted(Comparator.comparingDouble((Map.Entry<StoredChunk, Double> e) -> -e.getValue()))
                .limit(LIST_DEPTH)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** Identity of the described entity across snapshots: a schema part or operation, or a document section. */
    private static String entity(StoredChunk c) {
        return "SNAPSHOT".equals(c.source().sourceType()) ? "S|" + c.chunkKey() : "D|" + c.source().documentId() + "|"
                + c.chunkKey();
    }

    private static List<StoredChunk> canonical(Scope scope, List<StoredChunk> list) {
        return list.stream().map(c -> scope.canonical.getOrDefault(c.id(), c)).distinct().toList();
    }

    private static Integer rank(List<StoredChunk> list, StoredChunk chunk) {
        int i = list.indexOf(chunk);
        return i < 0 ? null : i + 1;
    }

    private static List<String> nonNull(String... values) {
        List<String> out = new ArrayList<>();
        for (String v : values) {
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }
}

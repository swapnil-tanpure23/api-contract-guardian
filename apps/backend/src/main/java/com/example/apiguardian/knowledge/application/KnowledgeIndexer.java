package com.example.apiguardian.knowledge.application;

import com.example.apiguardian.knowledge.domain.Chunk;
import com.example.apiguardian.knowledge.domain.MarkdownChunker;
import com.example.apiguardian.knowledge.domain.SpecChunker;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.ChunkSource;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.NewChunk;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryEntity;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryJpaRepository;
import com.example.apiguardian.specification.application.ArtifactStore;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.specification.domain.SourceLocator;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationEntity;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationJpaRepository;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotEntity;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotJpaRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Builds the knowledge index (ADR 0009). Idempotent: a snapshot is indexed once per index version and
 * embedding model; identical chunk content reuses its stored vector, so only changed entities are embedded.
 * Embedding happens outside the database transaction; chunks and the index state commit together.
 */
@Service
public class KnowledgeIndexer {

    public static final String INDEX_VERSION = "kidx-1";
    private static final Logger log = LoggerFactory.getLogger(KnowledgeIndexer.class);

    public record IndexResult(int chunks, int reusedVectors, boolean alreadyIndexed) {
    }

    private final KnowledgeStore store;
    private final Embedder embedder;
    private final SpecificationSnapshotJpaRepository snapshots;
    private final ApiSpecificationJpaRepository specifications;
    private final CodeRepositoryJpaRepository repositories;
    private final ArtifactStore artifacts;
    private final SourceLocator sourceLocator;
    private final SpecChunker specChunker;
    private final MarkdownChunker markdownChunker = new MarkdownChunker();
    private final TransactionTemplate tx;

    public KnowledgeIndexer(KnowledgeStore store, Embedder embedder, SpecificationSnapshotJpaRepository snapshots,
                            ApiSpecificationJpaRepository specifications, CodeRepositoryJpaRepository repositories,
                            ArtifactStore artifacts, SourceLocator sourceLocator, SpecChunker specChunker,
                            TransactionTemplate tx) {
        this.store = store;
        this.embedder = embedder;
        this.snapshots = snapshots;
        this.specifications = specifications;
        this.repositories = repositories;
        this.artifacts = artifacts;
        this.sourceLocator = sourceLocator;
        this.specChunker = specChunker;
        this.tx = tx;
    }

    public String model() {
        return embedder.model();
    }

    public IndexResult indexSnapshot(UUID org, UUID snapshotId) {
        if (store.isIndexed(snapshotId, INDEX_VERSION, embedder.model())) {
            return new IndexResult(0, 0, true);
        }
        SpecificationSnapshotEntity snapshot = snapshots.findByIdAndOrganizationId(snapshotId, org)
                .orElseThrow(() -> new IllegalStateException("Snapshot " + snapshotId + " not found"));
        ApiSpecificationEntity spec = specifications.findById(snapshot.getSpecificationId()).orElseThrow();
        CodeRepositoryEntity repo = repositories.findById(spec.getRepositoryId()).orElseThrow();
        byte[] bytes = artifacts.get(snapshot.getStorageUri())
                .filter(b -> SpecificationService.sha256(b).equals(snapshot.getContentHash()))
                .orElseThrow(() -> new IllegalStateException("Artifact for snapshot " + snapshotId
                        + " is missing or fails its integrity check"));
        String text = new String(bytes, StandardCharsets.UTF_8);
        List<Chunk> chunks = unique(specChunker.chunk(text, sourceLocator.index(text)));
        ChunkSource source = new ChunkSource("SNAPSHOT", snapshotId, null, repo.getId(), spec.getId(),
                snapshot.getCommitSha(), spec.getSpecPath(), null);
        Prepared prepared = prepare(org, chunks, source, snapshot.getOpenApiVersion());
        try {
            tx.executeWithoutResult(s -> {
                store.insertChunks(org, INDEX_VERSION, embedder.model(), prepared.rows());
                store.markIndexed(org, snapshotId, INDEX_VERSION, embedder.model(), prepared.rows().size(),
                        prepared.reused());
            });
        } catch (DuplicateKeyException e) {
            log.info("snapshot {} was indexed concurrently", snapshotId);
            return new IndexResult(0, 0, true);
        }
        log.info("indexed snapshot {} chunks={} reusedVectors={}", snapshotId, prepared.rows().size(),
                prepared.reused());
        return new IndexResult(prepared.rows().size(), prepared.reused(), false);
    }

    /** (Re)builds a document's chunks; called on upload and on reindex. */
    public int indexDocument(UUID org, UUID documentId, UUID repositoryId, String title, String markdown) {
        List<Chunk> chunks = unique(markdownChunker.chunk(title, markdown));
        ChunkSource source = new ChunkSource("DOCUMENT", null, documentId, repositoryId, null, null, title, title);
        Prepared prepared = prepare(org, chunks, source, null);
        tx.executeWithoutResult(s -> {
            store.deleteDocumentChunks(org, documentId);
            store.insertChunks(org, INDEX_VERSION, embedder.model(), prepared.rows());
        });
        return prepared.rows().size();
    }

    private record Prepared(List<NewChunk> rows, int reused) {
    }

    private Prepared prepare(UUID org, List<Chunk> chunks, ChunkSource source, String openApiVersion) {
        Map<Chunk, String> hashes = new LinkedHashMap<>();
        chunks.forEach(c -> hashes.put(c, SpecificationService.sha256(c.text().getBytes(StandardCharsets.UTF_8))));
        Map<String, float[]> reusable = store.reusableEmbeddings(org, embedder.model(), new HashSet<>(hashes.values()));
        List<Chunk> missing = chunks.stream().filter(c -> !reusable.containsKey(hashes.get(c))).toList();
        List<float[]> computed = missing.isEmpty() ? List.of() : embedder.embed(missing.stream().map(Chunk::text).toList());
        Map<String, float[]> vectors = new LinkedHashMap<>(reusable);
        for (int i = 0; i < missing.size(); i++) {
            vectors.put(hashes.get(missing.get(i)), computed.get(i));
        }
        List<NewChunk> rows = new ArrayList<>(chunks.size());
        for (Chunk c : chunks) {
            rows.add(new NewChunk(c, source, openApiVersion, hashes.get(c), vectors.get(hashes.get(c))));
        }
        return new Prepared(rows, chunks.size() - missing.size());
    }

    /** Chunk keys must be unique per source; repeated headings get a numeric suffix. */
    private static List<Chunk> unique(List<Chunk> chunks) {
        Set<String> seen = new HashSet<>();
        List<Chunk> out = new ArrayList<>(chunks.size());
        for (Chunk c : chunks) {
            String key = c.key();
            for (int n = 2; !seen.add(key); n++) {
                key = c.key() + " (" + n + ")";
            }
            out.add(key.equals(c.key()) ? c : new Chunk(c.kind(), key, c.pointer(), c.httpMethod(), c.operationPath(),
                    c.operationKey(), c.operationId(), c.schemaName(), c.section(), c.line(), c.text()));
        }
        return out;
    }
}

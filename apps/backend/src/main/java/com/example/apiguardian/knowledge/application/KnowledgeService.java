package com.example.apiguardian.knowledge.application;

import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.DocumentContent;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.DocumentRow;
import com.example.apiguardian.repository.application.RepositoryService;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.application.SpecificationService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Knowledge documents and index maintenance for one tenant. */
@Service
public class KnowledgeService {

    public enum DocumentKind { POLICY, MIGRATION_GUIDE, ARCHITECTURE }

    public record ReindexResult(int deletedChunks, int documents, int documentChunks) {
    }

    private final KnowledgeStore store;
    private final KnowledgeIndexer indexer;
    private final KnowledgeRetriever retriever;
    private final RepositoryService repositories;
    private final AnalysisJpaRepository analyses;

    public KnowledgeService(KnowledgeStore store, KnowledgeIndexer indexer, KnowledgeRetriever retriever,
                            RepositoryService repositories, AnalysisJpaRepository analyses) {
        this.store = store;
        this.indexer = indexer;
        this.retriever = retriever;
        this.repositories = repositories;
        this.analyses = analyses;
    }

    public DocumentRow create(TenantId tenant, UUID repositoryId, DocumentKind kind, String title, String content,
                              String createdBy) {
        if (repositoryId != null) {
            repositories.get(tenant, repositoryId);
        }
        UUID id = UUID.randomUUID();
        String sha = SpecificationService.sha256(content.getBytes(StandardCharsets.UTF_8));
        store.insertDocument(tenant.value(), id, repositoryId, kind.name(), title.strip(), content, sha, createdBy);
        indexer.indexDocument(tenant.value(), id, repositoryId, title.strip(), content);
        return store.documents(tenant.value()).stream().filter(d -> d.id().equals(id)).findFirst().orElseThrow();
    }

    public List<DocumentRow> list(TenantId tenant) {
        return store.documents(tenant.value());
    }

    public DocumentContent get(TenantId tenant, UUID id) {
        return store.document(tenant.value(), id).orElseThrow(() -> new NotFoundException("Knowledge document", id));
    }

    public void delete(TenantId tenant, UUID id) {
        if (!store.deleteDocument(tenant.value(), id)) {
            throw new NotFoundException("Knowledge document", id);
        }
    }

    /** Drops the tenant's index. Documents are rebuilt now; specification snapshots on next use. */
    public ReindexResult reindex(TenantId tenant) {
        int deleted = store.deleteIndex(tenant.value());
        List<DocumentContent> documents = store.allDocuments(tenant.value());
        int chunks = 0;
        for (DocumentContent d : documents) {
            chunks += indexer.indexDocument(tenant.value(), d.id(), d.repositoryId(), d.title(), d.content());
        }
        return new ReindexResult(deleted, documents.size(), chunks);
    }

    /** Debug view of retrieval for an analysis: what the AI stage would see for a question. */
    public List<KnowledgeRetriever.Hit> search(TenantId tenant, UUID analysisId, String text, int limit) {
        AnalysisEntity analysis = analyses.findByIdAndOrganizationId(analysisId, tenant.value())
                .orElseThrow(() -> new NotFoundException("Analysis", analysisId));
        if (analysis.getBaseSnapshotId() == null || analysis.getHeadSnapshotId() == null) {
            return List.of();
        }
        indexer.indexSnapshot(tenant.value(), analysis.getBaseSnapshotId());
        indexer.indexSnapshot(tenant.value(), analysis.getHeadSnapshotId());
        KnowledgeRetriever.Scope scope = retriever.scope(tenant.value(), analysis.getRepositoryId(),
                analysis.getBaseSnapshotId(), analysis.getHeadSnapshotId());
        return retriever.retrieve(scope, new KnowledgeRetriever.Query(text, null, null, null), limit);
    }
}

package com.example.apiguardian.knowledge.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.knowledge.application.KnowledgeRetriever;
import com.example.apiguardian.knowledge.application.KnowledgeService;
import com.example.apiguardian.knowledge.application.KnowledgeService.DocumentKind;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.DocumentRow;
import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Knowledge documents (policies, migration guides) and the retrieval index (ADR 0009). */
@RestController
@Validated
public class KnowledgeController {

    public record CreateDocumentRequest(@NotNull DocumentKind kind, @NotBlank @Size(max = 300) String title,
                                        @NotBlank @Size(max = 200_000) String content, UUID repositoryId) {
    }

    public record DocumentContentResponse(UUID id, UUID repositoryId, String title, String content) {
    }

    public record SearchHit(String kind, String title, String pointer, String section, Integer line,
                            String commitSha, String text, double score, Integer structuralRank,
                            Integer keywordRank, Integer vectorRank) {
        static SearchHit of(KnowledgeRetriever.Hit h) {
            var c = h.chunk();
            String title = c.source().documentTitle() != null ? c.source().documentTitle()
                    : c.httpMethod() != null ? c.httpMethod() + " " + c.operationPath() : "schema " + c.schemaName();
            return new SearchHit(c.kind().name(), title, c.pointer(), c.section(), c.line(), c.source().commitSha(),
                    c.text().length() > 600 ? c.text().substring(0, 599) + "…" : c.text(), h.score(),
                    h.structuralRank(), h.keywordRank(), h.vectorRank());
        }
    }

    private final KnowledgeService service;
    private final AuditLog audit;

    public KnowledgeController(KnowledgeService service, AuditLog audit) {
        this.service = service;
        this.audit = audit;
    }

    @GetMapping("/api/v1/knowledge/documents")
    public List<DocumentRow> list(TenantId tenant) {
        return service.list(tenant);
    }

    @GetMapping("/api/v1/knowledge/documents/{documentId}")
    public DocumentContentResponse get(TenantId tenant, @PathVariable UUID documentId) {
        var d = service.get(tenant, documentId);
        return new DocumentContentResponse(d.id(), d.repositoryId(), d.title(), d.content());
    }

    @PostMapping("/api/v1/knowledge/documents")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<DocumentRow> create(TenantId tenant, @Valid @RequestBody CreateDocumentRequest body) {
        DocumentRow created = service.create(tenant, body.repositoryId(), body.kind(), body.title(), body.content(),
                CurrentActor.get().label());
        audit.success(tenant, "knowledge.document_created", "knowledge_document", created.id(),
                Map.of("kind", created.kind(), "sha256", created.contentSha256(), "chunks", created.chunkCount()));
        return ResponseEntity.created(URI.create("/api/v1/knowledge/documents/" + created.id())).body(created);
    }

    @DeleteMapping("/api/v1/knowledge/documents/{documentId}")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<Void> delete(TenantId tenant, @PathVariable UUID documentId) {
        service.delete(tenant, documentId);
        audit.success(tenant, "knowledge.document_deleted", "knowledge_document", documentId, Map.of());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/v1/knowledge/reindex")
    @RequireRole(Role.ADMIN)
    public KnowledgeService.ReindexResult reindex(TenantId tenant) {
        KnowledgeService.ReindexResult result = service.reindex(tenant);
        audit.success(tenant, "knowledge.reindexed", "organization", tenant.value(),
                Map.of("deletedChunks", result.deletedChunks(), "documents", result.documents()));
        return result;
    }

    @GetMapping("/api/v1/analyses/{analysisId}/knowledge/search")
    public List<SearchHit> search(TenantId tenant, @PathVariable UUID analysisId,
                                  @RequestParam @NotBlank @Size(max = 500) String q,
                                  @RequestParam(defaultValue = "8") @Min(1) @Max(20) int limit) {
        return service.search(tenant, analysisId, q, limit).stream().map(SearchHit::of).toList();
    }
}

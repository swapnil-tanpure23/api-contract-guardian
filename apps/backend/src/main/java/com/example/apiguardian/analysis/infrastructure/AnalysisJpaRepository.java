package com.example.apiguardian.analysis.infrastructure;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnalysisJpaRepository extends JpaRepository<AnalysisEntity, UUID> {

    Optional<AnalysisEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    Optional<AnalysisEntity> findByOrganizationIdAndIdempotencyKey(UUID organizationId, String idempotencyKey);

    Optional<AnalysisEntity> findBySpecificationIdAndBaseSnapshotIdAndHeadSnapshotIdAndRuleSetVersionAndPolicyVersion(
            UUID specificationId, UUID baseSnapshotId, UUID headSnapshotId, String ruleSetVersion, String policyVersion);

    @Query("""
            select a from AnalysisEntity a
            where a.organizationId = :org
              and (:repositoryId is null or a.repositoryId = :repositoryId)
              and (:status is null or a.status = :status)
            """)
    Page<AnalysisEntity> search(@Param("org") UUID organizationId, @Param("repositoryId") UUID repositoryId,
                                @Param("status") AnalysisEntity.Status status, Pageable pageable);
}

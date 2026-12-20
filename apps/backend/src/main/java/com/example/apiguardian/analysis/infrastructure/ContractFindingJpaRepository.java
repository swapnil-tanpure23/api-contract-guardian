package com.example.apiguardian.analysis.infrastructure;

import java.util.Collection;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ContractFindingJpaRepository extends JpaRepository<ContractFindingEntity, UUID> {

    Page<ContractFindingEntity> findByAnalysisIdAndOrganizationIdAndCompatibilityIn(
            UUID analysisId, UUID organizationId, Collection<String> compatibility, Pageable pageable);

    Page<ContractFindingEntity> findByAnalysisIdAndOrganizationId(UUID analysisId, UUID organizationId, Pageable pageable);

    @Modifying
    @Query("delete from ContractFindingEntity f where f.analysisId = :analysisId")
    int deleteByAnalysisId(@Param("analysisId") UUID analysisId);
}

package com.example.apiguardian.specification.infrastructure;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpecificationSnapshotJpaRepository extends JpaRepository<SpecificationSnapshotEntity, UUID> {

    Optional<SpecificationSnapshotEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    Optional<SpecificationSnapshotEntity> findBySpecificationIdAndContentHash(UUID specificationId, String contentHash);

    List<SpecificationSnapshotEntity> findAllBySpecificationIdAndOrganizationIdOrderByCreatedAtDesc(UUID specificationId, UUID organizationId);
}

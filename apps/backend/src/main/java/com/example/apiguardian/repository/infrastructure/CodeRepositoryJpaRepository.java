package com.example.apiguardian.repository.infrastructure;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Tenant-scoped queries only: every lookup includes the organization ID. */
public interface CodeRepositoryJpaRepository extends JpaRepository<CodeRepositoryEntity, UUID> {

    Optional<CodeRepositoryEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    Page<CodeRepositoryEntity> findAllByOrganizationId(UUID organizationId, Pageable pageable);

    boolean existsByOrganizationIdAndProviderAndOwnerAndName(UUID organizationId, String provider, String owner, String name);
}

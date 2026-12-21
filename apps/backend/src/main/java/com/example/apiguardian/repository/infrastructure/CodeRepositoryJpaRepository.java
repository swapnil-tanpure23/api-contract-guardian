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

    /**
     * Cross-tenant lookup by the provider's immutable repository ID. Only for resolving an
     * <em>authenticated</em> provider webhook to its owning tenant; callers must also check the
     * installation ID. Never expose through a user-facing endpoint.
     */
    Optional<CodeRepositoryEntity> findByProviderAndExternalRepositoryId(String provider, String externalRepositoryId);

    boolean existsByOrganizationIdAndProviderAndOwnerAndName(UUID organizationId, String provider, String owner, String name);
}

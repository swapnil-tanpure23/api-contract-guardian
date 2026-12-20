package com.example.apiguardian.specification.infrastructure;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApiSpecificationJpaRepository extends JpaRepository<ApiSpecificationEntity, UUID> {

    Optional<ApiSpecificationEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    List<ApiSpecificationEntity> findAllByRepositoryIdAndOrganizationIdOrderBySpecPath(UUID repositoryId, UUID organizationId);

    boolean existsByRepositoryIdAndSpecPath(UUID repositoryId, String specPath);
}

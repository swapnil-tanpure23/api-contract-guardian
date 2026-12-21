package com.example.apiguardian.repository.application;

import com.example.apiguardian.repository.infrastructure.CodeRepositoryEntity;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryJpaRepository;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RepositoryService {

    public record RegisterRepository(String provider, String owner, String name, String defaultBranch,
                                     String externalRepositoryId, String installationId) {
    }

    private final CodeRepositoryJpaRepository repositories;

    public RepositoryService(CodeRepositoryJpaRepository repositories) {
        this.repositories = repositories;
    }

    @Transactional
    public CodeRepositoryEntity register(TenantId tenant, RegisterRepository command) {
        String provider = command.provider().toUpperCase(Locale.ROOT);
        if (repositories.existsByOrganizationIdAndProviderAndOwnerAndName(tenant.value(), provider, command.owner(), command.name())) {
            throw new ConflictException("REPOSITORY_EXISTS",
                    "Repository " + command.owner() + "/" + command.name() + " is already registered");
        }
        if (command.externalRepositoryId() != null
                && repositories.findByProviderAndExternalRepositoryId(provider, command.externalRepositoryId()).isPresent()) {
            // A GitHub repository routes its webhooks to exactly one organization. Which one is not revealed.
            throw new ConflictException("REPOSITORY_ALREADY_CONNECTED",
                    "This GitHub repository is already connected to an organization");
        }
        return repositories.saveAndFlush(new CodeRepositoryEntity(tenant.value(), provider, command.externalRepositoryId(),
                command.owner(), command.name(), command.defaultBranch(), command.installationId()));
    }

    @Transactional(readOnly = true)
    public Page<CodeRepositoryEntity> list(TenantId tenant, Pageable pageable) {
        return repositories.findAllByOrganizationId(tenant.value(), pageable);
    }

    @Transactional(readOnly = true)
    public CodeRepositoryEntity get(TenantId tenant, UUID id) {
        return repositories.findByIdAndOrganizationId(id, tenant.value())
                .orElseThrow(() -> new NotFoundException("Repository", id));
    }

    @Transactional
    public CodeRepositoryEntity update(TenantId tenant, UUID id, String defaultBranch) {
        CodeRepositoryEntity repository = get(tenant, id);
        repository.update(defaultBranch);
        return repository;
    }

    /** Disconnects (keeps history for audit); credentials are dropped. */
    @Transactional
    public void disconnect(TenantId tenant, UUID id) {
        get(tenant, id).disconnect();
    }
}

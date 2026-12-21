package com.example.apiguardian.identity.application;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.infrastructure.IdentityStore;
import com.example.apiguardian.identity.infrastructure.IdentityStore.MemberRow;
import com.example.apiguardian.identity.infrastructure.IdentityStore.MembershipRow;
import com.example.apiguardian.identity.infrastructure.IdentityStore.UserRow;
import com.example.apiguardian.organization.infrastructure.OrganizationEntity;
import com.example.apiguardian.organization.infrastructure.OrganizationJpaRepository;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.ForbiddenException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Users, organizations and memberships. An organization always keeps at least one ADMIN. */
@Service
public class IdentityService {

    private final IdentityStore store;
    private final OrganizationJpaRepository organizations;
    private final AuthProperties properties;
    private final AuditLog audit;

    public IdentityService(IdentityStore store, OrganizationJpaRepository organizations, AuthProperties properties,
                           AuditLog audit) {
        this.store = store;
        this.organizations = organizations;
        this.properties = properties;
        this.audit = audit;
    }

    /** Called after GitHub sign-in: users are keyed by GitHub's immutable numeric ID, never the login. */
    @Transactional
    public UserRow provisionGitHubUser(String githubUserId, String login, String displayName, String avatarUrl) {
        return store.upsertUser(IdentityStore.GITHUB, githubUserId, login, displayName, avatarUrl);
    }

    public List<MembershipRow> memberships(UUID userId) {
        return store.memberships(userId);
    }

    @Transactional
    public OrganizationEntity createOrganization(GuardianUser user, String name) {
        if (!properties.allowOrganizationCreation()) {
            throw new ForbiddenException("ORGANIZATION_CREATION_DISABLED",
                    "Creating organizations is disabled; ask an administrator to add you to one");
        }
        OrganizationEntity org = organizations.saveAndFlush(new OrganizationEntity(UUID.randomUUID(), name.strip()));
        store.insertMembership(org.getId(), user.userId(), Role.ADMIN);
        audit.success(new TenantId(org.getId()), "organization.created", "organization", org.getId(),
                Map.of("name", org.getName()));
        return org;
    }

    public List<MemberRow> members(TenantId tenant) {
        return store.members(tenant.value());
    }

    /** Adds a user who has signed in at least once, identified by their current GitHub login. */
    @Transactional
    public MemberRow addMember(TenantId tenant, String login, Role role) {
        UserRow user = store.findUserByLogin(IdentityStore.GITHUB, login)
                .orElseThrow(() -> new NotFoundException("Signed-in user", login));
        if (!store.insertMembership(tenant.value(), user.id(), role)) {
            throw new ConflictException("ALREADY_MEMBER", user.login() + " is already a member");
        }
        audit.success(tenant, "member.added", "user", user.id(), Map.of("login", user.login(), "role", role.name()));
        return member(tenant, user.id());
    }

    @Transactional
    public MemberRow changeRole(TenantId tenant, UUID userId, Role role) {
        List<Role> roles = store.lockRoles(tenant.value());
        Role current = store.role(tenant.value(), userId).orElseThrow(() -> new NotFoundException("Member", userId));
        if (current == Role.ADMIN && role != Role.ADMIN) {
            requireAnotherAdmin(roles);
        }
        store.updateRole(tenant.value(), userId, role);
        audit.success(tenant, "member.role_changed", "user", userId, Map.of("from", current.name(), "to", role.name()));
        return member(tenant, userId);
    }

    @Transactional
    public void removeMember(TenantId tenant, UUID userId) {
        List<Role> roles = store.lockRoles(tenant.value());
        Role current = store.role(tenant.value(), userId).orElseThrow(() -> new NotFoundException("Member", userId));
        if (current == Role.ADMIN) {
            requireAnotherAdmin(roles);
        }
        store.deleteMembership(tenant.value(), userId);
        audit.success(tenant, "member.removed", "user", userId, Map.of("role", current.name()));
    }

    private static void requireAnotherAdmin(List<Role> roles) {
        if (roles.stream().filter(r -> r == Role.ADMIN).count() < 2) {
            throw new ConflictException("LAST_ADMIN", "An organization must keep at least one ADMIN");
        }
    }

    private MemberRow member(TenantId tenant, UUID userId) {
        return store.members(tenant.value()).stream().filter(m -> m.userId().equals(userId)).findFirst()
                .orElseThrow(() -> new NotFoundException("Member", userId));
    }
}

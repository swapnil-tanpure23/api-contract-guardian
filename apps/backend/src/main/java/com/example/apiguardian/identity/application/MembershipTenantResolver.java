package com.example.apiguardian.identity.application;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.infrastructure.IdentityStore;
import com.example.apiguardian.identity.infrastructure.IdentityStore.MembershipRow;
import com.example.apiguardian.organization.infrastructure.OrganizationJpaRepository;
import com.example.apiguardian.shared.error.ForbiddenException;
import com.example.apiguardian.shared.tenant.Actor;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantAccess;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.shared.tenant.TenantResolver;
import com.example.apiguardian.shared.tenant.UnauthenticatedException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Resolves the organization from {@code X-Organization-Id} and checks it against the signed-in
 * user's memberships and role. Roles are read from the database on every request, so removing a
 * member or lowering a role takes effect immediately, even for existing sessions.
 */
@Component
public class MembershipTenantResolver implements TenantResolver {

    private final IdentityStore store;
    private final OrganizationJpaRepository organizations;
    private final AuditLog audit;

    public MembershipTenantResolver(IdentityStore store, OrganizationJpaRepository organizations, AuditLog audit) {
        this.store = store;
        this.organizations = organizations;
        this.audit = audit;
    }

    @Override
    public TenantAccess resolve(HttpServletRequest request, Role required) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof DevTenantAuthentication dev) {
            // DEV STUB: the header was trusted by DevTenantHeaderFilter; acts as ADMIN of that organization.
            if (!organizations.existsById(dev.organizationId())) {
                throw new UnauthenticatedException("Unknown organization");
            }
            return new TenantAccess(new TenantId(dev.organizationId()), Role.ADMIN, Actor.DEV);
        }
        if (auth == null || !(auth.getPrincipal() instanceof GuardianUser user)) {
            throw new UnauthenticatedException("Authentication is required");
        }
        String header = request.getHeader(ORGANIZATION_HEADER);
        MembershipRow membership = header == null || header.isBlank()
                ? soleMembership(user)
                : membership(user, header.strip(), request);
        if (!membership.role().includes(required)) {
            audit.denied(membership.organizationId(), "access.denied", "endpoint",
                    request.getMethod() + " " + request.getRequestURI(),
                    Map.of("role", membership.role().name(), "required", required.name()));
            throw new ForbiddenException("INSUFFICIENT_ROLE",
                    "This action requires the " + required + " role; you are " + membership.role());
        }
        return new TenantAccess(new TenantId(membership.organizationId()), membership.role(),
                new Actor(Actor.Type.USER, user.userId(), user.login()));
    }

    private MembershipRow soleMembership(GuardianUser user) {
        List<MembershipRow> all = store.memberships(user.userId());
        if (all.size() == 1) {
            return all.get(0);
        }
        throw new ForbiddenException(all.isEmpty() ? "NO_ORGANIZATION" : "ORGANIZATION_REQUIRED",
                all.isEmpty() ? "You are not a member of any organization"
                        : "Select an organization with the " + ORGANIZATION_HEADER + " header");
    }

    private MembershipRow membership(GuardianUser user, String header, HttpServletRequest request) {
        Optional<UUID> id = parse(header);
        Optional<MembershipRow> row = id.flatMap(org -> store.memberships(user.userId()).stream()
                .filter(m -> m.organizationId().equals(org)).findFirst());
        if (row.isEmpty()) {
            // Recorded without an organization: the requested one is not the caller's, and must not
            // be able to fill another tenant's audit log.
            audit.denied(null, "access.denied", "organization", header.length() > 100 ? header.substring(0, 100) : header,
                    Map.of("reason", "not a member", "path", request.getRequestURI()));
            throw new ForbiddenException("NOT_A_MEMBER", "You are not a member of this organization");
        }
        return row.get();
    }

    private static Optional<UUID> parse(String value) {
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}

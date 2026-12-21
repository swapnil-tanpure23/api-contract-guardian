package com.example.apiguardian.identity.application;

import java.io.Serial;
import java.util.List;
import java.util.UUID;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * LOCAL DEVELOPMENT STUB: a request authenticated only by a trusted {@code X-Organization-Id}
 * header. Exists only for one request (never saved in a session) and only when
 * {@code guardian.security.dev-tenant-header-enabled} is on, which startup allows solely under the
 * {@code local} and {@code test} profiles.
 */
public final class DevTenantAuthentication extends AbstractAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    private final UUID organizationId;

    public DevTenantAuthentication(UUID organizationId) {
        super(List.of(new SimpleGrantedAuthority("ROLE_DEV")));
        this.organizationId = organizationId;
        setAuthenticated(true);
    }

    public UUID organizationId() {
        return organizationId;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return "dev-header";
    }
}

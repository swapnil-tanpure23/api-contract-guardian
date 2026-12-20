package com.example.apiguardian.shared.tenant;

import com.example.apiguardian.organization.infrastructure.OrganizationJpaRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Resolves the tenant for a request.
 *
 * <p><strong>LOCAL DEVELOPMENT STUB:</strong> when {@code guardian.security.dev-tenant-header-enabled}
 * is true, the {@code X-Organization-Id} header is trusted. This is only enabled by the
 * {@code local} profile and in tests. With the flag off (the default) every tenant-scoped request
 * is rejected with 401 until real authentication (OIDC / GitHub App installation identity) is
 * implemented — see docs/adr/0004-tenant-resolution-dev-stub.md.
 */
@Component
public class TenantResolver {

    public static final String DEV_HEADER = "X-Organization-Id";

    private final boolean devHeaderEnabled;
    private final OrganizationJpaRepository organizations;

    public TenantResolver(@Value("${guardian.security.dev-tenant-header-enabled:false}") boolean devHeaderEnabled,
                          OrganizationJpaRepository organizations) {
        this.devHeaderEnabled = devHeaderEnabled;
        this.organizations = organizations;
    }

    public TenantId resolve(HttpServletRequest request) {
        if (!devHeaderEnabled) {
            throw new UnauthenticatedException("Authentication is required");
        }
        String header = request.getHeader(DEV_HEADER);
        UUID id = parse(header).orElseThrow(() ->
                new UnauthenticatedException("Missing or invalid " + DEV_HEADER + " header"));
        if (!organizations.existsById(id)) {
            throw new UnauthenticatedException("Unknown organization");
        }
        return new TenantId(id);
    }

    private static Optional<UUID> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value.strip()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}

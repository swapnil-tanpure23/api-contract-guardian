package com.example.apiguardian.identity.infrastructure;

import java.util.Arrays;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Refuses to start when the trusted-header dev stub is enabled outside the {@code local} and
 * {@code test} profiles: one wrong environment variable must not open every tenant to anyone.
 */
@Component
class DevTenantHeaderGuard {

    static final Set<String> ALLOWED_PROFILES = Set.of("local", "test");

    DevTenantHeaderGuard(@Value("${guardian.security.dev-tenant-header-enabled:false}") boolean enabled,
                         Environment environment) {
        if (enabled && Arrays.stream(environment.getActiveProfiles()).noneMatch(ALLOWED_PROFILES::contains)) {
            throw new IllegalStateException("guardian.security.dev-tenant-header-enabled trusts an unauthenticated "
                    + "header and is allowed only with the 'local' or 'test' profile; active profiles: "
                    + Arrays.toString(environment.getActiveProfiles()));
        }
    }
}

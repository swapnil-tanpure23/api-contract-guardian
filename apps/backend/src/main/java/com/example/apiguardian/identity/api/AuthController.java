package com.example.apiguardian.identity.api;

import com.example.apiguardian.identity.application.AuthProperties;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.identity.application.GuardianUser;
import com.example.apiguardian.identity.application.IdentityService;
import com.example.apiguardian.identity.infrastructure.SecurityConfiguration;
import com.example.apiguardian.shared.tenant.Role;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the dashboard needs to decide what to show: who is signed in, their organizations, and
 * which sign-in methods exist. Public; reveals nothing about anyone but the caller. Sign-in starts
 * at {@code signInUrl}; sign-out is {@code POST /api/v1/auth/logout}.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    public record UserResponse(UUID id, String login, String displayName, String avatarUrl) {
    }

    public record MembershipResponse(UUID organizationId, String name, Role role) {
    }

    public record SessionResponse(boolean authenticated, UserResponse user, List<MembershipResponse> memberships,
                                  boolean githubSignIn, String signInUrl, boolean devTenantHeader,
                                  boolean allowOrganizationCreation) {
    }

    private final IdentityService identity;
    private final AuthProperties properties;
    private final boolean devTenantHeader;

    public AuthController(IdentityService identity, AuthProperties properties,
                          @Value("${guardian.security.dev-tenant-header-enabled:false}") boolean devTenantHeader) {
        this.identity = identity;
        this.properties = properties;
        this.devTenantHeader = devTenantHeader;
    }

    @GetMapping("/session")
    public SessionResponse session() {
        boolean github = properties.github().enabled();
        String signInUrl = github ? "/oauth2/authorization/" + SecurityConfiguration.REGISTRATION_ID : null;
        return CurrentActor.user()
                .map(user -> signedIn(user, github, signInUrl))
                .orElseGet(() -> new SessionResponse(false, null, List.of(), github, signInUrl, devTenantHeader,
                        properties.allowOrganizationCreation()));
    }

    private SessionResponse signedIn(GuardianUser user, boolean github, String signInUrl) {
        List<MembershipResponse> memberships = identity.memberships(user.userId()).stream()
                .map(m -> new MembershipResponse(m.organizationId(), m.organizationName(), m.role())).toList();
        return new SessionResponse(true,
                new UserResponse(user.userId(), user.login(), user.displayName(), user.avatarUrl()),
                memberships, github, signInUrl, devTenantHeader, properties.allowOrganizationCreation());
    }
}

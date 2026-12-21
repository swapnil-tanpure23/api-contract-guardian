package com.example.apiguardian.integration.github.application;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.identity.infrastructure.SecurityConfiguration;
import com.example.apiguardian.integration.github.infrastructure.GitHubUserApi;
import com.example.apiguardian.integration.github.infrastructure.GitHubUserApi.RepositoryRef;
import com.example.apiguardian.shared.error.ForbiddenException;
import com.example.apiguardian.shared.tenant.Actor;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.shared.tenant.UnauthenticatedException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.stereotype.Service;

/**
 * Proves that the caller may bind a GitHub App installation to their organization: GitHub must
 * list the repository among the installation's repositories that the signed-in user can access.
 * Without this, anyone could route another organization's webhooks and code to themselves.
 */
@Service
public class InstallationAccessVerifier {

    private final GitHubUserApi github;
    private final OAuth2AuthorizedClientRepository authorizedClients;
    private final AuditLog audit;

    public InstallationAccessVerifier(GitHubUserApi github, OAuth2AuthorizedClientRepository authorizedClients,
                                      AuditLog audit) {
        this.github = github;
        this.authorizedClients = authorizedClients;
        this.audit = audit;
    }

    /**
     * @param externalRepositoryId the repository ID the caller claims, or null to take GitHub's
     * @return the verified GitHub repository ID
     * @throws ForbiddenException {@code INSTALLATION_ACCESS_DENIED} when GitHub does not confirm access
     */
    public String verify(TenantId tenant, HttpServletRequest request, String owner, String name,
                         String externalRepositoryId, String installationId) {
        Actor actor = CurrentActor.get();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("repository", owner + "/" + name);
        details.put("installationId", installationId);
        if (actor.type() == Actor.Type.DEV) {
            // DEV STUB (local/test profiles only): there is no GitHub user to ask.
            details.put("verification", "skipped (dev header)");
            audit.success(tenant, "installation.bound", "installation", installationId, details);
            return externalRepositoryId;
        }
        String token = userToken(request);
        Optional<RepositoryRef> repo;
        try {
            repo = github.findInstallationRepository(token, installationId, owner, name);
        } catch (GitHubApiException e) {
            if ("GITHUB_UNAUTHORIZED".equals(e.code())) {
                // Expired or revoked user token: GitHub is the authority on expiry, not our session.
                throw new UnauthenticatedException("Your GitHub sign-in has expired; sign in again");
            }
            throw e;
        }
        if (repo.isEmpty() || (externalRepositoryId != null && !externalRepositoryId.equals(repo.get().id()))) {
            details.put("reason", repo.isEmpty() ? "repository not accessible through this installation"
                    : "repository ID mismatch");
            audit.denied(tenant.value(), "installation.bound", "installation", installationId, details);
            throw new ForbiddenException("INSTALLATION_ACCESS_DENIED", "GitHub does not confirm that you can access "
                    + owner + "/" + name + " through installation " + installationId);
        }
        details.put("externalRepositoryId", repo.get().id());
        audit.success(tenant, "installation.bound", "installation", installationId, details);
        return repo.get().id();
    }

    private String userToken(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        OAuth2AuthorizedClient client = auth == null ? null
                : authorizedClients.loadAuthorizedClient(SecurityConfiguration.REGISTRATION_ID, auth, request);
        if (client == null || client.getAccessToken() == null) {
            throw new UnauthenticatedException("Sign in with GitHub to verify access to the installation");
        }
        // No local expiry check: when GitHub sends no expires_in (non-expiring tokens), Spring
        // records a synthetic 1-second lifetime. GitHub answers 401 for expired tokens instead.
        return client.getAccessToken().getTokenValue();
    }
}

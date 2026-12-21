package com.example.apiguardian.identity.infrastructure;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.application.GuardianUser;
import com.example.apiguardian.identity.application.IdentityService;
import com.example.apiguardian.identity.infrastructure.IdentityStore.UserRow;
import com.example.apiguardian.shared.tenant.Actor;
import java.util.Map;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.OAuth2User;

/** Loads the GitHub user ({@code GET /user}) and maps it to our user by GitHub's numeric ID. */
class GitHubOAuth2UserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

    private final OAuth2UserService<OAuth2UserRequest, OAuth2User> delegate;
    private final IdentityService identity;
    private final AuditLog audit;

    GitHubOAuth2UserService(IdentityService identity, AuditLog audit) {
        this(new DefaultOAuth2UserService(), identity, audit);
    }

    GitHubOAuth2UserService(OAuth2UserService<OAuth2UserRequest, OAuth2User> delegate, IdentityService identity,
                            AuditLog audit) {
        this.delegate = delegate;
        this.identity = identity;
        this.audit = audit;
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest request) {
        OAuth2User github = delegate.loadUser(request);
        Object id = github.getAttribute("id");
        String login = github.getAttribute("login");
        if (id == null || login == null || !id.toString().matches("\\d{1,20}")) {
            throw new OAuth2AuthenticationException(new OAuth2Error("invalid_user_info"), "GitHub returned no user ID");
        }
        UserRow user = identity.provisionGitHubUser(id.toString(), login, github.getAttribute("name"),
                github.getAttribute("avatar_url"));
        Actor actor = new Actor(Actor.Type.USER, user.id(), user.login());
        if (!user.active()) {
            audit.record(null, actor, "auth.sign_in", "user", user.id(), AuditLog.Outcome.DENIED,
                    Map.of("reason", "user disabled"));
            throw new OAuth2AuthenticationException(new OAuth2Error("access_denied"), "This user is disabled");
        }
        audit.record(null, actor, "auth.sign_in", "user", user.id(), AuditLog.Outcome.SUCCESS, Map.of());
        return new GuardianUser(user.id(), user.login(), user.displayName(), user.avatarUrl());
    }
}

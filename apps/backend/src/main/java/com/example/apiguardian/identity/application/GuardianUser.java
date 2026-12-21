package com.example.apiguardian.identity.application;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.user.OAuth2User;

/**
 * A user signed in with GitHub. Stored in the server-side session, so it holds only identifiers:
 * organization roles are read from the database on every request, never cached here.
 */
public record GuardianUser(UUID userId, String login, String displayName, String avatarUrl)
        implements OAuth2User, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Override
    public Map<String, Object> getAttributes() {
        return Map.of("login", login);
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_USER"));
    }

    /** Principal name: the internal user ID (stable, and what Spring Session indexes). */
    @Override
    public String getName() {
        return userId.toString();
    }
}

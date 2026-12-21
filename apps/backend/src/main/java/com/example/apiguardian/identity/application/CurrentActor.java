package com.example.apiguardian.identity.application;

import com.example.apiguardian.shared.tenant.Actor;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** The actor behind the current thread: signed-in user, dev stub, or the system (workers). */
public final class CurrentActor {

    private CurrentActor() {
    }

    public static Actor get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return Actor.SYSTEM;
        }
        if (auth.getPrincipal() instanceof GuardianUser user) {
            return new Actor(Actor.Type.USER, user.userId(), user.login());
        }
        if (auth instanceof DevTenantAuthentication) {
            return Actor.DEV;
        }
        return Actor.SYSTEM;
    }

    public static Optional<GuardianUser> user() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof GuardianUser user ? Optional.of(user) : Optional.empty();
    }
}

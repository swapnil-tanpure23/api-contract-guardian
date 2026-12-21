package com.example.apiguardian.identity.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Sign-in settings ({@code guardian.auth.*}).
 *
 * @param github                    OAuth client of the GitHub App used for "Sign in with GitHub"
 * @param successUrl                where the browser goes after signing in (the dashboard)
 * @param allowOrganizationCreation whether a signed-in user without a membership may create an organization
 */
@ConfigurationProperties(prefix = "guardian.auth")
public record AuthProperties(
        @DefaultValue GitHub github,
        @DefaultValue("/") String successUrl,
        @DefaultValue("true") boolean allowOrganizationCreation) {

    /**
     * @param clientId     the GitHub App's client ID; sign-in is disabled while unset
     * @param clientSecret the GitHub App's client secret
     * @param webUrl       GitHub web URL (authorize / token endpoints); override for GitHub Enterprise Server
     */
    public record GitHub(String clientId, String clientSecret,
                         @DefaultValue("https://github.com") String webUrl) {

        public boolean enabled() {
            return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank();
        }
    }
}

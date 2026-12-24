package com.example.apiguardian.identity.infrastructure;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.application.AuthProperties;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.identity.application.IdentityService;
import com.example.apiguardian.integration.github.application.GitHubProperties;
import com.example.apiguardian.shared.error.ApiExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * HTTP security. See docs/adr/0007-authentication-and-authorization.md.
 *
 * <ul>
 *   <li>Sign-in: GitHub OAuth (the GitHub App's client) with PKCE; server-side sessions (Spring Session JDBC).</li>
 *   <li>Authorization: {@code /api/**} requires authentication; organization role checks happen in
 *       {@link com.example.apiguardian.shared.tenant.TenantIdArgumentResolver}.</li>
 *   <li>CSRF: unsafe requests that carry a session must echo the {@code XSRF-TOKEN} cookie in
 *       {@code X-XSRF-TOKEN}. Sessionless requests carry no ambient credential and are exempt.</li>
 *   <li>Errors are RFC 9457 problem details, never login pages or redirects.</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfiguration {

    public static final String REGISTRATION_ID = "github";
    static final String WEBHOOK_PATH = "/api/v1/webhooks/github";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper json, AuthProperties auth,
                                            GitHubProperties github,
                                            OAuth2AuthorizedClientRepository authorizedClients,
                                            IdentityService identity, AuditLog audit,
                                            @Value("${guardian.security.dev-tenant-header-enabled:false}") boolean devHeader,
                                            @Value("${guardian.security.secure-cookies:true}") boolean secureCookies)
            throws Exception {
        CookieCsrfTokenRepository csrfTokens = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokens.setCookieCustomizer(c -> c.path("/").secure(secureCookies).sameSite("Lax"));
        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();

        http
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, WEBHOOK_PATH).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/session").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info",
                                "/actuator/prometheus").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Authenticated by X-Internal-Token plus a run-bound capability (ADR 0010).
                        .requestMatchers("/internal/v1/**").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll())
                .csrf(c -> c.csrfTokenRepository(csrfTokens)
                        .csrfTokenRequestHandler(csrfHandler)
                        .requireCsrfProtectionMatcher(sessionBoundUnsafeRequest()))
                .addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class)
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(json, res,
                                HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required"))
                        .accessDeniedHandler((req, res, ex) -> writeProblem(json, res,
                                HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied")))
                .logout(l -> l.logoutUrl("/api/v1/auth/logout")
                        .addLogoutHandler((req, res, authentication) -> {
                            if (authentication != null) {
                                audit.record(null, CurrentActor.get(), "auth.sign_out", null, null,
                                        AuditLog.Outcome.SUCCESS, Map.of());
                            }
                        })
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
                .headers(h -> h.contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'none'; frame-ancestors 'none'; base-uri 'none'")));

        Optional<ClientRegistrationRepository> registrations = githubClientRegistration(auth, github);
        if (registrations.isPresent()) {
            DefaultOAuth2AuthorizationRequestResolver resolver = new DefaultOAuth2AuthorizationRequestResolver(
                    registrations.get(), "/oauth2/authorization");
            resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
            SimpleUrlAuthenticationSuccessHandler success = new SimpleUrlAuthenticationSuccessHandler(auth.successUrl());
            success.setAlwaysUseDefaultTargetUrl(true);
            String failureUrl = auth.successUrl() + (auth.successUrl().contains("?") ? "&" : "?") + "signInError=1";
            http.oauth2Login(o -> o
                    .clientRegistrationRepository(registrations.get())
                    .authorizedClientRepository(authorizedClients)
                    .authorizationEndpoint(e -> e.authorizationRequestResolver(resolver))
                    .userInfoEndpoint(u -> u.userService(new GitHubOAuth2UserService(identity, audit)))
                    .successHandler(success)
                    .failureHandler(new SimpleUrlAuthenticationFailureHandler(failureUrl)));
        }
        if (devHeader) {
            http.addFilterBefore(new DevTenantHeaderFilter(), AnonymousAuthenticationFilter.class);
        }
        return http.build();
    }

    /** The user's GitHub token lives in the (database-backed) session, never in the browser. */
    @Bean
    OAuth2AuthorizedClientRepository authorizedClientRepository() {
        return new HttpSessionOAuth2AuthorizedClientRepository();
    }

    /** GitHub sign-in is configured only when both the client ID and secret are set (non-blank). */
    static Optional<ClientRegistrationRepository> githubClientRegistration(AuthProperties auth,
                                                                          GitHubProperties github) {
        if (!auth.github().enabled()) {
            return Optional.empty();
        }
        String web = trimSlash(auth.github().webUrl());
        return Optional.of(new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientName("GitHub")
                .clientId(auth.github().clientId())
                .clientSecret(auth.github().clientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri(web + "/login/oauth/authorize")
                .tokenUri(web + "/login/oauth/access_token")
                .userInfoUri(trimSlash(github.apiUrl()) + "/user")
                .userNameAttributeName("id")
                .build()));
    }

    /** Unsafe methods that carry a session, except the webhook (authenticated by its signature). */
    static RequestMatcher sessionBoundUnsafeRequest() {
        return request -> !SAFE_METHODS.contains(request.getMethod())
                && request.getSession(false) != null
                && !WEBHOOK_PATH.equals(request.getRequestURI());
    }

    private static void writeProblem(ObjectMapper json, HttpServletResponse response, HttpStatus status, String code,
                                     String detail) throws IOException {
        ProblemDetail problem = ApiExceptionHandler.problem(status, code, detail);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem);
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /** Makes the deferred CSRF token materialize, so the XSRF-TOKEN cookie is sent to signed-in browsers. */
    static final class CsrfCookieFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (request.getSession(false) != null || "/api/v1/auth/session".equals(request.getRequestURI())) {
                CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
                if (token != null) {
                    token.getToken();
                }
            }
            chain.doFilter(request, response);
        }
    }
}

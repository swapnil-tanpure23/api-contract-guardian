package com.example.apiguardian.identity.infrastructure;

import com.example.apiguardian.identity.application.DevTenantAuthentication;
import com.example.apiguardian.shared.tenant.TenantResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * LOCAL DEVELOPMENT STUB: trusts {@code X-Organization-Id} for requests that are not signed in.
 * Registered only when {@code guardian.security.dev-tenant-header-enabled} is on (local/test
 * profiles, enforced by {@link DevTenantHeaderGuard}). The authentication lives for this request
 * only; it is never stored in a session.
 */
class DevTenantHeaderFilter extends OncePerRequestFilter {

    private final SecurityContextHolderStrategy strategy = SecurityContextHolder.getContextHolderStrategy();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication current = strategy.getContext().getAuthentication();
        String header = request.getHeader(TenantResolver.ORGANIZATION_HEADER);
        boolean signedIn = current != null && current.isAuthenticated()
                && !(current instanceof AnonymousAuthenticationToken);
        if (!signedIn && header != null) {
            try {
                SecurityContext context = strategy.createEmptyContext();
                context.setAuthentication(new DevTenantAuthentication(UUID.fromString(header.strip())));
                strategy.setContext(context);
            } catch (IllegalArgumentException invalid) {
                // Malformed header: stay unauthenticated, the request gets 401.
            }
        }
        chain.doFilter(request, response);
    }
}

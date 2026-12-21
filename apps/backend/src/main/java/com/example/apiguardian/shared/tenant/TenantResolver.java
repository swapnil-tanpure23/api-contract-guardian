package com.example.apiguardian.shared.tenant;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves which organization a request acts for and checks the caller's role in it.
 * Implemented by the identity module: see docs/adr/0007-authentication-and-authorization.md.
 */
public interface TenantResolver {

    /** Header naming the organization; checked against the caller's memberships. */
    String ORGANIZATION_HEADER = "X-Organization-Id";

    /**
     * @throws UnauthenticatedException when the caller is not signed in
     * @throws com.example.apiguardian.shared.error.ForbiddenException when the caller is not a member
     *         of the organization or lacks {@code required}
     */
    TenantAccess resolve(HttpServletRequest request, Role required);
}

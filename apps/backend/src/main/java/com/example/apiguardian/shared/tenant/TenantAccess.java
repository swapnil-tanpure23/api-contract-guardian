package com.example.apiguardian.shared.tenant;

/** The organization a request acts for, and the caller's role in it. */
public record TenantAccess(TenantId tenant, Role role, Actor actor) {
}

package com.example.apiguardian.shared.tenant;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Minimum organization role for a controller method that takes a {@link TenantId}. Without it,
 * {@code GET}/{@code HEAD} require {@link Role#VIEWER} and every other method {@link Role#MEMBER}.
 * Enforced where the tenant is resolved, so a handler cannot obtain a tenant without the check.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireRole {
    Role value();
}

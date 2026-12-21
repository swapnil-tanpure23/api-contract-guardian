package com.example.apiguardian.shared.tenant;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * Injects {@link TenantId} or {@link TenantAccess} into controller methods after checking the
 * caller's role: controllers cannot forget tenant scope or authorization.
 */
@Component
public class TenantIdArgumentResolver implements HandlerMethodArgumentResolver {

    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD");

    private final TenantResolver resolver;

    public TenantIdArgumentResolver(TenantResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        Class<?> type = parameter.getParameterType();
        return TenantId.class.equals(type) || TenantAccess.class.equals(type);
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        TenantAccess access = resolver.resolve(request, requiredRole(parameter, request));
        return TenantId.class.equals(parameter.getParameterType()) ? access.tenant() : access;
    }

    static Role requiredRole(MethodParameter parameter, HttpServletRequest request) {
        RequireRole onMethod = parameter.getMethodAnnotation(RequireRole.class);
        if (onMethod != null) {
            return onMethod.value();
        }
        RequireRole onType = parameter.getContainingClass().getAnnotation(RequireRole.class);
        if (onType != null) {
            return onType.value();
        }
        return READ_METHODS.contains(request.getMethod()) ? Role.VIEWER : Role.MEMBER;
    }
}

package com.example.apiguardian.shared.tenant;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** Injects {@link TenantId} into controller methods; controllers cannot forget tenant scope. */
@Component
public class TenantIdArgumentResolver implements HandlerMethodArgumentResolver {

    private final TenantResolver resolver;

    public TenantIdArgumentResolver(TenantResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return TenantId.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        return resolver.resolve(webRequest.getNativeRequest(HttpServletRequest.class));
    }
}

package com.example.apiguardian.shared.config;

import com.example.apiguardian.shared.tenant.TenantIdArgumentResolver;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final TenantIdArgumentResolver tenantIdArgumentResolver;
    private final String[] allowedOrigins;

    public WebConfig(TenantIdArgumentResolver tenantIdArgumentResolver,
                     @Value("${guardian.cors.allowed-origins:}") String allowedOrigins) {
        this.tenantIdArgumentResolver = tenantIdArgumentResolver;
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(",")).map(String::strip)
                .filter(s -> !s.isEmpty()).toArray(String[]::new);
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(tenantIdArgumentResolver);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.length > 0) {
            registry.addMapping("/api/**")
                    .allowedOrigins(allowedOrigins)
                    .allowedMethods("GET", "POST", "PATCH", "PUT", "DELETE")
                    .exposedHeaders("Location", "X-Correlation-Id");
        }
    }
}

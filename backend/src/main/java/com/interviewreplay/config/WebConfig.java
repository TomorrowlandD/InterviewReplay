package com.interviewreplay.config;

import com.interviewreplay.common.QaCategory;
import com.interviewreplay.resilience.IngressRateLimitInterceptor;
import java.util.Arrays;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.format.FormatterRegistry;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    private final ObjectProvider<IngressRateLimitInterceptor> ingressRateLimitInterceptorProvider;
    private final String[] allowedOrigins;

    public WebConfig(
            ObjectProvider<IngressRateLimitInterceptor> ingressRateLimitInterceptorProvider,
            @Value("${interview-replay.cors.allowed-origins:http://127.0.0.1:5173}") String allowedOriginsConfig) {
        this.ingressRateLimitInterceptorProvider = ingressRateLimitInterceptorProvider;
        this.allowedOrigins = Arrays.stream(allowedOriginsConfig.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addFormatters(FormatterRegistry registry) {
        registry.addConverter(String.class, QaCategory.class, QaCategory::fromLabel);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        ingressRateLimitInterceptorProvider.ifAvailable(
                interceptor -> registry.addInterceptor(interceptor).addPathPatterns("/api/**"));
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.length > 0) {
            registry.addMapping("/api/**")
                    .allowedOrigins(allowedOrigins)
                    .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE");
        }
    }
}

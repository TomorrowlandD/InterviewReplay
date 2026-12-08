package com.interviewreplay.config;

import com.interviewreplay.common.QaCategory;
import com.interviewreplay.resilience.IngressRateLimitInterceptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.format.FormatterRegistry;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    private final ObjectProvider<IngressRateLimitInterceptor> ingressRateLimitInterceptorProvider;

    public WebConfig(ObjectProvider<IngressRateLimitInterceptor> ingressRateLimitInterceptorProvider) {
        this.ingressRateLimitInterceptorProvider = ingressRateLimitInterceptorProvider;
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
        registry.addMapping("/api/**")
                .allowedOrigins("http://127.0.0.1:5173")
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE");
    }
}

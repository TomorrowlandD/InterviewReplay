package com.interviewreplay.resilience;

import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.AnalysisRateLimitProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Spring MVC interceptor enforcing per-user ingress rate limiting on endpoints
 * annotated with {@link IngressRateLimit}.
 */
@Component
public class IngressRateLimitInterceptor implements HandlerInterceptor {

    private static final String DEFAULT_USER_ID = "1";

    private final TokenBucketRateLimiter rateLimiter;
    private final AnalysisRateLimitProperties properties;

    public IngressRateLimitInterceptor(
            TokenBucketRateLimiter rateLimiter,
            AnalysisRateLimitProperties properties) {
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!properties.isEnabled() || !(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        if (!handlerMethod.hasMethodAnnotation(IngressRateLimit.class)) {
            return true;
        }
        String userId = resolveUserId(request);
        String key = properties.getKeyPrefix() + ":ingress:user:" + userId;
        AnalysisRateLimitProperties.Ingress ingress = properties.getIngress();
        boolean allowed = rateLimiter.tryAcquire(key, ingress.getCapacity(), ingress.getRefillTokensPerSecond());
        if (!allowed) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return true;
    }

    private static String resolveUserId(HttpServletRequest request) {
        String header = request.getHeader("X-User-Id");
        if (header != null && header.matches("\\d{1,19}")) {
            return header;
        }
        return DEFAULT_USER_ID;
    }
}

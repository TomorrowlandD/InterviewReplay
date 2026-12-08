package com.interviewreplay.resilience;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks HTTP controller endpoints that submit billable analysis jobs and should be
 * protected by the per-user ingress token-bucket rate limiter.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface IngressRateLimit {
}

package com.interviewreplay.pipeline;

import com.interviewreplay.common.BusinessException;
import com.interviewreplay.integration.ExternalApiException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.file.NoSuchFileException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Classifies pipeline execution failures into retryable (transient network/5xx/timeout)
 * vs non-retryable (missing file, invalid state/arguments, deleted interview, schema error).
 */
public final class PipelineExceptionClassifier {

    private PipelineExceptionClassifier() {
    }

    public static boolean isRetryable(Throwable ex) {
        if (ex == null) {
            return false;
        }
        Throwable cursor = ex;
        int depth = 0;
        while (cursor != null && depth < 10) {
            if (cursor instanceof RetryablePipelineException) {
                return true;
            }
            if (cursor instanceof ExternalApiException apiEx) {
                return apiEx.isRetryable();
            }
            if (cursor instanceof BusinessException
                    || cursor instanceof IllegalArgumentException
                    || cursor instanceof NoSuchFileException) {
                return false;
            }
            if (cursor instanceof SocketTimeoutException
                    || cursor instanceof ConnectException
                    || cursor instanceof HttpTimeoutException
                    || cursor instanceof TimeoutException
                    || cursor instanceof ResourceAccessException
                    || cursor instanceof TransientDataAccessException
                    || cursor instanceof IOException) {
                return true;
            }
            String msg = cursor.getMessage();
            if (msg != null && isTransientMessage(msg)) {
                return true;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    private static boolean isTransientMessage(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("connection reset")
                || lower.contains("connection refused")
                || lower.contains("temporarily unavailable")
                || lower.contains("too many requests")
                || lower.contains("429")
                || lower.contains("http 500")
                || lower.contains("500 internal server error")
                || lower.contains("502")
                || lower.contains("503")
                || lower.contains("504");
    }
}

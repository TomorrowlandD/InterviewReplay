package com.interviewreplay.common;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<Result<Void>> business(BusinessException ex) {
        ErrorCode code = ex.getErrorCode();
        String message = ex.getMessage() != null && !ex.getMessage().isBlank() ? ex.getMessage() : code.message();
        return ResponseEntity.status(code.status()).body(new Result<>(code.code(), message, null));
    }

    @ExceptionHandler({BindException.class, HandlerMethodValidationException.class,
            ConstraintViolationException.class, HttpMessageNotReadableException.class,
            TypeMismatchException.class, ServletRequestBindingException.class,
            MissingServletRequestPartException.class, MaxUploadSizeExceededException.class})
    ResponseEntity<Result<Void>> invalidRequest(Exception ex) {
        return error(ErrorCode.INVALID_ARGUMENT);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<Result<Void>> missingResource() {
        return error(ErrorCode.NOT_FOUND);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Result<Void>> unexpected(Exception ex) throws Exception {
        if (ex instanceof ErrorResponse) {
            throw ex; // Preserve Spring's HTTP status for protocol errors (e.g. 405 or 415).
        }
        log.error("Unhandled backend failure ({})", ex.getClass().getName());
        return error(ErrorCode.INTERNAL_ERROR);
    }

    private ResponseEntity<Result<Void>> error(ErrorCode code) {
        return ResponseEntity.status(code.status()).body(Result.error(code));
    }
}

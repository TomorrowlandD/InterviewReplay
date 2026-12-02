package com.interviewreplay.common;

public record Result<T>(int code, String message, T data) {
    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "ok", data);
    }

    public static Result<Void> error(ErrorCode error) {
        return new Result<>(error.code(), error.message(), null);
    }
}

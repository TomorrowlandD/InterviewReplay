package com.interviewreplay.common;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    INVALID_ARGUMENT(40001, HttpStatus.BAD_REQUEST, "请求参数有误"),
    NOT_FOUND(40401, HttpStatus.NOT_FOUND, "记录不存在或已删除"),
    INVALID_STATE(40901, HttpStatus.CONFLICT, "当前状态不允许此操作"),
    OVERWRITE_CONFIRMATION_REQUIRED(40902, HttpStatus.CONFLICT, "请确认覆盖已人工修改的问答"),
    TOO_MANY_REQUESTS(42901, HttpStatus.TOO_MANY_REQUESTS, "请求过于频繁，请稍后再试"),
    INTERNAL_ERROR(50001, HttpStatus.INTERNAL_SERVER_ERROR, "服务内部错误");

    private final int code;
    private final HttpStatus status;
    private final String message;

    ErrorCode(int code, HttpStatus status, String message) {
        this.code = code;
        this.status = status;
        this.message = message;
    }

    public int code() { return code; }
    public HttpStatus status() { return status; }
    public String message() { return message; }
}

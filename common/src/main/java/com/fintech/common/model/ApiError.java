package com.fintech.common.model;

public class ApiError {
    public String code;
    public String message;
    public String requestId;

    public ApiError() {}

    public ApiError(String code, String message, String requestId) {
        this.code = code;
        this.message = message;
        this.requestId = requestId;
    }
}

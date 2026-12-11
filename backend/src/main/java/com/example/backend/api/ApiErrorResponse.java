package com.example.backend.api;

public record ApiErrorResponse(String error, String code) {
    public ApiErrorResponse(String error) {
        this(error, null);
    }
}

package com.smarthealthcare.integration;

import com.smarthealthcare.dto.ApiError;

public class ClinicalServiceException extends RuntimeException {
    private final ApiError error;

    public ClinicalServiceException(ApiError error) {
        super("Clinical service request failed");
        this.error = error;
    }

    public ApiError getError() { return error; }
}

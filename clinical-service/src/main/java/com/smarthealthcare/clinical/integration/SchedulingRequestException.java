package com.smarthealthcare.clinical.integration;

import com.smarthealthcare.dto.ApiError;

public class SchedulingRequestException extends RuntimeException {
    private final ApiError error;

    public SchedulingRequestException(ApiError error) {
        super("Scheduling authorization failed");
        this.error = error;
    }

    public ApiError getError() { return error; }
}

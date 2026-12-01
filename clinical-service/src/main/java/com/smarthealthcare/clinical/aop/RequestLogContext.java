package com.smarthealthcare.clinical.aop;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

import java.util.UUID;

@Component
@RequestScope
public class RequestLogContext {
    private final String requestId;

    public RequestLogContext(HttpServletRequest request) {
        String supplied = request.getHeader("X-Request-Id");
        String value;
        try { value = UUID.fromString(supplied).toString(); }
        catch (IllegalArgumentException | NullPointerException exception) { value = UUID.randomUUID().toString(); }
        requestId = value;
    }

    public String getRequestId() { return requestId; }
}

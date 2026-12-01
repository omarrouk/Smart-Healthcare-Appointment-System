package com.smarthealthcare.clinical.aop;

import com.smarthealthcare.clinical.exception.ResourceConflictException;
import com.smarthealthcare.clinical.integration.SchedulingRequestException;
import com.smarthealthcare.clinical.exception.ResourceNotFoundException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.concurrent.TimeUnit;

@Aspect
@Component
public class PrescriptionLoggingAspect {
    private static final Logger logger = LoggerFactory.getLogger("healthcare.prescriptions");
    private final RequestLogContext context;

    public PrescriptionLoggingAspect(RequestLogContext context) { this.context = context; }

    @Around("execution(* com.smarthealthcare.clinical.service.PrescriptionService.create(..)) || " +
            "execution(* com.smarthealthcare.clinical.service.PrescriptionService.update(..))")
    public Object log(ProceedingJoinPoint invocation) throws Throwable {
        String id = RequestContextHolder.getRequestAttributes() == null ? "none" : context.getRequestId();
        String operation = invocation.getSignature().getName();
        long start = System.nanoTime();
        logger.info("requestId={} operation={} outcome=ATTEMPT", id, operation);
        try {
            Object result = invocation.proceed();
            logger.info("requestId={} operation={} outcome=SUCCEEDED durationMs={}", id, operation, elapsed(start));
            return result;
        } catch (Throwable failure) {
            String outcome = failure instanceof SchedulingRequestException rejected ? switch (rejected.getError().status()) {
                case 400 -> "INVALID_REQUEST";
                case 403 -> "FORBIDDEN";
                case 404 -> "NOT_FOUND";
                case 409 -> "CONFLICT";
                default -> "FAILED";
            } : failure instanceof ResourceConflictException || failure instanceof OptimisticLockingFailureException
                    ? "CONFLICT" : failure instanceof AccessDeniedException ? "FORBIDDEN"
                    : failure instanceof ResourceNotFoundException ? "NOT_FOUND" : "FAILED";
            logger.warn("requestId={} operation={} outcome={} errorType={} durationMs={}", id, operation, outcome,
                    failure.getClass().getSimpleName(), elapsed(start));
            throw failure;
        }
    }

    private long elapsed(long start) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start); }
}

package com.smarthealthcare.clinical.security;

import com.smarthealthcare.security.ClinicalAuthorization.ClinicalProfile;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.context.SecurityContextHolder;

public record ClinicalActor(long userId, ClinicalProfile profile) {
    public static ClinicalActor current() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof ClinicalActor actor)) {
            throw new AuthenticationCredentialsNotFoundException("Authentication required");
        }
        return actor;
    }

    @Override
    public String toString() { return "ClinicalActor[redacted]"; }
}

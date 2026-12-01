package com.smarthealthcare.controller;

import com.smarthealthcare.security.ClinicalAccessService;
import com.smarthealthcare.security.ClinicalAuthorization.ClinicalContext;
import com.smarthealthcare.security.ClinicalAuthorization.ClinicalProfile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/clinical-access")
public class ClinicalAccessController {
    private final ClinicalAccessService access;

    public ClinicalAccessController(ClinicalAccessService access) { this.access = access; }

    @GetMapping("/profile")
    public ClinicalProfile profile() { return access.currentProfile(); }

    @GetMapping("/appointments/{id}")
    public ClinicalContext appointment(@PathVariable Long id) { return access.forAppointment(id); }

    @GetMapping("/patients/{id}")
    public ClinicalContext patient(@PathVariable Long id, @RequestParam(required = false) Long appointmentId) {
        return access.forPatient(id, appointmentId);
    }
}

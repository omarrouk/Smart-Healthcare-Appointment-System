package com.smarthealthcare.clinical.security;

import com.smarthealthcare.clinical.integration.SchedulingClient;
import com.smarthealthcare.entity.Role;
import com.smarthealthcare.security.ClinicalAuthorization;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.Objects;

@Service
public class RemoteClinicalAuthorization implements ClinicalAuthorization {
    private final SchedulingClient scheduling;

    public RemoteClinicalAuthorization(SchedulingClient scheduling) { this.scheduling = scheduling; }

    @Override
    @PreAuthorize("hasAnyRole('DOCTOR', 'PATIENT')")
    public ClinicalProfile currentProfile() { return ClinicalActor.current().profile(); }

    @Override
    @PreAuthorize("hasRole('DOCTOR')")
    public ClinicalContext forAppointment(Long appointmentId) {
        return validate(scheduling.appointment(ClinicalActor.current().userId(), appointmentId), null, appointmentId);
    }

    @Override
    @PreAuthorize("hasRole('DOCTOR')")
    public ClinicalContext forPatient(Long patientId, Long appointmentId) {
        return validate(scheduling.patient(ClinicalActor.current().userId(), patientId, appointmentId), patientId, appointmentId);
    }

    @Override
    @PreAuthorize("hasAnyRole('DOCTOR', 'PATIENT')")
    public void requireReader(Long doctorId, Long patientId) {
        var profile = currentProfile();
        if (!profile.id().equals(profile.role() == Role.DOCTOR ? doctorId : patientId)) {
            throw new AccessDeniedException("Access denied");
        }
    }

    @Override
    @PreAuthorize("hasRole('DOCTOR')")
    public void requireAuthor(Long doctorId) {
        if (!currentProfile().id().equals(doctorId)) throw new AccessDeniedException("Access denied");
    }

    private ClinicalContext validate(ClinicalContext context, Long patientId, Long appointmentId) {
        if (!Objects.equals(context.doctorId(), currentProfile().id()) || context.patientId() == null
                || context.patientId() < 1 || (patientId != null && !patientId.equals(context.patientId()))
                || !Objects.equals(appointmentId, context.appointmentId())) {
            throw new AccessDeniedException("Access denied");
        }
        return context;
    }
}

package com.smarthealthcare.security;

import com.smarthealthcare.entity.Role;

public interface ClinicalAuthorization {

    ClinicalProfile currentProfile();

    ClinicalContext forAppointment(Long appointmentId);

    ClinicalContext forPatient(Long patientId, Long appointmentId);

    void requireReader(Long doctorId, Long patientId);

    void requireAuthor(Long doctorId);

    record ClinicalProfile(Role role, Long id) {
    }

    record ClinicalContext(Long doctorId, Long patientId, Long appointmentId) {
    }
}

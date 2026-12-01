package com.smarthealthcare.controller;

import com.smarthealthcare.entity.*;
import com.smarthealthcare.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app.bootstrap.admin.enabled=false", "app.internal.service-key=test-scheduling-key"})
@AutoConfigureMockMvc
@Transactional
class InternalClinicalAccessIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private DoctorRepository doctors;
    @Autowired private PatientRepository patients;
    @Autowired private DoctorSlotRepository slots;
    @Autowired private AppointmentRepository appointments;
    private Doctor doctor;
    private Doctor otherDoctor;
    private Patient patient;
    private Appointment appointment;

    @BeforeEach
    void fixtures() {
        doctor = doctors.saveAndFlush(new Doctor(account(Role.DOCTOR), "Doctor", "Test"));
        otherDoctor = doctors.saveAndFlush(new Doctor(account(Role.DOCTOR), "Other doctor", "Test"));
        patient = patients.saveAndFlush(new Patient(account(Role.PATIENT), "Patient", null));
        var slot = slots.saveAndFlush(new DoctorSlot(doctor, Instant.parse("2035-01-01T10:00:00Z")));
        appointment = appointments.saveAndFlush(new Appointment(slot, patient));
    }

    @Test
    void requiresServiceCredentialsEvenWithPublicBasicAuth() throws Exception {
        mvc.perform(get("/internal/clinical-access/profile").with(httpBasic(doctor.getUser().getEmail(), "unused")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/clinical-access/profile").header("X-Service-Key", "wrong")
                        .header("X-Actor-Id", doctor.getUser().getId())).andExpect(status().isUnauthorized());
    }

    @Test
    void derivesTheRoleAndProfileFromTheStoredAccount() throws Exception {
        mvc.perform(internal("/internal/clinical-access/profile", doctor.getUser())
                        .header("X-Actor-Role", "ADMIN").header("X-Actor-Profile-Id", patient.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("DOCTOR"))
                .andExpect(jsonPath("$.id").value(doctor.getId()));
    }

    @Test
    void rejectsInvalidAndDisabledActors() throws Exception {
        mvc.perform(get("/internal/clinical-access/profile").header("X-Service-Key", "test-scheduling-key")
                        .header("X-Actor-Id", "not-an-id")).andExpect(status().isUnauthorized());
        doctor.getUser().setEnabled(false);
        users.saveAndFlush(doctor.getUser());
        mvc.perform(internal("/internal/clinical-access/profile", doctor.getUser())).andExpect(status().isUnauthorized());
    }

    @Test
    void adminDoesNotAcquireClinicalAccess() throws Exception {
        mvc.perform(internal("/internal/clinical-access/profile", account(Role.ADMIN))).andExpect(status().isForbidden());
    }

    @Test
    void onlyCompletedOwnedAppointmentsAuthorizeDocuments() throws Exception {
        String path = "/internal/clinical-access/appointments/" + appointment.getId();
        mvc.perform(internal(path, doctor.getUser())).andExpect(status().isConflict());
        appointment.complete();
        appointments.saveAndFlush(appointment);
        mvc.perform(internal(path, doctor.getUser())).andExpect(status().isOk())
                .andExpect(jsonPath("$.doctorId").value(doctor.getId()))
                .andExpect(jsonPath("$.patientId").value(patient.getId()))
                .andExpect(jsonPath("$.appointmentId").value(appointment.getId()));
        mvc.perform(internal(path, otherDoctor.getUser())).andExpect(status().isForbidden());
        mvc.perform(internal(path, patient.getUser())).andExpect(status().isForbidden());
    }

    @Test
    void checksPatientReferenceAndCompletedRelationship() throws Exception {
        String path = "/internal/clinical-access/patients/" + patient.getId();
        mvc.perform(internal(path, doctor.getUser())).andExpect(status().isForbidden());
        appointment.complete();
        appointments.saveAndFlush(appointment);
        mvc.perform(internal(path, doctor.getUser())).andExpect(status().isOk())
                .andExpect(jsonPath("$.appointmentId").doesNotExist());
        mvc.perform(internal("/internal/clinical-access/patients/999999", doctor.getUser())
                        .param("appointmentId", appointment.getId().toString())).andExpect(status().isBadRequest());
    }

    @Test
    void publicIdentityHeadersDoNotBypassBasicAuthentication() throws Exception {
        mvc.perform(get("/api/patients/me").header("X-Service-Key", "test-scheduling-key")
                        .header("X-Actor-Id", patient.getUser().getId())).andExpect(status().isUnauthorized());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder internal(String path, User actor) {
        return get(path).header("X-Service-Key", "test-scheduling-key").header("X-Actor-Id", actor.getId());
    }

    private User account(Role role) {
        return users.saveAndFlush(new User(UUID.randomUUID() + "@example.test", "unused-hash", role));
    }
}

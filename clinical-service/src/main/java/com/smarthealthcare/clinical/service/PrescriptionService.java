package com.smarthealthcare.clinical.service;

import com.smarthealthcare.document.Prescription;
import com.smarthealthcare.dto.CreatePrescriptionRequest;
import com.smarthealthcare.dto.PrescriptionResponse;
import com.smarthealthcare.dto.UpdatePrescriptionRequest;
import com.smarthealthcare.entity.Role;
import com.smarthealthcare.clinical.exception.ResourceConflictException;
import com.smarthealthcare.clinical.exception.ResourceNotFoundException;
import com.smarthealthcare.clinical.repository.PrescriptionRepository;
import com.smarthealthcare.security.ClinicalAuthorization;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

@Service
public class PrescriptionService {

    private final PrescriptionRepository prescriptions;
    private final ClinicalAuthorization access;

    public PrescriptionService(PrescriptionRepository prescriptions, ClinicalAuthorization access) {
        this.prescriptions = prescriptions;
        this.access = access;
    }

    @PreAuthorize("hasRole('DOCTOR')")
    public PrescriptionResponse create(CreatePrescriptionRequest request) {
        var context = access.forAppointment(request.appointmentId());
        var document = new Prescription(context.doctorId(), context.patientId(), context.appointmentId(),
                request.medicines(), request.notes());
        return toResponse(prescriptions.save(document));
    }

    @PreAuthorize("hasAnyRole('DOCTOR', 'PATIENT')")
    public List<PrescriptionResponse> getMine() {
        var profile = access.currentProfile();
        List<Prescription> documents = profile.role() == Role.DOCTOR
                ? prescriptions.findByDoctorIdOrderByCreatedAtDescIdDesc(profile.id())
                : prescriptions.findByPatientIdOrderByCreatedAtDescIdDesc(profile.id());
        return documents.stream().map(this::toResponse).toList();
    }

    @PreAuthorize("hasAnyRole('DOCTOR', 'PATIENT')")
    public PrescriptionResponse getById(String prescriptionId) {
        var document = findDocument(prescriptionId);
        access.requireReader(document.getDoctorId(), document.getPatientId());
        return toResponse(document);
    }

    @PreAuthorize("hasRole('DOCTOR')")
    public PrescriptionResponse update(String prescriptionId, UpdatePrescriptionRequest request) {
        var document = findDocument(prescriptionId);
        access.requireAuthor(document.getDoctorId());
        if (!Objects.equals(request.version(), document.getVersion())) {
            throw new ResourceConflictException("Document changed; reload it before updating");
        }
        document.updateDetails(request.medicines(), request.notes());
        return toResponse(prescriptions.save(document));
    }

    private Prescription findDocument(String prescriptionId) {
        return prescriptions.findById(prescriptionId)
                .orElseThrow(() -> new ResourceNotFoundException("Prescription not found"));
    }

    private PrescriptionResponse toResponse(Prescription document) {
        return new PrescriptionResponse(document.getId(), document.getDoctorId(), document.getPatientId(),
                document.getAppointmentId(), document.getMedicines(), document.getNotes(),
                document.getCreatedAt(), document.getUpdatedAt(), document.getVersion());
    }
}

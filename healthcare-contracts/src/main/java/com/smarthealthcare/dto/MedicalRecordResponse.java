package com.smarthealthcare.dto;

import com.smarthealthcare.document.Medicine;

import java.time.Instant;
import java.util.List;

public record MedicalRecordResponse(
        String id,
        Long doctorId,
        Long patientId,
        Long appointmentId,
        List<Medicine> medicines,
        String notes,
        List<String> labResults,
        Instant createdAt,
        Instant updatedAt,
        Long version) {

    @Override
    public String toString() {
        return "MedicalRecordResponse[id=" + id + ", version=" + version + "]";
    }
}

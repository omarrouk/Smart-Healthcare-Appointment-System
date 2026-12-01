package com.smarthealthcare.dto;

import com.smarthealthcare.document.Medicine;

import java.time.Instant;
import java.util.List;

public record PrescriptionResponse(
        String id,
        Long doctorId,
        Long patientId,
        Long appointmentId,
        List<Medicine> medicines,
        String notes,
        Instant createdAt,
        Instant updatedAt,
        Long version) {

    @Override
    public String toString() {
        return "PrescriptionResponse[id=" + id + ", version=" + version + "]";
    }
}

package com.smarthealthcare.integration;

import com.smarthealthcare.aop.RequestLogContext;
import com.smarthealthcare.dto.ApiError;
import com.smarthealthcare.dto.CreateMedicalRecordRequest;
import com.smarthealthcare.dto.CreatePrescriptionRequest;
import com.smarthealthcare.dto.MedicalRecordResponse;
import com.smarthealthcare.dto.PrescriptionResponse;
import com.smarthealthcare.dto.UpdateMedicalRecordRequest;
import com.smarthealthcare.dto.UpdatePrescriptionRequest;
import com.smarthealthcare.security.CurrentUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriUtils;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

@Service
public class ClinicalServiceClient {
    private final RestClient client;
    private final CurrentUser currentUser;
    private final RequestLogContext logContext;

    public ClinicalServiceClient(RestClient.Builder builder, CurrentUser currentUser, RequestLogContext logContext,
                                 @Value("${app.clinical.service-url}") String url,
                                 @Value("${app.clinical.service-key}") String key) {
        this.currentUser = currentUser;
        this.logContext = logContext;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(20));
        client = builder.baseUrl(url).requestFactory(factory)
                .defaultHeader("X-Service-Key", key).build();
    }

    public PrescriptionResponse createPrescription(CreatePrescriptionRequest request) {
        return exchange(HttpMethod.POST, "/prescriptions", request, new ParameterizedTypeReference<>() {});
    }

    public List<PrescriptionResponse> prescriptions() {
        return exchange(HttpMethod.GET, "/prescriptions/me", null, new ParameterizedTypeReference<>() {});
    }

    public PrescriptionResponse prescription(String id) {
        return exchange(HttpMethod.GET, "/prescriptions/" + UriUtils.encodePathSegment(id, StandardCharsets.UTF_8), null, new ParameterizedTypeReference<>() {});
    }

    public PrescriptionResponse updatePrescription(String id, UpdatePrescriptionRequest request) {
        return exchange(HttpMethod.PUT, "/prescriptions/" + UriUtils.encodePathSegment(id, StandardCharsets.UTF_8), request, new ParameterizedTypeReference<>() {});
    }

    public MedicalRecordResponse createRecord(CreateMedicalRecordRequest request) {
        return exchange(HttpMethod.POST, "/medical-records", request, new ParameterizedTypeReference<>() {});
    }

    public List<MedicalRecordResponse> records() {
        return exchange(HttpMethod.GET, "/medical-records/me", null, new ParameterizedTypeReference<>() {});
    }

    public MedicalRecordResponse record(String id) {
        return exchange(HttpMethod.GET, "/medical-records/" + UriUtils.encodePathSegment(id, StandardCharsets.UTF_8), null, new ParameterizedTypeReference<>() {});
    }

    public MedicalRecordResponse updateRecord(String id, UpdateMedicalRecordRequest request) {
        return exchange(HttpMethod.PUT, "/medical-records/" + UriUtils.encodePathSegment(id, StandardCharsets.UTF_8), request, new ParameterizedTypeReference<>() {});
    }

    private <T> T exchange(HttpMethod method, String path, Object body, ParameterizedTypeReference<T> type) {
        Long userId = currentUser.get().getId();
        try {
            var request = client.method(method).uri("/internal/clinical" + path)
                    .header("X-Actor-Id", userId.toString())
                    .header("X-Request-Id", logContext.getRequestId());
            if (body != null) request.body(body);
            T result = request.retrieve().body(type);
            if (result == null) throw unavailable();
            return result;
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 400 || status == 401 || status == 403 || status == 404 || status == 409) {
                try {
                    ApiError error = exception.getResponseBodyAs(ApiError.class);
                    if (error != null && error.status() == status) throw new ClinicalServiceException(error);
                } catch (RestClientException ignored) {
                    throw unavailable();
                }
            }
            throw unavailable();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    private ClinicalServiceException unavailable() {
        return new ClinicalServiceException(ApiError.of(HttpStatus.SERVICE_UNAVAILABLE,
                "Clinical service is temporarily unavailable", ""));
    }
}

package com.smarthealthcare.clinical.integration;

import com.smarthealthcare.dto.ApiError;
import com.smarthealthcare.entity.Role;
import com.smarthealthcare.security.ClinicalAuthorization.ClinicalContext;
import com.smarthealthcare.security.ClinicalAuthorization.ClinicalProfile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;

@Component
public class SchedulingClient {
    private final RestClient client;

    public SchedulingClient(RestClient.Builder builder, @Value("${clinical.scheduling-url}") String url,
                            @Value("${clinical.scheduling-key}") String key) {
        if (key.isBlank()) throw new IllegalArgumentException("SCHEDULING_SERVICE_KEY is required");
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(10));
        client = builder.baseUrl(url).requestFactory(factory).defaultHeader("X-Service-Key", key).build();
    }

    public ClinicalProfile profile(long actorId) {
        var profile = get(actorId, "/internal/clinical-access/profile", ClinicalProfile.class);
        if (profile.id() == null || profile.id() < 1 ||
                (profile.role() != Role.DOCTOR && profile.role() != Role.PATIENT)) throw unavailable();
        return profile;
    }

    public ClinicalContext appointment(long actorId, Long id) {
        return get(actorId, "/internal/clinical-access/appointments/" + id, ClinicalContext.class);
    }

    public ClinicalContext patient(long actorId, Long id, Long appointmentId) {
        return get(actorId, "/internal/clinical-access/patients/" + id +
                (appointmentId == null ? "" : "?appointmentId=" + appointmentId), ClinicalContext.class);
    }

    private <T> T get(long actorId, String path, Class<T> type) {
        try {
            T result = client.get().uri(path).header("X-Actor-Id", Long.toString(actorId)).retrieve().body(type);
            if (result == null) throw unavailable();
            return result;
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 400 || status == 401 || status == 403 || status == 404 || status == 409) {
                try {
                    ApiError error = exception.getResponseBodyAs(ApiError.class);
                    if (error != null && error.status() == status) throw new SchedulingRequestException(error);
                } catch (RestClientException ignored) {
                    throw unavailable();
                }
            }
            throw unavailable();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    private SchedulingRequestException unavailable() {
        return new SchedulingRequestException(ApiError.of(HttpStatus.SERVICE_UNAVAILABLE,
                "Scheduling authorization is temporarily unavailable", ""));
    }
}

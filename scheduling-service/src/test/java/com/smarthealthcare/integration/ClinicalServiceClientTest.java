package com.smarthealthcare.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthealthcare.aop.RequestLogContext;
import com.smarthealthcare.entity.User;
import com.smarthealthcare.security.CurrentUser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClinicalServiceClientTest {
    private HttpServer server;
    private ClinicalServiceClient client;
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<String> response = new AtomicReference<>("[]");
    private final AtomicReference<String> actor = new AtomicReference<>();
    private final AtomicReference<String> key = new AtomicReference<>();
    private final AtomicReference<String> trace = new AtomicReference<>();

    @BeforeEach
    void provider() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/clinical", exchange -> {
            actor.set(exchange.getRequestHeaders().getFirst("X-Actor-Id"));
            key.set(exchange.getRequestHeaders().getFirst("X-Service-Key"));
            trace.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            byte[] data = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        });
        server.start();
        var current = mock(CurrentUser.class);
        var user = mock(User.class);
        when(user.getId()).thenReturn(42L);
        when(current.get()).thenReturn(user);
        var log = mock(RequestLogContext.class);
        when(log.getRequestId()).thenReturn("request-trace");
        client = new ClinicalServiceClient(RestClient.builder(), current, log,
                "http://127.0.0.1:" + server.getAddress().getPort(), "test-clinical-key");
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void forwardsServerDerivedIdentityAndTraceWithoutAccountCredentials() {
        assertThat(client.prescriptions()).isEmpty();
        assertThat(actor.get()).isEqualTo("42");
        assertThat(key.get()).isEqualTo("test-clinical-key");
        assertThat(trace.get()).isEqualTo("request-trace");
    }

    @Test
    void preservesExpectedClinicalConflicts() {
        status.set(409);
        response.set("{\"status\":409,\"error\":\"Conflict\",\"message\":\"Document changed; reload it before updating\",\"path\":\"/internal/clinical/prescriptions/x\",\"fieldErrors\":{}}");
        assertThatThrownBy(() -> client.prescription("x")).isInstanceOfSatisfying(ClinicalServiceException.class,
                error -> assertThat(error.getError().status()).isEqualTo(409));
    }

    @Test
    void providerErrorsDoNotExposeInternalDetails() {
        status.set(500);
        response.set("PRIVATE-provider-diagnostic");
        assertThatThrownBy(() -> client.records()).isInstanceOfSatisfying(ClinicalServiceException.class, error -> {
            assertThat(error.getError().status()).isEqualTo(503);
            assertThat(error.getError().message()).doesNotContain("PRIVATE");
        });
    }

    @Test
    void stoppedServiceFailsClosed() {
        server.stop(0);
        assertThatThrownBy(() -> client.records()).isInstanceOfSatisfying(ClinicalServiceException.class,
                error -> assertThat(error.getError().status()).isEqualTo(503));
    }
}

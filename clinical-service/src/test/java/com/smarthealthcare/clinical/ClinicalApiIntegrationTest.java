package com.smarthealthcare.clinical;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smarthealthcare.clinical.repository.PrescriptionRepository;
import com.smarthealthcare.clinical.repository.MedicalRecordRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"clinical.service-key=test-clinical-key", "clinical.scheduling-key=test-scheduling-key"})
@AutoConfigureMockMvc
class ClinicalApiIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long DOCTOR = 8_000_000_000L + (System.nanoTime() & 0xfffffff);
    private static final long PATIENT = DOCTOR + 1;
    private static final AtomicInteger callbackStatus = new AtomicInteger(200);
    private static final AtomicInteger callbackCalls = new AtomicInteger();
    private static final AtomicReference<String> callbackKey = new AtomicReference<>();
    private static HttpServer scheduling;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private MedicalRecordRepository records;
    @Autowired private org.springframework.data.mongodb.core.MongoTemplate mongo;
    private final List<String> ownedPrescriptions = new CopyOnWriteArrayList<>();
    private final List<String> ownedRecords = new CopyOnWriteArrayList<>();

    @DynamicPropertySource
    static void scheduling(DynamicPropertyRegistry registry) throws Exception {
        scheduling = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        scheduling.createContext("/internal/clinical-access", exchange -> {
            callbackCalls.incrementAndGet();
            callbackKey.set(exchange.getRequestHeaders().getFirst("X-Service-Key"));
            String actor = exchange.getRequestHeaders().getFirst("X-Actor-Id");
            String path = exchange.getRequestURI().getPath();
            int status = callbackStatus.get();
            Object body = null;
            if (!"test-scheduling-key".equals(callbackKey.get())) status = 401;
            if ("6".equals(actor)) status = 401;
            if ("5".equals(actor)) status = 403;
            if (status == 200 && path.endsWith("/profile")) {
                body = Map.of("role", ("2".equals(actor) || "4".equals(actor)) ? "PATIENT" : "DOCTOR",
                        "id", switch (actor) { case "1" -> DOCTOR; case "2" -> PATIENT;
                            case "3" -> DOCTOR + 2; default -> PATIENT + 2; });
            } else if (status == 200) {
                if (!"1".equals(actor)) status = 403;
                else if (path.endsWith("/102") || "appointmentId=102".equals(exchange.getRequestURI().getQuery())) status = 409;
                else if (path.endsWith("/999")) status = 404;
                else if (path.contains("/patients/") && !path.endsWith("/" + PATIENT)) status = 400;
                else {
                    var context = new LinkedHashMap<String,Object>();
                    context.put("doctorId", DOCTOR); context.put("patientId", PATIENT);
                    context.put("appointmentId", path.contains("/appointments/") || exchange.getRequestURI().getQuery() != null ? 101 : null);
                    body = context;
                }
            }
            if (status != 200) body = Map.of("status", status, "error", "Rejected",
                    "message", status == 409 ? "Clinical documents require a completed appointment" : "Access denied", "fieldErrors", Map.of());
            byte[] data = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        });
        scheduling.start();
        registry.add("clinical.scheduling-url", () -> "http://127.0.0.1:" + scheduling.getAddress().getPort());
    }

    @BeforeEach
    void reset() { callbackStatus.set(200); callbackCalls.set(0); }

    @AfterEach
    void cleanupOnlyOwnedDocuments() {
        ownedPrescriptions.forEach(prescriptions::deleteById);
        ownedRecords.forEach(records::deleteById);
    }

    @AfterAll
    static void stop() { scheduling.stop(0); }

    @ParameterizedTest
    @ValueSource(strings = {"prescriptions", "medical-records"})
    void createsDocumentsAndEnforcesReaderOwnership(String kind) throws Exception {
        JsonNode document = create(kind);
        String path = path(kind, document.get("id").asText());
        mvc.perform(auth(get(path), 1)).andExpect(status().isOk());
        mvc.perform(auth(get(path), 2)).andExpect(status().isOk());
        mvc.perform(auth(get(path), 3)).andExpect(status().isForbidden());
        mvc.perform(auth(get(path), 4)).andExpect(status().isForbidden());
        mvc.perform(auth(get(path(kind,"me")), 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(document.get("id").asText()));
        assertThat(callbackKey.get()).isEqualTo("test-scheduling-key");
    }

    @ParameterizedTest
    @ValueSource(strings = {"prescriptions", "medical-records"})
    void preservesVersionChecksAndAuthorOwnership(String kind) throws Exception {
        JsonNode document = create(kind);
        String path = path(kind, document.get("id").asText());
        var update = updateBody(document.get("version").asLong(), "Updated notes");
        mvc.perform(auth(put(path), 2).contentType(MediaType.APPLICATION_JSON).content(update.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(auth(put(path), 3).contentType(MediaType.APPLICATION_JSON).content(update.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(auth(put(path), 1).contentType(MediaType.APPLICATION_JSON).content(update.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.notes").value("Updated notes"));
        mvc.perform(auth(put(path), 1).contentType(MediaType.APPLICATION_JSON).content(update.toString()))
                .andExpect(status().isConflict());
    }

    @ParameterizedTest
    @ValueSource(strings = {"prescriptions", "medical-records"})
    void competingUpdatesCannotBothSucceed(String kind) throws Exception {
        JsonNode document = create(kind);
        String path = path(kind, document.get("id").asText());
        long version = document.get("version").asLong();
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i=0; i<2; i++) {
                String body = updateBody(version, "Concurrent update " + i).toString();
                results.add(executor.submit(() -> { start.await(); return mvc.perform(auth(put(path), 1)
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus(); }));
            }
            start.countDown();
            assertThat(List.of(results.get(0).get(15, TimeUnit.SECONDS), results.get(1).get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally { executor.shutdownNow(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"prescriptions", "medical-records"})
    void incompleteAppointmentsAndProviderOutagesDoNotCreateDocuments(String kind) throws Exception {
        var body = createBody(); body.put("appointmentId",102);
        mvc.perform(auth(post(path(kind,"")), 1).contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isConflict());
        callbackStatus.set(503);
        mvc.perform(auth(post(path(kind,"")), 1).contentType(MediaType.APPLICATION_JSON).content(createBody().toString()))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void requiresServiceKeyBeforeCheckingActorIdentity() throws Exception {
        mvc.perform(get(path("prescriptions","me")).header("X-Actor-Id","1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(path("prescriptions","me")).header("X-Service-Key","wrong").header("X-Actor-Id","1"))
                .andExpect(status().isUnauthorized());
        assertThat(callbackCalls.get()).isZero();
    }

    @Test
    void validatesDisabledAccountsAndDoesNotTrustRoleHeaders() throws Exception {
        mvc.perform(auth(get(path("prescriptions","me")), 6)).andExpect(status().isUnauthorized());
        mvc.perform(auth(get(path("prescriptions","me")), 5)).andExpect(status().isForbidden());
        mvc.perform(auth(post(path("prescriptions","")), 2).header("X-Actor-Role","DOCTOR")
                        .contentType(MediaType.APPLICATION_JSON).content(createBody().toString()))
                .andExpect(status().isForbidden());
    }

    @Test
    void validatesNestedClinicalFieldsAndRejectsUnknownRoutes() throws Exception {
        var body = createBody(); body.withArray("medicines").removeAll().addObject().put("name", " ").put("dosage", " ");
        mvc.perform(auth(post(path("prescriptions","")), 1).contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors['medicines[0].name']").exists());
        mvc.perform(auth(get("/api/prescriptions"), 1)).andExpect(status().isForbidden());
    }

    @Test
    void prescriptionLoggingDoesNotExposeClinicalContent() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger("healthcare.prescriptions");
        var appender = new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        String trace = UUID.randomUUID().toString();
        try {
            var response = mvc.perform(auth(post(path("prescriptions","")),1).header("X-Request-Id",trace)
                            .contentType(MediaType.APPLICATION_JSON).content(createBody().toString()))
                    .andExpect(status().isCreated()).andReturn().getResponse();
            JsonNode document=mapper.readTree(response.getContentAsString());ownedPrescriptions.add(document.get("id").asText());
            assertThat(appender.list).hasSize(2).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).contains(trace).doesNotContain("PRIVATE-", "test-clinical-key");
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally { logger.detachAppender(appender);appender.stop(); }
    }

    @Test
    void readsExistingMongoTypeMetadataWithoutADataRewrite() throws Exception {
        var id = new org.bson.types.ObjectId();
        var legacy = new org.bson.Document("_id", id).append("_class", "com.smarthealthcare.document.Prescription")
                .append("doctorId", DOCTOR).append("patientId", PATIENT).append("appointmentId", 101L)
                .append("notes", "Legacy synthetic notes").append("version", 0L)
                .append("createdAt", new java.util.Date()).append("updatedAt", new java.util.Date())
                .append("medicines", List.of(new org.bson.Document("name", "Synthetic medicine").append("dosage", "Synthetic dosage")));
        mongo.getCollection("prescriptions").insertOne(legacy);
        ownedPrescriptions.add(id.toHexString());
        mvc.perform(auth(get(path("prescriptions", id.toHexString())), 2))
                .andExpect(status().isOk()).andExpect(jsonPath("$.notes").value("Legacy synthetic notes"));
        assertThat(mongo.getCollection("prescriptions").find(new org.bson.Document("_id", id)).first().getString("_class"))
                .isEqualTo("com.smarthealthcare.document.Prescription");
    }

    private JsonNode create(String kind) throws Exception {
        var response=mvc.perform(auth(post(path(kind,"")),1).contentType(MediaType.APPLICATION_JSON)
                        .content(createBody().toString())).andExpect(status().isCreated()).andReturn().getResponse();
        JsonNode document=mapper.readTree(response.getContentAsString());
        (kind.equals("prescriptions")?ownedPrescriptions:ownedRecords).add(document.get("id").asText());
        return document;
    }

    private ObjectNode createBody() {
        var body=updateBody(0,"PRIVATE-NOTES-"+UUID.randomUUID());
        body.remove("version");body.put("appointmentId",101);body.put("patientId",PATIENT);return body;
    }

    private ObjectNode updateBody(long version,String notes) {
        var body=mapper.createObjectNode().put("version",version).put("notes",notes);
        body.putArray("medicines").addObject().put("name","PRIVATE-MEDICINE").put("dosage","PRIVATE-DOSAGE");
        body.putArray("labResults");return body;
    }

    private String path(String kind,String id) { return "/internal/clinical/"+kind+(id.isEmpty()?"":"/"+id); }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder auth(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,long actor) {
        return request.header("X-Service-Key","test-clinical-key").header("X-Actor-Id",actor);
    }
}

package zw.co.zimedis.core.pilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "zimedis.booking.live-enabled=true")
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "ZIMEDIS_TEST_POSTGIS", matches = "true")
@DirtiesContext
@Sql({"/discovery-fixture.sql", "/booking-fixture.sql", "/pilot-fixture.sql"})
class PilotTests {
    private static final String BASE = "/api/v1/pilot";
    private static final String LEARNING = BASE + "/learning";
    private static final String FACILITY = "00000000-0000-0000-0000-00000000002";
    private static final String OFFERING = "00000000-0000-0000-0000-00000000010";
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(
        DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));

    @Autowired MockMvc api;
    @Autowired JdbcClient db;
    @Autowired ObjectMapper json;
    @Autowired PilotGate gate;
    @Autowired TransactionTemplate tx;
    @MockitoBean JwtDecoder decoder;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.start();
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @AfterAll
    static void stopDatabase() {
        DATABASE.stop();
    }

    @Test
    void onlyApprovedCohortCanLaunchAndPausePreservesExistingRequests() throws Exception {
        var authority = identity("release-reviewer", "2");
        var operator = identity("pilot-operator", "2");
        var provider = identity("receptionist", "2");
        var foreign = identity("foreign-provider", "2");
        var patient = identity("pilot-patient", "1");
        String request = """
            {"offeringId":"%s","preferredStart":"%s","policyVersion":1}
            """.formatted(OFFERING + "1", Instant.now().plus(3, ChronoUnit.DAYS));
        api.perform(get(BASE + "/status")).andExpect(status().isOk()).andExpect(jsonPath("$.phase").value("PREPARATION"));
        api.perform(get("/api/v1/search")).andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(0)));
        api.perform(get(BASE + "/operations").with(patient)).andExpect(status().isForbidden());
        api.perform(get(BASE + "/cohort").with(operator)).andExpect(status().isOk()).andExpect(jsonPath("$.facilities", hasSize(2)));
        command(operator, "START_PREVIEW", null, Map.of()).andExpect(status().isForbidden());
        command(authority, "START_PREVIEW", null, Map.of()).andExpect(status().isConflict());
        book(patient, request).andExpect(status().isConflict());
        apply(provider, FACILITY + "1").andExpect(status().isConflict());
        command(authority, "CONFIGURE", null, configuration(false)).andExpect(status().isNoContent());
        apply(foreign, FACILITY + "1").andExpect(status().isConflict());
        apply(provider, FACILITY + "1").andExpect(status().isNoContent());
        command(authority, "APPROVE_FACILITY", FACILITY + "3", Map.of()).andExpect(status().isConflict());
        command(authority, "APPROVE_FACILITY", FACILITY + "1", Map.of()).andExpect(status().isNoContent());
        command(authority, "APPROVE_OFFERING", OFFERING + "2", Map.of()).andExpect(status().isConflict());
        command(authority, "APPROVE_OFFERING", OFFERING + "1", Map.of()).andExpect(status().isNoContent());
        api.perform(get(BASE + "/provider").with(provider)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].application").value("APPROVED"));
        for (String check : db.sql("SELECT code FROM pilot_readiness_check").query(String.class).list()) {
            command(authority, "REVIEW_CHECK", check, Map.of("passed", true)).andExpect(status().isNoContent());
        }
        command(authority, "OPEN_REQUESTS", null, Map.of()).andExpect(status().isConflict());
        command(authority, "START_PREVIEW", null, Map.of()).andExpect(status().isNoContent());
        api.perform(get(BASE + "/status")).andExpect(status().isOk()).andExpect(jsonPath("$.booking").value(false));
        api.perform(get("/api/v1/search")).andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(1)));
        api.perform(get("/api/v1/service-offerings/" + OFFERING + "1")).andExpect(status().isOk())
            .andExpect(jsonPath("$.offering.latitude").doesNotExist());
        api.perform(get("/api/v1/service-offerings/" + OFFERING + "2")).andExpect(status().isNotFound());
        api.perform(get("/api/v1/search").param("radiusKm", "5").param("latitude", "-17").param("longitude", "31"))
            .andExpect(status().isBadRequest());
        book(patient, request).andExpect(status().isConflict());
        command(authority, "APPROVE_FACILITY", FACILITY + "2", Map.of()).andExpect(status().isNoContent());
        command(authority, "APPROVE_OFFERING", OFFERING + "2", Map.of()).andExpect(status().isNoContent());
        command(authority, "CONFIGURE", null, configuration(true)).andExpect(status().isNoContent());
        api.perform(get("/api/v1/search")).andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(2)))
            .andExpect(jsonPath("$.results[0].offering.latitude").isNumber());
        var compare = post("/api/v1/comparisons").contentType("application/json")
            .content("{\"offeringIds\":[\"%s1\",\"%s2\"]}".formatted(OFFERING, OFFERING));
        api.perform(compare).andExpect(status().isOk());
        db.sql("UPDATE public_directory_release SET service_name='Updated consultation' WHERE offering_id=cast(:id as uuid)")
            .param("id", OFFERING + "2").update();
        api.perform(compare).andExpect(status().isNotFound());
        command(authority, "APPROVE_OFFERING", OFFERING + "2", Map.of()).andExpect(status().isNoContent());
        command(authority, "OPEN_REQUESTS", null, Map.of()).andExpect(status().isNoContent());
        api.perform(get(BASE + "/status")).andExpect(status().isOk()).andExpect(jsonPath("$.phase").value("OPEN"))
            .andExpect(jsonPath("$.booking").value(true)).andExpect(jsonPath("$.messaging").value(true));
        api.perform(get("/api/v1/booking/offerings/" + OFFERING + "2" + "/slots").with(patient)).andExpect(status().isConflict());
        String appointment = json.readTree(book(patient, request).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PENDING")).andReturn().getResponse().getContentAsString()).path("id").asText();
        exerciseLearning(authority, operator, patient, provider, foreign, appointment);
        assertMessageCap();
        command(authority, "CONTINUE", null, Map.of()).andExpect(status().isConflict());
        command(operator, "DAILY_REVIEW", null, Map.of("review", Map.of(
            "dataAccuracy", "Synthetic listings reviewed", "searchAndBooking", "Synthetic search and booking smoke",
            "deliveryAndSupport", "Synthetic provider support checked", "incidentsAndFeedback", "Synthetic feedback recorded")))
            .andExpect(status().isNoContent());
        LocalDate due = db.sql("SELECT (clock_timestamp() AT TIME ZONE 'Africa/Harare')::date + 1").query(LocalDate.class).single();
        command(operator, "REPORT_INCIDENT", "Synthetic pilot issue", Map.of("owner", "Pilot support", "dueOn", due.toString()))
            .andExpect(status().isNoContent());
        command(authority, "CONTINUE", null, Map.of()).andExpect(status().isConflict());
        String incident = db.sql("SELECT id FROM pilot_incident").query(UUID.class).single().toString();
        command(operator, "ACCEPT_INCIDENT", incident, Map.of()).andExpect(status().isForbidden());
        command(authority, "ACCEPT_INCIDENT", incident, Map.of()).andExpect(status().isNoContent());
        command(authority, "CONTINUE", null, Map.of()).andExpect(status().isNoContent());
        command(operator, "PAUSE", null, Map.of()).andExpect(status().isNoContent());
        book(patient, request).andExpect(status().isConflict());
        api.perform(get("/api/v1/search")).andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(0)));
        api.perform(get("/api/v1/booking/appointments/" + appointment).with(patient)).andExpect(status().isOk());
        command(authority, "START_PREVIEW", null, Map.of()).andExpect(status().isNoContent());
        command(authority, "REVIEW_CHECK", "RECOVERY_AND_ROLLBACK", Map.of("passed", false)).andExpect(status().isNoContent());
        api.perform(get(BASE + "/status")).andExpect(status().isOk()).andExpect(jsonPath("$.phase").value("PAUSED"));
    }

    private void exerciseLearning(RequestPostProcessor authority, RequestPostProcessor operator, RequestPostProcessor patient,
                                  RequestPostProcessor provider, RequestPostProcessor foreign, String appointment) throws Exception {
        var measured = api.perform(get("/api/v1/search").param("measure", "true").param("facility", "Example Clinic 1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(1))).andReturn();
        String journey = json.readTree(measured.getResponse().getContentAsString()).path("journey").asText();
        api.perform(get("/api/v1/service-offerings/" + OFFERING + "2").param("journey", journey)).andExpect(status().isOk());
        api.perform(get(LEARNING + "/dashboard").with(operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.metrics.searches_opening_profile").value(0));
        for (int i = 0; i < 2; i++) {
            api.perform(get("/api/v1/service-offerings/" + OFFERING + "1").param("journey", journey)).andExpect(status().isOk());
        }
        api.perform(get("/api/v1/search").param("measure", "true").param("facility", "Unlisted test clinic"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(0)));
        api.perform(get(LEARNING + "/dashboard").with(patient)).andExpect(status().isForbidden());
        learning(patient, "/feedback", Map.of("audience", "PATIENT", "topic", "SEARCH", "experience", "DIFFICULT"))
            .andExpect(status().isNoContent());
        learning(patient, "/feedback", Map.of("audience", "PATIENT", "topic", "SEARCH", "experience", "EASY"))
            .andExpect(status().isNoContent());
        var providerFeedback = Map.of("audience", "PROVIDER", "topic", "BOOKING", "experience", "MIXED");
        learning(foreign, "/feedback", providerFeedback).andExpect(status().isForbidden());
        learning(provider, "/feedback", providerFeedback).andExpect(status().isNoContent());
        api.perform(post("/api/v1/booking/appointments/" + appointment + "/provider-action").with(provider)
            .contentType("application/json").content("{\"action\":\"CONFIRM\",\"version\":0}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));
        String day = db.sql("SELECT (clock_timestamp() AT TIME ZONE 'Africa/Harare')::date").query(LocalDate.class).single().toString();
        learning(operator, "/observation", Map.of("day", day, "supportContacts", 2, "supportMinutes", 12,
            "uptimeUp", 9, "uptimeSamples", 10, "evidence", "Synthetic monitor and support log")).andExpect(status().isNoContent());
        api.perform(get(LEARNING + "/dashboard").param("start", day).param("end", day).with(operator))
            .andExpect(status().isOk()).andExpect(jsonPath("$.metrics.measured_searches").value(2))
            .andExpect(jsonPath("$.metrics.empty_searches").value(1))
            .andExpect(jsonPath("$.metrics.searches_opening_profile").value(1))
            .andExpect(jsonPath("$.metrics.booking_requests").value(1)).andExpect(jsonPath("$.metrics.confirmed_requests").value(1))
            .andExpect(jsonPath("$.metrics.responded_requests").value(1)).andExpect(jsonPath("$.metrics.support_minutes").value(12))
            .andExpect(jsonPath("$.metrics.uptime_up_samples").value(9)).andExpect(jsonPath("$.feedback", hasSize(2)))
            .andExpect(jsonPath("$.feedback[0].experience").value("EASY")).andExpect(jsonPath("$.feedback[0].responses").value(1));
        Map<String, String> scale = Map.of("outcome", "SCALE", "start", day, "end", day, "evidence", "Synthetic analysis");
        learning(operator, "/decisions", scale).andExpect(status().isConflict());
        learning(operator, "/assurance", Map.of("securityReview", "Security test", "privacyReview", "Privacy review",
            "restoreExercise", "Restore test", "riskRegister", "Risks", "dpia", "DPIA note", "threatModel", "Threat analysis",
            "procedures", "Operating notes")).andExpect(status().isNoContent());
        for (String category : List.of("DATA_QUALITY", "PROVIDER_OPERATIONS", "RANKING")) {
            learning(operator, "/improvements", Map.of("category", category, "summary", "Synthetic " + category, "owner", "Pilot team",
                "dueOn", day, "evidence", "Sample finding")).andExpect(status().isNoContent());
            UUID item = db.sql("SELECT id FROM pilot_improvement WHERE category=:category").param("category", category).query(UUID.class).single();
            learning(operator, "/improvements/" + item + "/verify", Map.of("evidence", "Synthetic acceptance evidence"))
                .andExpect(status().isNoContent());
        }
        UUID ranking = db.sql("SELECT id FROM pilot_improvement WHERE category='RANKING'").query(UUID.class).single();
        var tuning = Map.of("serviceId", "00000000-0000-0000-0000-000000000011", "currency", "USD",
            "feeType", "INITIAL", "upperAmount", 200, "improvementId", ranking.toString(), "evidence", "Observed sample price range");
        learning(operator, "/ranking", tuning).andExpect(status().isForbidden());
        learning(authority, "/ranking", tuning).andExpect(status().isNoContent());
        var comparison = post("/api/v1/comparisons").contentType("application/json")
            .content("{\"offeringIds\":[\"%s1\",\"%s2\"]}".formatted(OFFERING, OFFERING));
        api.perform(comparison).andExpect(status().isOk()).andExpect(jsonPath("$.policyVersion").value("1.1"))
            .andExpect(jsonPath("$.priceUpperBound").value(200));
        learning(authority, "/ranking/1.0/activate", Map.of("evidence", "Synthetic rollback"))
            .andExpect(status().isNoContent());
        api.perform(comparison).andExpect(status().isOk()).andExpect(jsonPath("$.policyVersion").value("1.0"))
            .andExpect(jsonPath("$.priceUpperBound").value(100));
        learning(operator, "/decisions", scale).andExpect(status().isNoContent());
        UUID decision = db.sql("SELECT id FROM pilot_learning_decision").query(UUID.class).single();
        String sign = "/decisions/" + decision + "/sign";
        learning(operator, sign, Map.of("evidence", "Synthetic business sign-off")).andExpect(status().isNoContent());
        learning(operator, sign, Map.of("evidence", "Synthetic duplicate")).andExpect(status().isConflict());
        learning(authority, sign, Map.of("evidence", "Synthetic product sign-off")).andExpect(status().isNoContent());
        api.perform(get(LEARNING + "/dashboard").with(operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.decisions[0].decided_at").exists())
            .andExpect(jsonPath("$.decisions[0].signed_business").value(true)).andExpect(jsonPath("$.decisions[0].signed_product").value(true));
        api.perform(get(BASE + "/status")).andExpect(status().isOk()).andExpect(jsonPath("$.phase").value("OPEN"));
    }

    private ResultActions learning(RequestPostProcessor actor, String path, Map<String, ?> body) throws Exception {
        return api.perform(post(LEARNING + path).with(actor).contentType("application/json").content(json.writeValueAsString(body)));
    }

    private void assertMessageCap() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(2);
            var go = new CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                ready.countDown();
                if (!go.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Race did not start");
                return tx.execute(status -> gate.lockForChange().messaging() && gate.reserveMessage());
            };
            var a = pool.submit(attempt);
            var b = pool.submit(attempt);
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
            } finally {
                go.countDown();
            }
            assertEquals(1, (a.get(10, TimeUnit.SECONDS) ? 1 : 0) + (b.get(10, TimeUnit.SECONDS) ? 1 : 0));
        }
    }

    private static Map<String, Object> configuration(boolean maps) {
        return Map.of("capabilities", Map.of("booking", true, "maps", maps, "onboarding", true, "messaging", true, "messagesPerDay", 1));
    }

    private ResultActions command(RequestPostProcessor staff, String action, String target, Map<String, Object> fields) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(fields);
        body.put("action", action);
        body.put("target", target);
        body.put("revision", db.sql("SELECT revision FROM pilot_release").query(Long.class).single());
        body.put("evidence", "Synthetic release evidence");
        return api.perform(post(BASE + "/command").with(staff).contentType("application/json").content(json.writeValueAsString(body)));
    }

    private ResultActions book(RequestPostProcessor actor, String body) throws Exception {
        return api.perform(post("/api/v1/booking/appointments").with(actor).header("Idempotency-Key", UUID.randomUUID())
            .contentType("application/json").content(body));
    }

    private ResultActions apply(RequestPostProcessor actor, String id) throws Exception {
        return api.perform(post(BASE + "/provider/" + id).with(actor));
    }

    private static RequestPostProcessor identity(String subject, String acr) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of("zimedis-booking")).claim("email_verified", true).claim("acr", acr));
    }
}

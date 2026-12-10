package zw.co.zimedis.core.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"zimedis.pilot.enforced=false", "zimedis.booking.live-enabled=true", "zimedis.booking.sweep-delay-ms=3600000"})
@AutoConfigureMockMvc
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "ZIMEDIS_TEST_POSTGIS", matches = "true")
@Sql({"/discovery-fixture.sql", "/booking-fixture.sql"})
class BookingTests {
    private static final String BASE = "/api/v1/booking";
    private static final String REQUEST = "00000000-0000-0000-0000-000000000101";
    private static final String LIVE = "00000000-0000-0000-0000-000000000102";
    private static final String CONTACT = "00000000-0000-0000-0000-000000000103";
    private static final String SLOT_1 = "00000000-0000-0000-0000-000000000501";
    private static final String SLOT_2 = "00000000-0000-0000-0000-000000000502";
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(
        DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));

    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient db;
    @Autowired BookingService worker;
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
    void authenticatedRequestLifecycleAndConcurrentCapacity() throws Exception {
        var patient = identity("patient", "1");
        var caregiver = identity("caregiver", "1");
        var provider = identity("receptionist", "2");
        var foreign = identity("foreign-provider", "2");
        api.perform(get(BASE + "/account")).andExpect(status().isUnauthorized());
        api.perform(get(BASE + "/account").with(jwt().jwt(j -> j.subject("unverified")
            .audience(List.of("zimedis-booking")).claim("email_verified", false)))).andExpect(status().isForbidden());

        String patientId = register(patient);
        String caregiverId = register(caregiver);
        var preferred = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        String request = """
            {"offeringId":"%s","preferredStart":"%s","policyVersion":1}
            """.formatted(REQUEST, preferred);
        sendRequest(patient, UUID.randomUUID(), request).andExpect(status().isForbidden());
        acceptConsent(patient);
        acceptConsent(caregiver);
        api.perform(get(BASE + "/offerings/" + CONTACT).with(patient))
            .andExpect(status().isOk()).andExpect(jsonPath("$.requestable").value(false));
        sendRequest(patient, UUID.randomUUID(), request.replace(REQUEST, CONTACT)).andExpect(status().isConflict());
        api.perform(get(BASE + "/offerings/" + REQUEST).with(patient)).andExpect(status().isOk())
            .andExpect(jsonPath("$.terms").value("Synthetic provider appointment policy"));

        UUID key = UUID.randomUUID();
        String appointment = id(sendRequest(patient, key, request).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PENDING")));
        assertEquals(appointment, id(sendRequest(patient, key, request).andExpect(status().isOk())));
        sendRequest(patient, key, request.replace(preferred.toString(), preferred.plusSeconds(60).toString()))
            .andExpect(status().isConflict());
        api.perform(get(BASE + "/provider/appointments").with(provider)).andExpect(status().isOk())
            .andExpect(jsonPath("$.appointments", hasSize(1)));
        api.perform(get(BASE + "/appointments/" + appointment).with(caregiver)).andExpect(status().isNotFound());
        api.perform(get(BASE + "/appointments/" + appointment + "?provider=true").with(foreign)).andExpect(status().isNotFound());
        action(identity("receptionist", "1"), appointment, true, "CONFIRM", 0, "").andExpect(status().isForbidden());
        action(foreign, appointment, true, "CONFIRM", 0, "").andExpect(status().isNotFound());
        action(patient, appointment, false, "CONFIRM", 0, "").andExpect(status().isBadRequest());
        action(provider, appointment, true, "OFFER_ALTERNATIVE", 0, ",\"start\":\"" + preferred.plusSeconds(3600) + "\"")
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        action(provider, appointment, true, "CONFIRM", 1, "").andExpect(status().isConflict());
        action(patient, appointment, false, "ACCEPT_ALTERNATIVE", 1, "")
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        action(provider, appointment, true, "CONFIRM", 1, "").andExpect(status().isConflict());
        action(provider, appointment, true, "CONFIRM", 2, "").andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CONFIRMED"));
        api.perform(get(BASE + "/appointments/" + appointment).with(patient))
            .andExpect(status().isOk()).andExpect(jsonPath("$.history", hasSize(4)))
            .andExpect(jsonPath("$.appointment.tenantId").doesNotExist());

        postJson(patient, "/delegations", """
            {"caregiverId":"%s","expiresAt":"%s"}
            """.formatted(caregiverId, preferred)).andExpect(status().isNoContent());
        String delegated = id(sendRequest(caregiver, UUID.randomUUID(),
            request.replace("{", "{\"patientId\":\"" + patientId + "\",")).andExpect(status().isOk()));
        api.perform(get(BASE + "/appointments/" + delegated).with(caregiver)).andExpect(status().isOk());
        api.perform(get(BASE + "/appointments/" + appointment).with(caregiver)).andExpect(status().isNotFound());
        postJson(patient, "/delegations/" + caregiverId + "/revoke", "{}").andExpect(status().isNoContent());
        action(caregiver, delegated, false, "CANCEL", 0, "").andExpect(status().isNotFound());
        action(patient, delegated, false, "CANCEL", 0, "").andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"));

        String live = """
            {"offeringId":"%s","slotId":"%s","policyVersion":1}
            """.formatted(LIVE, SLOT_1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            var first = pool.submit(() -> race(patient, live, ready, start));
            var second = pool.submit(() -> race(caregiver, live, ready, start));
            try {
                if (!ready.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Race did not start");
            } finally {
                start.countDown();
            }
            var a = first.get(10, TimeUnit.SECONDS);
            var b = second.get(10, TimeUnit.SECONDS);
            assertEquals(List.of(200, 409), java.util.stream.Stream.of(a.getResponse().getStatus(), b.getResponse().getStatus()).sorted().toList());
            boolean patientWon = a.getResponse().getStatus() == 200;
            String liveId = json.readTree((patientWon ? a : b).getResponse().getContentAsString()).get("id").asText();
            var owner = patientWon ? patient : caregiver;
            var other = patientWon ? caregiver : patient;
            action(provider, liveId, true, "CONFIRM", 0, "").andExpect(status().isOk());
            action(owner, liveId, false, "REQUEST_RESCHEDULE", 1, ",\"slotId\":\"" + SLOT_2 + "\"")
                .andExpect(status().isOk()).andExpect(jsonPath("$.slotId").value(SLOT_1));
            sendRequest(other, UUID.randomUUID(), live.replace(SLOT_1, SLOT_2)).andExpect(status().isConflict());
            sendRequest(other, UUID.randomUUID(), live).andExpect(status().isConflict());
            action(provider, liveId, true, "CONFIRM_RESCHEDULE", 2, "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.slotId").value(SLOT_2));
            String expiring = id(sendRequest(other, UUID.randomUUID(), live).andExpect(status().isOk()));
            db.sql("""
                UPDATE appointment SET expires_at = clock_timestamp() - interval '1 minute',
                    hold_until = clock_timestamp() - interval '1 minute' WHERE id = :id
                """).param("id", UUID.fromString(expiring)).update();
            worker.expire();
            api.perform(get(BASE + "/appointments/" + expiring).with(other)).andExpect(status().isOk())
                .andExpect(jsonPath("$.appointment.status").value("EXPIRED"));
            sendRequest(other, UUID.randomUUID(), live).andExpect(status().isOk());
        }
    }

    private org.springframework.test.web.servlet.MvcResult race(RequestPostProcessor actor, String body,
                                                               CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Race did not start");
        return sendRequest(actor, UUID.randomUUID(), body).andReturn();
    }

    private static RequestPostProcessor identity(String subject, String acr) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of("zimedis-booking"))
            .claim("email_verified", true).claim("acr", acr));
    }

    private String register(RequestPostProcessor actor) throws Exception {
        return id(postJson(actor, "/account", "{}").andExpect(status().isOk()));
    }

    private void acceptConsent(RequestPostProcessor actor) throws Exception {
        postJson(actor, "/consent", "{\"accepted\":true,\"version\":\"1.0\"}").andExpect(status().isOk());
    }

    private String id(ResultActions response) throws Exception {
        JsonNode node = json.readTree(response.andReturn().getResponse().getContentAsString());
        return node.get("id").asText();
    }

    private ResultActions sendRequest(RequestPostProcessor actor, UUID key, String body) throws Exception {
        return api.perform(post(BASE + "/appointments").with(actor).header("Idempotency-Key", key)
            .contentType("application/json").content(body));
    }

    private ResultActions action(RequestPostProcessor actor, String id, boolean provider,
                                 String action, int version, String extra) throws Exception {
        return postJson(actor, "/appointments/" + id + (provider ? "/provider-action" : "/patient-action"),
            "{\"action\":\"%s\",\"version\":%d%s}".formatted(action, version, extra));
    }

    private ResultActions postJson(RequestPostProcessor actor, String path, String body) throws Exception {
        return api.perform(post(BASE + path).with(actor).contentType("application/json").content(body));
    }
}

package zw.co.zimedis.core.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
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

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "zimedis.pilot.enforced=false",
    "zimedis.notifications.enabled=true", "zimedis.notifications.poll-ms=3600000",
    "zimedis.notifications.sms-receipt-secret=01234567890123456789012345678901",
    "zimedis.monitoring.scrape-token=01234567890123456789012345678902"
})
@AutoConfigureMockMvc
@AutoConfigureObservability
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "ZIMEDIS_TEST_POSTGIS", matches = "true")
@Sql({"/discovery-fixture.sql", "/booking-fixture.sql"})
class NotificationOperationsTests {
    private static final String PATIENT = "00000000-0000-0000-0000-000000000601";
    private static final String OFFER = "00000000-0000-0000-0000-000000000101";
    private static final String SMS_SECRET = "01234567890123456789012345678901";
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(
        DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));

    @Autowired MockMvc api;
    @Autowired JdbcClient db;
    @Autowired ObjectMapper json;
    @Autowired NotificationWorker worker;
    @MockitoBean DeliveryTransport transport;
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
    void deliveryFailuresDoNotBlockBookingAndSyntheticBackupRestores() throws Exception {
        db.sql("INSERT INTO booking_account(id, subject, consent_version, consent_at) VALUES (cast(:id as uuid),'notify-patient','1.0',now())")
            .param("id", PATIENT).update();
        db.sql("INSERT INTO operations_membership(subject,role) VALUES ('operator','OPERATOR'), ('auditor','AUDITOR')").update();
        when(transport.available(anyString())).thenReturn(true);
        var sends = new AtomicInteger();
        when(transport.send(anyString(), any(UUID.class), anyString(), anyString())).thenAnswer(call -> {
            String channel = call.getArgument(0);
            String body = call.getArgument(3);
            assertFalse(body.contains("Example Clinic") || body.contains("Consultation") || body.contains(PATIENT));
            if ("EMAIL".equals(channel)) return new DeliveryTransport.Result("ACCEPTED", null, null);
            if (sends.getAndIncrement() == 0) return new DeliveryTransport.Result("QUEUED", null, "SMS_TEMPORARY");
            return new DeliveryTransport.Result("ACCEPTED", "sms-" + call.getArgument(1), null);
        });
        var patient = identity("notify-patient", "1", true);
        var provider = identity("receptionist", "2", false);
        var operator = identity("operator", "2", false);
        var auditor = identity("auditor", "2", false);
        postJson(identity("notify-patient", "1", false), "/api/v1/notifications/preferences",
            "{\"channel\":\"SMS\",\"enabled\":true}").andExpect(status().isForbidden());
        for (String channel : List.of("EMAIL", "SMS")) {
            postJson(patient, "/api/v1/notifications/preferences",
                "{\"channel\":\"%s\",\"enabled\":true}".formatted(channel)).andExpect(status().isNoContent());
        }
        Instant start = Instant.now().plus(3, ChronoUnit.DAYS);
        var create = api.perform(post("/api/v1/booking/appointments").with(patient)
                .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json")
                .content("{\"offeringId\":\"%s\",\"preferredStart\":\"%s\",\"policyVersion\":1}".formatted(OFFER, start)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING")).andReturn();
        String appointment = json.readTree(create.getResponse().getContentAsString()).get("id").asText();
        assertEquals(1L, count("SELECT count(*) FROM outbox_event WHERE processed_at IS NULL"));
        worker.run();
        assertEquals(1L, count("SELECT count(*) FROM notification_delivery WHERE status='QUEUED' AND attempts=1"));
        assertEquals(1L, count("SELECT count(*) FROM notification_delivery WHERE status='ACCEPTED' AND channel='EMAIL'"));
        postJson(provider, "/api/v1/booking/appointments/" + appointment + "/provider-action",
            "{\"action\":\"CONFIRM\",\"version\":0}").andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CONFIRMED"));
        api.perform(get("/api/v1/operations/summary").with(patient)).andExpect(status().isForbidden());
        api.perform(get("/api/v1/operations/summary").with(identity("operator", "1", false))).andExpect(status().isForbidden());
        api.perform(get("/api/v1/operations/summary").with(auditor)).andExpect(status().isOk())
            .andExpect(jsonPath("$.metrics.confirmed_appointments").value(1));
        api.perform(get("/api/v1/operations/records/facilities").with(operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.rows[0].id").exists());
        api.perform(get("/api/v1/operations/report.csv").with(auditor)).andExpect(status().isOk())
            .andExpect(content().string(containsString("confirmed_appointments,1")))
            .andExpect(content().string(not(containsString(PATIENT))));
        String flag = "{\"id\":\"NOTIFICATION_DELIVERY\",\"action\":\"SET_FLAG\",\"value\":\"false\"}";
        postJson(auditor, "/api/v1/operations/command", flag).andExpect(status().isForbidden());
        postJson(operator, "/api/v1/operations/command", flag).andExpect(status().isNoContent());
        worker.run();
        assertEquals(1L, count("SELECT count(*) FROM outbox_event WHERE processed_at IS NULL"));
        postJson(operator, "/api/v1/operations/command", flag.replace("false", "true")).andExpect(status().isNoContent());

        db.sql("UPDATE notification_delivery SET due_at = now() WHERE attempts = 1 AND status = 'QUEUED'").update();
        worker.run();
        worker.run();
        assertEquals(6L, count("SELECT count(*) FROM notification_delivery"));
        assertEquals(2L, count("SELECT count(*) FROM notification_delivery WHERE status = 'ACCEPTED' AND channel = 'SMS'"));
        String reference = db.sql("SELECT provider_reference FROM notification_delivery WHERE channel='SMS' AND attempts=2")
            .query(String.class).single();
        String receipt = "{\"eventId\":\"sms-receipt-1\",\"reference\":\"%s\",\"outcome\":\"DELIVERED\"}".formatted(reference);
        receipt(receipt, false).andExpect(status().isUnauthorized());
        receipt(receipt, true).andExpect(status().isNoContent());
        receipt(receipt, true).andExpect(status().isNoContent());
        assertEquals(1L, count("SELECT count(*) FROM notification_inbox"));
        assertEquals(1L, count("SELECT count(*) FROM notification_delivery WHERE status='DELIVERED'"));

        postJson(patient, "/api/v1/notifications/preferences", "{\"channel\":\"SMS\",\"enabled\":false}")
            .andExpect(status().isNoContent());
        int prior = sends.get();
        db.sql("UPDATE notification_delivery SET due_at = now() WHERE template='REMINDER' AND channel='SMS'").update();
        worker.run();
        assertEquals(prior, sends.get());
        assertEquals(1L, count("SELECT count(*) FROM notification_delivery WHERE template='REMINDER' AND status='SUPPRESSED'"));
        api.perform(get("/actuator/prometheus")).andExpect(status().isForbidden());
        api.perform(get("/actuator/prometheus").header("Authorization", "Bearer 01234567890123456789012345678902"))
            .andExpect(status().isOk()).andExpect(content().string(containsString("zimedis_notifications_attempts_total")));
        backupAndRestore();
    }

    private void backupAndRestore() throws Exception {
        postgres("pg_dump", "-U", "test", "-Fc", "-f", "/tmp/zimedis-stage7.dump", "test");
        postgres("createdb", "-U", "test", "stage7_restore");
        postgres("pg_restore", "-U", "test", "-d", "stage7_restore", "--exit-on-error", "/tmp/zimedis-stage7.dump");
        assertEquals("CONFIRMED", postgres("psql", "-U", "test", "-d", "stage7_restore", "-tA",
            "-c", "SELECT status FROM appointment").strip());
        assertEquals("6", postgres("psql", "-U", "test", "-d", "stage7_restore", "-tA",
            "-c", "SELECT count(*) FROM notification_delivery").strip());
    }

    private String postgres(String... args) throws Exception {
        var result = DATABASE.execInContainer(args);
        assertEquals(0, result.getExitCode(), result.getStderr());
        return result.getStdout();
    }

    private long count(String sql) {
        return db.sql(sql).query(Long.class).single();
    }

    private ResultActions receipt(String body, boolean correct) throws Exception {
        String at = Long.toString(Instant.now().getEpochSecond());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SMS_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(mac.doFinal((at + "." + body).getBytes(StandardCharsets.UTF_8)));
        return api.perform(post("/api/v1/notifications/sms-receipts").contentType("application/json")
            .header("X-Zimedis-Timestamp", at).header("X-Zimedis-Signature", correct ? signature : "0".repeat(64)).content(body));
    }

    private ResultActions postJson(RequestPostProcessor actor, String path, String body) throws Exception {
        return api.perform(post(path).with(actor).contentType("application/json").content(body));
    }

    private static RequestPostProcessor identity(String subject, String acr, boolean phone) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of("zimedis-booking")).claim("email_verified", true)
            .claim("email", "synthetic@example.test").claim("phone_number_verified", phone)
            .claim("phone_number", "+263770000000").claim("acr", acr));
    }
}

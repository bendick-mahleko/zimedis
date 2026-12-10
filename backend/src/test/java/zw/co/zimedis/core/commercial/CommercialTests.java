package zw.co.zimedis.core.commercial;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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

@SpringBootTest(properties = {
    "zimedis.commercial.enabled=true", "zimedis.commercial.schedule-origin=https://schedule.example.test",
    "zimedis.commercial.schedule-secret=" + CommercialTests.SECRET,
    "zimedis.commercial.psp-receipt-secret=" + CommercialTests.SECRET
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "ZIMEDIS_TEST_POSTGIS", matches = "true")
@DirtiesContext
@Sql({"/discovery-fixture.sql","/booking-fixture.sql","/pilot-fixture.sql","/commercial-fixture.sql"})
class CommercialTests {
    static final String SECRET = "test-integration-secret-at-least-32";
    private static final String BASE = "/api/v1/commercial";
    private static final String PREFIX = "00000000-0000-0000-0000-000000000";
    private static final String OFFERING = PREFIX + "101";
    private static final String TENANT = PREFIX + "099";
    private static final String BOOKING = PREFIX + "831";
    private static final String CASE = PREFIX + "851";
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(
        DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));
    private static HttpServer navigation;

    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient db;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean PaymentGateway gateway;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws IOException {
        DATABASE.start();
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
        navigation = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        navigation.createContext("/classify", exchange -> {
            try (exchange) {
                var input = new ObjectMapper().readTree(exchange.getRequestBody());
                if (!("Bearer " + SECRET).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                    || input.size()!=1 || !input.has("question")) {
                    exchange.sendResponseHeaders(403,-1);
                    return;
                }
                byte[] result = """
                    {"kind":"TOPIC","topic":"PRICE"}
                    """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,result.length);
                exchange.getResponseBody().write(result);
            }
        });
        navigation.start();
        registry.add("zimedis.commercial.navigation-url",() -> "http://127.0.0.1:" + navigation.getAddress().getPort() + "/classify");
        registry.add("zimedis.commercial.navigation-token",() -> SECRET);
        registry.add("zimedis.commercial.navigation-daily-budget",() -> 3);
    }

    @AfterAll
    static void stopServices() {
        if (navigation!=null) navigation.stop(0);
        DATABASE.stop();
    }

    @Test
    void workstreamsRequireIndependentApprovalAndMaintainTheirBoundaries() throws Exception {
        var authority = identity("release-reviewer","2");
        var finance = identity("pilot-operator","2");
        var provider = identity("receptionist","2");
        var destination = identity("foreign-provider","2");
        var patient = identity("pilot-patient","1");
        var other = identity("other-patient","1");
        api.perform(get(BASE + "/status")).andExpect(jsonPath("$.SUBSCRIPTIONS").value(false));
        api.perform(get(BASE + "/reviews/eligible")).andExpect(status().isUnauthorized());
        release(authority,"SUBSCRIPTIONS").andExpect(status().isConflict());
        db.sql("UPDATE pilot_release SET phase='OPEN'").update();
        db.sql("UPDATE pilot_readiness_check SET passed=true,evidence='test',reviewed_by='release-reviewer',reviewed_at=now()").update();
        db.sql("""
            INSERT INTO pilot_learning_decision(id,outcome,period_start,period_end,evidence,metrics,proposed_by,decided_at)
            VALUES(cast(:id AS uuid),'SCALE',current_date-7,current_date,'test','{}','release-reviewer',now())
            """).param("id",CASE).update();
        release(authority,"SUBSCRIPTIONS").andExpect(status().isConflict());
        db.sql("""
            INSERT INTO pilot_learning_signoff(decision_id,role,subject,evidence)
            VALUES(cast(:id AS uuid),'PRODUCT','release-reviewer','test'),(cast(:id AS uuid),'BUSINESS','pilot-operator','test')
            """).param("id",CASE).update();
        release(finance,"SUBSCRIPTIONS").andExpect(status().isForbidden());
        release(authority,"SUBSCRIPTIONS").andExpect(status().isNoContent());
        api.perform(get(BASE + "/status")).andExpect(jsonPath("$.SUBSCRIPTIONS").value(true)).andExpect(jsonPath("$.PAYMENTS").value(false));
        subscriptions(finance,authority,provider,destination);

        release(authority,"PAYMENTS").andExpect(status().isNoContent());
        payments(patient,other,finance,authority);
        release(authority,"OUTREACH").andExpect(status().isNoContent());
        outreach(provider,destination,finance,patient,other);
        release(authority,"EXTERNAL_SCHEDULE").andExpect(status().isNoContent());
        schedules(authority);
        release(authority,"REVIEWS").andExpect(status().isNoContent());
        reviews(provider,finance,patient,other);
        release(authority,"NAVIGATION").andExpect(status().isNoContent());
        navigation(authority,patient);
        db.sql("UPDATE pilot_release SET phase='PAUSED'").update();
        api.perform(get(BASE + "/status")).andExpect(jsonPath("$.*",hasSize(6))).andExpect(jsonPath("$.PAYMENTS").value(false));
        api.perform(get(BASE + "/outreach")).andExpect(jsonPath("$",hasSize(0)));
        api.perform(get(BASE + "/payments").with(patient)).andExpect(jsonPath("$[0].status").value("REFUNDED"));
    }

    private void subscriptions(RequestPostProcessor finance,RequestPostProcessor authority,RequestPostProcessor provider,
        RequestPostProcessor foreign) throws Exception {
        var plan = Map.of("currency","USD","amount",20,"evidence","test terms");
        send(authority,"/operations/plans/BASIC",plan).andExpect(status().isForbidden());
        send(finance,"/operations/plans/BASIC",plan).andExpect(status().isNoContent());
        send(finance,"/operations/plans/PRO",Map.of("currency","USD","amount",30,"evidence","test upgrade")).andExpect(status().isNoContent());
        api.perform(get(BASE + "/subscriptions/" + TENANT).with(foreign)).andExpect(status().isNotFound());
        for (String code : List.of("BASIC","PRO","BASIC")) {
            var selection = Map.of("planCode",code,"planVersion",1);
            String invoice = readId(send(provider,"/subscriptions/" + TENANT + "/invoice",selection));
            assertEquals(invoice,readId(send(provider,"/subscriptions/" + TENANT + "/invoice",selection)));
            String path = "/operations/invoices/" + invoice + "/settle";
            send(finance,path,Map.of("reference","wrong","amount",1,"currency","USD")).andExpect(status().isConflict());
            send(finance,path,Map.of("reference",invoice,"amount",code.equals("PRO") ? 30 : 20,"currency","USD")).andExpect(status().isNoContent());
            api.perform(get(BASE + "/subscriptions/" + TENANT).with(provider)).andExpect(jsonPath("$.entitlement").value(code));
        }
        send(provider,"/subscriptions/" + TENANT + "/cancel",Map.of()).andExpect(status().isNoContent());
        api.perform(get(BASE + "/subscriptions/" + TENANT).with(provider)).andExpect(jsonPath("$.entitlement").value("FREE"));
        api.perform(get("/api/v1/service-offerings/" + OFFERING)).andExpect(status().isOk());
    }

    private void payments(RequestPostProcessor patient,RequestPostProcessor other,RequestPostProcessor finance,
        RequestPostProcessor authority) throws Exception {
        when(gateway.checkout(any(),any(),eq("USD"))).thenReturn(new PaymentGateway.Checkout("test-psp","https://psp.example.test/checkout"));
        var quote = Map.of("appointmentId",BOOKING,"priceId",PREFIX + "201");
        api.perform(get(BASE + "/payments/quotes").with(patient)).andExpect(jsonPath("$[0].appointment_id").value(BOOKING));
        send(other,"/payments",quote).andExpect(status().isNotFound());
        db.sql("UPDATE appointment SET requester_id=cast(:payer AS uuid) WHERE id=cast(:booking AS uuid)")
            .param("payer",PREFIX + "822").param("booking",BOOKING).update();
        send(other,"/payments",quote).andExpect(status().isNotFound());
        db.sql("""
            INSERT INTO booking_delegation(patient_id,caregiver_id,scope,granted_at,expires_at)
            VALUES(cast(:patient AS uuid),cast(:payer AS uuid),'APPOINTMENT_REQUEST',now(),now()+interval '1 day')
            """).param("patient",PREFIX + "821").param("payer",PREFIX + "822").update();
        api.perform(get(BASE + "/payments/quotes").with(other)).andExpect(jsonPath("$[0].appointment_id").value(BOOKING));
        String id = readId(send(patient,"/payments",quote));
        assertEquals(id,readId(send(patient,"/payments",quote)));
        send(other,"/payments",quote).andExpect(status().isConflict());
        verify(gateway,times(1)).checkout(any(),any(),eq("USD"));
        var event = new java.util.HashMap<String,Object>(Map.of("eventId","settle-1","paymentId",id,"reference","test-psp",
            "outcome","SETTLED","amount",10,"currency","USD","reconciliationReference","bank-1"));
        receipt("/payment-receipt",event,false).andExpect(status().isUnauthorized());
        event.put("amount",11);
        receipt("/payment-receipt",event,true).andExpect(status().isConflict());
        event.put("amount",10);
        receipt("/payment-receipt",event,true).andExpect(status().isNoContent());
        receipt("/payment-receipt",event,true).andExpect(status().isNoContent());
        api.perform(get(BASE + "/payments").with(patient)).andExpect(jsonPath("$[0].status").value("PAID"))
            .andExpect(jsonPath("$[0].appointment_id").doesNotExist());
        api.perform(get(BASE + "/payments").with(other)).andExpect(jsonPath("$",hasSize(0)));
        send(patient,"/payments/" + id + "/refund",Map.of()).andExpect(status().isNoContent());
        var request = Map.of("evidence","test refund");
        send(authority,"/operations/payments/" + id + "/refund",request).andExpect(status().isForbidden());
        send(finance,"/operations/payments/" + id + "/refund",request).andExpect(status().isNoContent());
        event.put("eventId","refund-1");
        event.put("outcome","REFUNDED");
        event.put("reconciliationReference","bank-2");
        receipt("/payment-receipt",event,true).andExpect(status().isNoContent());
    }

    private void outreach(RequestPostProcessor provider,RequestPostProcessor destination,RequestPostProcessor operator,
        RequestPostProcessor patient,RequestPostProcessor other) throws Exception {
        send(provider,"/outreach",Map.of("offeringId",OFFERING,"startsAt",Instant.now().plus(3,ChronoUnit.DAYS).toString(),"capacity",1))
            .andExpect(status().isNoContent());
        String id = json.readTree(api.perform(get(BASE + "/operations/outreach").with(operator)).andReturn().getResponse().getContentAsString())
            .get(0).get("id").asText();
        send(operator,"/operations/outreach/" + id,Map.of("action","APPROVE","evidence","site confirmed")).andExpect(status().isNoContent());
        var interest = "/outreach/" + id + "/interest";
        send(patient,interest,Map.of()).andExpect(status().isNoContent());
        send(patient,interest,Map.of()).andExpect(status().isNoContent());
        send(other,interest,Map.of()).andExpect(status().isConflict());
        send(operator,"/operations/outreach/" + id,Map.of("action","CANCEL","evidence","site closed")).andExpect(status().isNoContent());
        api.perform(get(BASE + "/notices").with(patient)).andExpect(jsonPath("$[0].kind").value("OUTREACH_CANCELLED"));
        var consent = Map.of("appointmentId",BOOKING,"targetOfferingId",PREFIX + "102","accepted",true);
        send(other,"/referrals/consent",consent).andExpect(status().isConflict());
        send(patient,"/referrals/consent",consent).andExpect(status().isNoContent());
        var referrals = api.perform(get(BASE + "/referrals").with(patient)).andExpect(jsonPath("$[0].status").value("CONSENTED"));
        String referral = "/referrals/" + json.readTree(referrals.andReturn().getResponse().getContentAsString()).get(0).get("id").asText();
        send(provider,referral,Map.of("action","SEND")).andExpect(status().isNoContent());
        send(destination,referral,Map.of("action","ACCEPT")).andExpect(status().isNoContent());
        send(patient,referral,Map.of("action","WITHDRAW")).andExpect(status().isNoContent());
        api.perform(get(BASE + "/referrals/tenants/" + PREFIX + "098").with(destination)).andExpect(jsonPath("$",hasSize(0)));
    }

    private void schedules(RequestPostProcessor authority) throws Exception {
        var url = "https://schedule.example.test/book";
        String id = readId(send(authority,"/operations/external",Map.of("offeringId",OFFERING,"bookingUrl",url,"evidence","test contract")));
        var slot = Map.of("reference","slot-1","startsAt",Instant.now().plus(1,ChronoUnit.DAYS).toString(),
            "endsAt",Instant.now().plus(2,ChronoUnit.DAYS).toString());
        var snapshot = Map.of("connectionId",id,"eventId","schedule-2","revision",2,"slots",List.of(slot));
        receipt("/schedule-receipt",snapshot,true).andExpect(status().isNoContent());
        receipt("/schedule-receipt",snapshot,true).andExpect(status().isNoContent());
        receipt("/schedule-receipt",Map.of("connectionId",id,"eventId","schedule-1","revision",1,"slots",List.of()),true)
            .andExpect(status().isNoContent());
        api.perform(get(BASE + "/external/" + OFFERING)).andExpect(jsonPath("$.bookingUrl").value(url)).andExpect(jsonPath("$.windows",hasSize(1)));
        db.sql("UPDATE commercial_external_connection SET refreshed_at=now()-interval '11 minutes'").update();
        api.perform(get(BASE + "/external/" + OFFERING)).andExpect(jsonPath("$.bookingUrl").doesNotExist())
            .andExpect(jsonPath("$.windows",hasSize(0)));
    }

    private void reviews(RequestPostProcessor provider,RequestPostProcessor operator,RequestPostProcessor patient,RequestPostProcessor other)
        throws Exception {
        send(patient,"/reviews",Map.of("appointmentId",BOOKING,"topic","SCHEDULING","experience","EASY")).andExpect(status().isConflict());
        String dispute = null;
        var reviewers = List.of(patient,patient,other,identity("third-patient","1"));
        for (int i=0;i<reviewers.size();i++) {
            String id = PREFIX + (832+i);
            var reviewer = reviewers.get(i);
            var review = Map.of("appointmentId",id,"topic","SCHEDULING","experience","EASY");
            send(i<2 ? other : patient,"/reviews",review).andExpect(status().isConflict());
            send(reviewer,"/reviews",review).andExpect(status().isNoContent());
            send(reviewer,"/reviews",review).andExpect(status().isConflict());
            String reference = db.sql("SELECT id::text FROM commercial_review WHERE appointment_id=cast(:id AS uuid)")
                .param("id",id).query(String.class).single();
            send(operator,"/operations/reviews/" + reference,Map.of("action","PUBLISHED","evidence","test review")).andExpect(status().isNoContent());
            dispute = reference;
            if (i<3) api.perform(get(BASE + "/reviews/" + OFFERING)).andExpect(jsonPath("$",hasSize(0)));
        }
        api.perform(get(BASE + "/reviews/" + OFFERING)).andExpect(jsonPath("$[0].responses").value(3));
        api.perform(get(BASE + "/reviews/tenants/" + TENANT).with(provider)).andExpect(jsonPath("$[0].appointment_id").doesNotExist());
        send(provider,"/reviews/" + dispute + "/dispute",Map.of("evidence","test dispute")).andExpect(status().isNoContent());
        api.perform(get(BASE + "/reviews/" + OFFERING)).andExpect(jsonPath("$",hasSize(0)));
    }

    private void navigation(RequestPostProcessor authority,RequestPostProcessor patient) throws Exception {
        var question = Map.of("question","find prices");
        send(patient,"/navigation",question).andExpect(jsonPath("$.kind").value("DIRECTORY"));
        var source = Map.of("sourceId",PREFIX + "001","topic","PRICE","title","Public prices",
            "text","Compare published prices in the directory.","url","/","expiresAt",Instant.now().plus(3,ChronoUnit.DAYS).toString());
        String id = readId(send(authority,"/operations/navigation",source));
        send(patient,"/navigation",question).andExpect(jsonPath("$.kind").value("TOPIC"))
            .andExpect(jsonPath("$.citation").value("Public prices")).andExpect(jsonPath("$.url").value("/"));
        db.sql("UPDATE commercial_navigation_source SET expires_at=now()-interval '1 minute'").update();
        send(patient,"/navigation",question).andExpect(jsonPath("$.kind").value("DIRECTORY"));
        readId(send(authority,"/operations/navigation",source));
        send(patient,"/navigation",question).andExpect(jsonPath("$.kind").value("DIRECTORY"));
        send(authority,"/operations/navigation/" + id + "/revoke",Map.of()).andExpect(status().isNoContent());
        assertEquals(3,db.sql("SELECT requests FROM commercial_navigation_budget").query(Integer.class).single());
    }

    private ResultActions release(RequestPostProcessor actor,String name) throws Exception {
        return send(actor,"/operations/releases/" + name,Map.of("enabled",true,"agreementEvidence","test contract",
            "privacyEvidence","test privacy","acceptanceEvidence","test plan","operationsEvidence","test operations","decisionReference","test"));
    }

    private String readId(ResultActions result) throws Exception {
        return json.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private ResultActions send(RequestPostProcessor actor,String path,Map<String,?> body) throws Exception {
        return api.perform(post(BASE + path).with(actor).contentType("application/json").content(json.writeValueAsBytes(body)));
    }

    private ResultActions receipt(String path,Map<String,?> event,boolean valid) throws Exception {
        byte[] body = json.writeValueAsBytes(event);
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        String signature = HexFormat.of().formatHex(mac.doFinal(body));
        return api.perform(post(BASE + path).contentType("application/json").content(body)
            .header("X-Zimedis-Timestamp",timestamp).header("X-Zimedis-Signature",valid ? signature : "0".repeat(64)));
    }

    private static RequestPostProcessor identity(String subject,String acr) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of("zimedis-booking")).claim("email_verified",true).claim("acr",acr));
    }
}

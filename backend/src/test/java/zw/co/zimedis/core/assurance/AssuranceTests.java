package zw.co.zimedis.core.assurance;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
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

@SpringBootTest(properties={
    "zimedis.pilot.enforced=false",
    "zimedis.assurance.privacy-detail-retention-days=1"
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named="ZIMEDIS_TEST_POSTGIS",matches="true")
@DirtiesContext
@Sql({"/discovery-fixture.sql","/booking-fixture.sql","/pilot-fixture.sql","/commercial-fixture.sql"})
class AssuranceTests {
    private static final String BASE = "/api/v1/assurance";
    private static final String OPS = BASE + "/operations";
    private static final String PREFIX = "00000000-0000-0000-0000-000000000";
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(
        DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));

    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient db;
    @MockitoBean JwtDecoder decoder;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.start();
        registry.add("spring.datasource.url",DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username",DATABASE::getUsername);
        registry.add("spring.datasource.password",DATABASE::getPassword);
    }

    @AfterAll
    static void stopDatabase() { DATABASE.stop(); }

    @Test
    void assuranceCyclesPrivacyAndReleasesRequireScopedEvidence() throws Exception {
        var operator = actor("pilot-operator","2");
        var authority = actor("release-reviewer","2");
        var patient = actor("pilot-patient","1");
        var other = actor("other-patient","1");
        var auditor = actor("test-auditor","2");
        db.sql("INSERT INTO operations_membership(subject,role) VALUES('test-auditor','AUDITOR')").update();
        db.sql("INSERT INTO assurance_privacy_officer(subject,expires_at) VALUES('pilot-operator',now()+interval '1 day')").update();
        var today = db.sql("SELECT " + AssuranceAccess.LOCAL_DAY).query(LocalDate.class).single();
        api.perform(get(OPS + "/queue")).andExpect(status().isUnauthorized());
        send(auditor,OPS + "/queue/refresh",Map.of()).andExpect(status().isForbidden());
        send(operator,OPS + "/queue/refresh",Map.of()).andExpect(status().isNoContent());
        send(operator,OPS + "/queue/refresh",Map.of()).andExpect(status().isNoContent());
        api.perform(get(OPS + "/queue").with(auditor)).andExpect(jsonPath("$.runs",hasSize(16)));
        api.perform(get(OPS + "/freshness").with(operator)).andExpect(jsonPath("$",hasSize(6)));
        db.sql("UPDATE public_directory_release SET public_contact='Synthetic facility contact' WHERE offering_id=cast(:id AS uuid)")
            .param("id",PREFIX + "101").update();
        api.perform(get(OPS + "/contacts").with(operator)).andExpect(content().string(containsString(PREFIX + "101")));
        send(operator,OPS + "/contacts/" + PREFIX + "101" + "/verify",Map.of("evidence","contact-1")).andExpect(status().isNoContent());
        api.perform(get(OPS + "/contacts").with(operator)).andExpect(content().string(org.hamcrest.Matchers.not(containsString(PREFIX + "101"))));
        db.sql("UPDATE public_directory_release SET public_contact='Updated synthetic contact' WHERE offering_id=cast(:id AS uuid)")
            .param("id",PREFIX + "101").update();
        api.perform(get(OPS + "/contacts").with(operator)).andExpect(content().string(containsString(PREFIX + "101")));
        send(operator,OPS + "/controls/PATCHES/owner",Map.of("owner","Test platform team")).andExpect(status().isNoContent());
        String check = db.sql("SELECT id::text FROM assurance_run WHERE control_code='PATCHES'").query(String.class).single();
        send(operator,OPS + "/runs/" + check,Map.of("action","FAIL","evidence","check-15","actionOwner","Platform","actionDue",today))
            .andExpect(status().isNoContent());
        send(operator,OPS + "/runs/" + check,Map.of("action","VERIFY","evidence","check-16")).andExpect(status().isConflict());
        send(authority,OPS + "/runs/" + check,Map.of("action","VERIFY","evidence","check-16")).andExpect(status().isNoContent());

        var correction = Map.of("offeringId",PREFIX + "101","category","CONTACT","details","Synthetic contact correction");
        String correctionId = id(send(patient,BASE + "/corrections",correction));
        assertEquals(correctionId,id(send(patient,BASE + "/corrections",correction)));
        send(operator,"/api/v1/operations/command",Map.of("action","APPROVE_CORRECTION","id",correctionId,"value","Synthetic review"))
            .andExpect(status().isNoContent());

        privacy(patient,other,operator,authority);
        var criteria = Map.of("from",today,"to",today,"caseReference","audit-case-023");
        send(operator,OPS + "/audit/search",criteria).andExpect(status().isForbidden());
        send(actor("test-auditor","1"),OPS + "/audit/search",criteria).andExpect(status().isForbidden());
        send(auditor,OPS + "/audit/search",criteria).andExpect(status().isOk())
            .andExpect(content().string(containsString("PRIVACY_EXPORT_READ")));
        assertEquals(1,db.sql("SELECT count(*) FROM audit_event WHERE action='AUDIT_ACCESS'").query(Integer.class).single());
        assertThrows(DataAccessException.class,() -> db.sql("DELETE FROM audit_event WHERE action='AUDIT_ACCESS'").update());
        releases(operator,authority);
        incidents(operator,authority,today);
        commercial(operator,authority,today.minusDays(1));
        String roadmap = id(send(operator,OPS + "/roadmap",Map.of("topic","EHR","discoveryReference","discovery-22","riskReference","risk-22")));
        send(authority,OPS + "/roadmap/" + roadmap,Map.of("state","DEFERRED","evidence","committee-22")).andExpect(status().isNoContent());
    }

    private void privacy(RequestPostProcessor patient,RequestPostProcessor other,RequestPostProcessor operator,RequestPostProcessor authority)
        throws Exception {
        String request = id(send(patient,BASE + "/privacy/requests",Map.of("kind","ACCESS","details","Synthetic subject note")));
        api.perform(get(BASE + "/privacy/requests").with(other)).andExpect(jsonPath("$",hasSize(0)));
        api.perform(get(OPS + "/privacy").with(authority)).andExpect(status().isForbidden());
        api.perform(get(OPS + "/privacy/" + request).with(operator)).andExpect(jsonPath("$.details").value("Synthetic subject note"));
        String export = BASE + "/privacy/requests/" + request + "/export";
        api.perform(get(export).with(patient)).andExpect(status().isNotFound());
        decidePrivacy(operator,request);
        api.perform(get(export + "?dataset=appointments").with(patient)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control",containsString("no-store"))).andExpect(jsonPath("$.records",hasSize(3)))
            .andExpect(jsonPath("$.records[0].requester_id").doesNotExist());
        api.perform(get(export).with(other)).andExpect(status().isNotFound());
        db.sql("UPDATE assurance_privacy_request SET decided_at=now()-interval '2 days' WHERE id=cast(:id AS uuid)").param("id",request).update();
        send(operator,OPS + "/queue/refresh",Map.of()).andExpect(status().isNoContent());
        api.perform(get(OPS + "/privacy/" + request).with(operator)).andExpect(jsonPath("$.details").doesNotExist());
        String restriction = id(send(patient,BASE + "/privacy/requests",Map.of("kind","RESTRICTION")));
        decidePrivacy(operator,restriction);
        send(patient,"/api/v1/booking/consent",Map.of("accepted",true,"version","1.0")).andExpect(status().isConflict());
        api.perform(get(BASE + "/privacy/requests").with(patient)).andExpect(jsonPath("$[0].state").value("COMPLETED"));
        api.perform(get(export).with(patient)).andExpect(jsonPath("$.records[0].processing_restricted_at").exists());
        assertEquals(0,db.sql("""
            SELECT count(*) FROM notification_preference WHERE account_id='00000000-0000-0000-0000-000000000821' AND opted_in_at IS NOT NULL
            """).query(Integer.class).single());
        String lift = id(send(patient,BASE + "/privacy/requests",Map.of("kind","LIFT_RESTRICTION")));
        decidePrivacy(operator,lift);
        api.perform(get("/api/v1/booking/account").with(patient)).andExpect(jsonPath("$.consentVersion").doesNotExist());
        send(patient,"/api/v1/booking/consent",Map.of("accepted",true,"version","1.0")).andExpect(status().isOk());
    }

    private void decidePrivacy(RequestPostProcessor operator,String id) throws Exception {
        send(operator,OPS + "/privacy/" + id,Map.of("action","REVIEW")).andExpect(status().isNoContent());
        send(operator,OPS + "/privacy/" + id,Map.of("action","COMPLETE","evidence","dpo-case-1","message","Request completed"))
            .andExpect(status().isNoContent());
    }

    private void releases(RequestPostProcessor operator,RequestPostProcessor authority) throws Exception {
        String failed = release(operator,"test-failure","LIVE_BOOKING");
        send(operator,OPS + "/releases/" + failed,Map.of("action","CANARY","evidence","deploy-1","percent",5)).andExpect(status().isForbidden());
        send(authority,OPS + "/releases/" + failed,Map.of("action","CANARY","evidence","deploy-1","percent",5))
            .andExpect(jsonPath("$.state").value("CANARY"));
        send(authority,OPS + "/releases/" + failed,Map.of("action","ASSESS","evidence","measure-1","requests",1,"errors",0,"p95Ms",20))
            .andExpect(status().isConflict());
        send(authority,OPS + "/releases/" + failed,Map.of("action","ASSESS","evidence","measure-1","requests",20,"errors",2,"p95Ms",2500))
            .andExpect(jsonPath("$.state").value("ROLLBACK_REQUIRED"));
        assertEquals(false,db.sql("SELECT enabled FROM operations_feature_flag WHERE code='LIVE_BOOKING'").query(Boolean.class).single());
        send(operator,"/api/v1/operations/command",Map.of("action","SET_FLAG","id","LIVE_BOOKING","value","true"))
            .andExpect(status().isConflict());
        db.sql("UPDATE operations_feature_flag SET enabled=true WHERE code='LIVE_BOOKING'").update();
        assertEquals(false,db.sql("SELECT enabled FROM operations_effective_feature_flag WHERE code='LIVE_BOOKING'").query(Boolean.class).single());
        send(operator,OPS + "/releases/" + failed,Map.of("action","ROLLBACK","evidence","router-restored-1"))
            .andExpect(jsonPath("$.state").value("ROLLED_BACK"));
        String passed = release(operator,"test-success",null);
        send(authority,OPS + "/releases/" + passed,Map.of("action","CANARY","evidence","deploy-2","percent",5))
            .andExpect(jsonPath("$.state").value("CANARY"));
        send(authority,OPS + "/releases/" + passed,Map.of("action","ASSESS","evidence","measure-2","requests",20,"errors",0,
            "p95Ms",110,"releaseNote","Synthetic public change")).andExpect(jsonPath("$.state").value("PROMOTED"));
        api.perform(get(BASE + "/bulletin")).andExpect(jsonPath("$.releases",hasSize(1)))
            .andExpect(jsonPath("$.releases[0].summary").value("Synthetic public change")).andExpect(jsonPath("$.releases[0].artifact").doesNotExist());
    }

    private String release(RequestPostProcessor operator,String version,String flag) throws Exception {
        var preparation = new java.util.HashMap<String,Object>(Map.of("version",version,"artifact","test-artifact",
            "scope","Synthetic test route","readinessReference","readiness-1","rollbackReference","rollback-1",
            "minimumRequests",10,"maxP95Ms",2000,"maxErrorBps",100));
        if (flag!=null) preparation.put("flagCode",flag);
        return id(send(operator,OPS + "/releases",preparation));
    }

    private void incidents(RequestPostProcessor operator,RequestPostProcessor authority,LocalDate today) throws Exception {
        String incident = id(send(operator,OPS + "/incidents",Map.of("service","DIRECTORY","severity","MAJOR",
            "owner","Synthetic support","evidence","incident-private-1")));
        api.perform(get(BASE + "/bulletin")).andExpect(jsonPath("$.incidents",hasSize(0)));
        String route = OPS + "/incidents/" + incident;
        var bulletin = Map.of("state","MONITORING","publish",true,"title","Directory delays","message","Monitoring recovery",
            "evidence","incident-private-2");
        send(operator,route,bulletin).andExpect(status().isForbidden());
        send(authority,route,bulletin).andExpect(status().isNoContent());
        api.perform(get(BASE + "/bulletin")).andExpect(jsonPath("$.incidents[0].state").value("MONITORING"))
            .andExpect(jsonPath("$.incidents[0].owner").doesNotExist());
        send(operator,route,Map.of("state","RESOLVED","publish",false,"evidence","incident-private-3","reviewDue",today))
            .andExpect(status().isNoContent());
        send(authority,route,Map.of("state","REVIEWED","evidence","verified-corrective-work")).andExpect(status().isNoContent());
    }

    private void commercial(RequestPostProcessor operator,RequestPostProcessor authority,LocalDate day) throws Exception {
        db.sql("""
            INSERT INTO commercial_payment(id,appointment_id,payer_id,price_id,amount,currency,status,settlement_reference)
            VALUES('00000000-0000-0000-0000-000000000871','00000000-0000-0000-0000-000000000831','00000000-0000-0000-0000-000000000821',
                '00000000-0000-0000-0000-000000000201',10,'USD','PAID','synthetic-settlement')
            """).update();
        db.sql("""
            INSERT INTO commercial_payment_inbox(event_id,payment_id,outcome,received_at)
            VALUES('test-settlement','00000000-0000-0000-0000-000000000871','SETTLED',now()-interval '24 hours')
            """).update();
        String preview = OPS + "/commercial-preview?from=" + day + "&to=" + day;
        api.perform(get(preview).with(authority)).andExpect(status().isForbidden());
        api.perform(get(preview).with(operator)).andExpect(jsonPath("$[0].gross_payments").value(10));
        id(send(operator,OPS + "/commercial-reviews",Map.of("from",day,"to",day,"ledgerReference","settled-ledger-1","findingReference","review-1")));
        api.perform(get(OPS + "/commercial-reviews").with(operator)).andExpect(jsonPath("$[0].metrics[0].settled_payments").value(1));
    }

    private String id(ResultActions response) throws Exception {
        return json.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private ResultActions send(RequestPostProcessor actor,String path,Map<String,?> body) throws Exception {
        return api.perform(post(path).with(actor).contentType("application/json").content(json.writeValueAsBytes(body)));
    }

    private static RequestPostProcessor actor(String subject,String acr) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of("zimedis-booking")).claim("email_verified",true).claim("acr",acr));
    }
}

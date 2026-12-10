package zw.co.zimedis.core.national;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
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

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named="ZIMEDIS_TEST_POSTGIS",matches="true")
@DirtiesContext
@Sql({"/discovery-fixture.sql","/booking-fixture.sql","/pilot-fixture.sql"})
class NationalTests {
    private static final String BASE = "/api/v1/national";
    private static final String OPS = BASE + "/operations";
    private static final String AREA = OPS + "/provinces/MAS";
    private static final String PREFIX = "00000000-0000-0000-0000-000000000";
    private static final String SOURCE = PREFIX + "001";
    private static final String TENANT = PREFIX + "098";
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
    void enrolmentInstitutionalReviewAndApprovalRemainSeparateFromPublicRollout() throws Exception {
        var authority = staff("release-reviewer");
        var operator = staff("pilot-operator");
        var provider = staff("foreign-provider");
        var partner = identity("test-partner","zimedis-institutional");
        api.perform(get(OPS + "/provinces")).andExpect(status().isUnauthorized());
        api.perform(get(OPS + "/provinces").with(operator)).andExpect(jsonPath("$",hasSize(10)));

        var geo = Map.of("sourceId",SOURCE,"evidence","synthetic gazette");
        send(operator,AREA + "/geography/province",geo).andExpect(status().isForbidden());
        String province = id(send(authority,AREA + "/geography/province",geo));
        String district = id(send(authority,AREA + "/geography/district",Map.of(
            "sourceId",SOURCE,"name","Synthetic District","type","ADMINISTRATIVE","code","TEST","evidence","synthetic gazette")));
        String locality = id(send(authority,AREA + "/geography/locality",Map.of("sourceId",SOURCE,"districtId",district,
            "name","Synthetic Centre","evidence","synthetic gazette")));
        send(authority,AREA + "/configure",Map.of("provinceId",province,"minimumListings",1,"minimumDistricts",1,
            "verificationOwner","Verification rota","supportOwner","Support rota","readinessReference","synthetic checks","partnerReference","synthetic UAT"))
            .andExpect(status().isNoContent());
        decision(authority,"ENROLL",null,null).andExpect(status().isConflict());
        approveBaseline();
        api.perform(get("/api/v1/service-offerings/" + PREFIX + "101")).andExpect(status().isOk());
        decision(operator,"ENROLL",null,null).andExpect(status().isForbidden());
        decision(authority,"ENROLL",null,null).andExpect(status().isNoContent());

        configureSource(authority,SOURCE,"fhir-r4-location-v1","test-partner");
        var fhir = Map.of("resourceType","Bundle","type","collection","entry",List.of(Map.of("resource",Map.of(
            "resourceType","Location","id","facility-1","name","Synthetic Clinic","status","active","address",
            Map.of("country","ZW","state","Masvingo","city","Synthetic Centre","line",List.of("Excluded source address"))))));
        String intake = BASE + "/sources/" + SOURCE + "/batches/bundle-001";
        submit(identity("somebody-else","zimedis-institutional"),intake,"fhir-r4-location-v1",fhir).andExpect(status().isForbidden());
        submit(partner,intake,"institutional-directory-v1",fhir).andExpect(status().isConflict());
        submit(partner,intake,"fhir-r4-location-v1",Map.of("resourceType","Bundle","type","collection","entry",List.of(
            Map.of("resource",Map.of("resourceType","Patient","id","not-permitted"))))).andExpect(status().isBadRequest());
        String batch = id(submit(partner,intake,"fhir-r4-location-v1",fhir));
        assertEquals(batch,id(submit(partner,intake,"fhir-r4-location-v1",fhir)));
        assertEquals(0,db.sql("SELECT count(*) FROM staging_record WHERE raw_payload::text LIKE '%Excluded source address%'").query(Integer.class).single());
        api.perform(get(OPS + "/sources").with(operator)).andExpect(jsonPath("$[0].status").value("CURRENT"));
        String batchPath = OPS + "/batches/" + batch;
        var rows = api.perform(get(batchPath).with(operator)).andExpect(jsonPath("$[0].name").value("Synthetic Clinic"));
        String row = json.readTree(rows.andReturn().getResponse().getContentAsString()).get(0).get("id").asText();
        send(operator,batchPath + "/reconcile",Map.of("evidence","review incomplete")).andExpect(status().isConflict());
        send(operator,batchPath + "/rows/" + row,Map.of("accepted",true,"localityId",PREFIX + "811",
            "facilityType","CLINIC","ownership","PRIVATE","evidence","synthetic review")).andExpect(status().isConflict());
        send(operator,batchPath + "/rows/" + row,Map.of("accepted",true,"localityId",locality,
            "facilityType","CLINIC","ownership","PRIVATE","evidence","synthetic review")).andExpect(status().isNoContent());
        send(operator,batchPath + "/reconcile",Map.of("evidence","synthetic reconciliation")).andExpect(status().isNoContent());
        var drafts = api.perform(get(OPS + "/facilities?province=MAS").with(authority)).andExpect(jsonPath("$[0].status").value("DRAFT"));
        String facility = json.readTree(drafts.andReturn().getResponse().getContentAsString()).get(0).get("id").asText();
        var offering = Map.of("serviceId",PREFIX + "011","bookingMode","REQUEST","bookingTerms","Test appointment policy",
            "evidence","verified public fields");
        send(authority,OPS + "/facilities/" + facility + "/offerings",offering).andExpect(status().isConflict());
        send(operator,"/api/v1/operations/command",Map.of("action","VERIFY_FACILITY","id",facility,"value","Synthetic registration"))
            .andExpect(status().isNoContent());
        String listing = id(send(authority,OPS + "/facilities/" + facility + "/offerings",offering));
        send(provider,"/api/v1/pilot/provider/" + facility,Map.of()).andExpect(status().isNoContent());
        pilot(authority,"APPROVE_FACILITY",facility);
        pilot(authority,"APPROVE_OFFERING",listing);
        String publicPath = "/api/v1/service-offerings/" + listing;
        api.perform(get(publicPath)).andExpect(status().isNotFound());

        String recovery = id(send(authority,OPS + "/evidence/recovery",Map.of("environment","test","exercisedAt",recent(),
            "rpoSeconds",60,"rtoSeconds",450,"failoverVerified",true,"restoreVerified",true,"evidence","Synthetic recovery fixture")));
        String insufficient = capacity(authority,100);
        decision(authority,"OPEN",insufficient,recovery).andExpect(status().isConflict());
        String capacity = capacity(authority,250);
        decision(authority,"OPEN",capacity,recovery).andExpect(status().isNoContent());
        api.perform(get(publicPath)).andExpect(jsonPath("$.offering.facilityName").value("Synthetic Clinic"));
        db.sql("UPDATE national_coverage_sample SET sampled_at=clock_timestamp()-interval '6 minutes'").update();
        api.perform(get(publicPath)).andExpect(status().isNotFound());
        decision(authority,"OPEN",capacity,recovery).andExpect(status().isNoContent());
        api.perform(get(publicPath)).andExpect(status().isOk());
        db.sql("UPDATE national_recovery_evidence SET exercised_at=clock_timestamp()-interval '91 days'").update();
        api.perform(get(publicPath)).andExpect(status().isNotFound());
        api.perform(get("/api/v1/service-offerings/" + PREFIX + "101")).andExpect(status().isOk());
        decision(operator,"PAUSE",null,null).andExpect(status().isNoContent());

        String manualSource = PREFIX + "891";
        db.sql("""
            INSERT INTO data_source(id,name,owner,licence_reference,permitted_purpose,approval_evidence,approved_at)
            VALUES(cast(:id AS uuid),'Manual source','Synthetic','Synthetic','Test only','Synthetic',now())
            """).param("id",manualSource).update();
        configureSource(authority,manualSource,"institutional-directory-v1","manual-partner");
        String manualBatch = id(submit(operator,OPS + "/sources/" + manualSource + "/batches/manual-1","institutional-directory-v1",
            Map.of("facilities",List.of(Map.of("externalId","loc-2","name","Synthetic Annex","province","Masvingo","locality","Synthetic Centre")))));
        send(operator,OPS + "/batches/" + manualBatch + "/reconcile",Map.of("evidence","cannot accept own upload")).andExpect(status().isConflict());
        send(authority,OPS + "/sources/" + manualSource + "/revoke",Map.of("evidence","test pause")).andExpect(status().isNoContent());
        api.perform(get(OPS + "/sources").with(operator)).andExpect(jsonPath("$[?(@.status == 'CLOSED')]",hasSize(1)));
    }

    private void approveBaseline() {
        db.sql("UPDATE pilot_release SET phase='OPEN',booking_enabled=true,onboarding_enabled=true").update();
        db.sql("UPDATE pilot_readiness_check SET passed=true,evidence='test',reviewed_by='release-reviewer',reviewed_at=now()").update();
        db.sql("""
            INSERT INTO pilot_learning_decision(id,outcome,period_start,period_end,evidence,metrics,proposed_by,decided_at)
            VALUES('00000000-0000-0000-0000-000000000851','SCALE',current_date-7,current_date,'test','{}','release-reviewer',now())
            """).update();
        db.sql("""
            INSERT INTO pilot_learning_signoff(decision_id,role,subject,evidence)
            VALUES('00000000-0000-0000-0000-000000000851','PRODUCT','release-reviewer','test'),
                ('00000000-0000-0000-0000-000000000851','BUSINESS','pilot-operator','test')
            """).update();
        db.sql("""
            INSERT INTO pilot_facility_approval(facility_id,tenant_id,locality_id,province_id,evidence,approved_by)
            SELECT id,tenant_id,locality_id,province_id,'test Harare','release-reviewer' FROM pilot_eligible_facility WHERE province_name='Harare'
            """).update();
        db.sql("""
            INSERT INTO pilot_offering_approval(offering_id,facility_id,snapshot_revision,booking_mode,service_id,practitioner_id,evidence,approved_by)
            SELECT d.offering_id,d.facility_id,r.pilot_revision,d.booking_mode,d.service_id,d.practitioner_id,'test Harare','release-reviewer'
            FROM public_discovery_offering d JOIN public_directory_release r ON r.offering_id=d.offering_id WHERE d.province_name='Harare'
            """).update();
    }

    private void pilot(RequestPostProcessor actor,String action,String target) throws Exception {
        Long revision = db.sql("SELECT revision FROM pilot_release").query(Long.class).single();
        send(actor,"/api/v1/pilot/command",Map.of("action",action,"target",target,"revision",revision,"evidence","synthetic pilot decision"))
            .andExpect(status().isNoContent());
    }

    private void configureSource(RequestPostProcessor actor,String source,String version,String subject) throws Exception {
        send(actor,OPS + "/sources/" + source + "/configure",Map.of("rolloutCode","MAS","tenantId",TENANT,"partnerSubject",subject,
            "contractVersion",version,"agreementReference","synthetic source agreement","maxAgeHours",24,
            "expiresAt",Instant.now().plus(1,ChronoUnit.DAYS).toString())).andExpect(status().isNoContent());
    }

    private String capacity(RequestPostProcessor actor,int rps) throws Exception {
        return id(send(actor,OPS + "/evidence/capacity",Map.ofEntries(Map.entry("environment","test"),Map.entry("measuredAt",recent()),
            Map.entry("durationSeconds",1800),Map.entry("concurrentUsers",2000),Map.entry("searchRps",rps),Map.entry("searchP95Ms",1500),
            Map.entry("errorBasisPoints",1),Map.entry("practitioners",100000),Map.entry("facilities",25000),Map.entry("accounts",250000),
            Map.entry("appointments",1000000),Map.entry("dailyNotifications",50000),Map.entry("uptimeMinutes",43200),
            Map.entry("unavailableSeconds",60),Map.entry("evidence","Synthetic capacity fixture"))));
    }

    private ResultActions decision(RequestPostProcessor actor,String action,String capacity,String recovery) throws Exception {
        Map<String,String> body = capacity==null ? Map.of("action",action,"evidence","synthetic release decision")
            : Map.of("action",action,"evidence","synthetic release decision","capacityId",capacity,"recoveryId",recovery);
        return send(actor,AREA + "/decision",body);
    }

    private String id(ResultActions response) throws Exception {
        return json.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private ResultActions send(RequestPostProcessor actor,String path,Map<String,?> body) throws Exception {
        return api.perform(post(path).with(actor).contentType("application/json").content(json.writeValueAsBytes(body)));
    }

    private ResultActions submit(RequestPostProcessor actor,String path,String version,Map<String,?> body) throws Exception {
        return api.perform(post(path).with(actor).header("Zimedis-Contract",version).contentType("application/json").content(json.writeValueAsBytes(body)));
    }

    private static RequestPostProcessor staff(String subject) { return identity(subject,"zimedis-booking"); }
    private static RequestPostProcessor identity(String subject,String audience) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of(audience)).claim("email_verified",true).claim("acr","2"));
    }

    private static String recent() { return Instant.now().minusSeconds(1).toString(); }
}

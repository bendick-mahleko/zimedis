package zw.co.zimedis.core.discovery;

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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "zimedis.pilot.enforced=false")
@AutoConfigureMockMvc
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "ZIMEDIS_TEST_POSTGIS", matches = "true")
@Sql("/discovery-fixture.sql")
class DiscoveryTests {
    private static final String OFFER = "00000000-0000-0000-0000-00000000010";
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(
        DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));

    @Autowired MockMvc api;
    @Autowired JdbcClient jdbc;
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
    void anonymousSearchAndComparisonUseOnlyPublishedEquivalentListings() throws Exception {
        String cursor = DiscoveryController.cursor(UUID.fromString(OFFER + "1"));
        api.perform(get("/api/v1/search")
                .param("q", "river walk").param("specialty", "Primary care").param("province", "Test Province")
                .param("district", "Test District").param("facility", "Example Clinic 1").param("verified", "true")
                .param("latitude", "-17.8").param("longitude", "31.1").param("radiusKm", "10"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(1)))
            .andExpect(jsonPath("$.results[0].offering.id").value(OFFER + "1"))
            .andExpect(jsonPath("$.results[0].prices", hasSize(1)))
            .andExpect(content().string(not(containsString("PRIVATE-REVIEW-EVIDENCE"))));
        api.perform(get("/api/v1/search").param("q", "consultaton").param("limit", "1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.next").value(cursor));
        api.perform(get("/api/v1/search").param("after", cursor))
            .andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(2)))
            .andExpect(jsonPath("$.results[0].offering.id").value(OFFER + "2"))
            .andExpect(jsonPath("$.results[0].registrationFreshness").value("STALE"));
        api.perform(get("/api/v1/search").param("radiusKm", "10")).andExpect(status().isBadRequest());
        api.perform(get("/api/v1/search").param("aidPlan", "Example Plan").param("maxFee", "15"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.results", hasSize(1)));
        api.perform(get("/api/v1/service-offerings/" + OFFER + "4")).andExpect(status().isNotFound());
        api.perform(get("/api/v1/service-offerings/" + OFFER + "5")).andExpect(status().isNotFound());
        api.perform(post("/api/v1/comparisons").contentType("application/json").content(comparison(2)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.policyVersion").value("1.0"))
            .andExpect(jsonPath("$.results[0].listing.offering.id").value(OFFER + "1"))
            .andExpect(jsonPath("$.results[0].comparisonPrice.price.currency").value("USD"))
            .andExpect(jsonPath("$.results[0].comparisonPrice.price.validFrom").exists())
            .andExpect(jsonPath("$.results[0].score.total").value(47.5))
            .andExpect(jsonPath("$.results[1].selectedAid[0].aid.acceptance").value("UNKNOWN"))
            .andExpect(jsonPath("$.results[1].score.components[3].known").value(false));
        api.perform(post("/api/v1/comparisons").contentType("application/json").content(comparison(3)))
            .andExpect(status().isUnprocessableEntity());
        api.perform(post("/api/v1/comparisons").contentType("application/json").content(comparison(4)))
            .andExpect(status().isNotFound());
        api.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
        jdbc.sql("UPDATE public_directory_release SET withdrawn_at = now() WHERE offering_id = :id")
            .param("id", UUID.fromString(OFFER + "1")).update();
        api.perform(get("/api/v1/service-offerings/" + OFFER + "1")).andExpect(status().isNotFound());
    }

    private static String comparison(int second) {
        return """
            {"offeringIds":["%s","%s"],"currency":"USD","aidPlan":"Example Plan"}
            """.formatted(OFFER + "1", OFFER + second);
    }
}

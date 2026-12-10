package zw.co.zimedis.core.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

@Configuration
class SecurityConfiguration {
    @Bean
    @Order(1)
    SecurityFilterChain metricsSecurity(HttpSecurity http,
                                        @Value("${zimedis.monitoring.scrape-token:}") String token) throws Exception {
        return http.securityMatcher("/actuator/prometheus")
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a.anyRequest().access((authentication, context) -> {
                String authorization = context.getRequest().getHeader("Authorization");
                boolean allowed = token.length() >= 32 && authorization != null
                    && MessageDigest.isEqual(("Bearer " + token).getBytes(StandardCharsets.UTF_8),
                        authorization.getBytes(StandardCharsets.UTF_8));
                return new AuthorizationDecision(allowed);
            })).build();
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http) throws Exception {
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(c -> c.ignoringRequestMatchers(
                new AntPathRequestMatcher("/api/v1/comparisons", "POST"),
                new AntPathRequestMatcher("/api/v1/booking/**", "POST"),
                new AntPathRequestMatcher("/api/v1/notifications/preferences", "POST"),
                new AntPathRequestMatcher("/api/v1/notifications/sms-receipts", "POST"),
                new AntPathRequestMatcher("/api/v1/operations/command", "POST"),
                new AntPathRequestMatcher("/api/v1/pilot/**", "POST"),
                new AntPathRequestMatcher("/api/v1/national/**", "POST"),
                new AntPathRequestMatcher("/api/v1/assurance/**", "POST"),
                new AntPathRequestMatcher("/api/v1/commercial/**", "POST")))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/commercial/reviews/eligible").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/search", "/api/v1/service-offerings/{id}", "/api/v1/pilot/status",
                    "/api/v1/commercial/status", "/api/v1/commercial/outreach", "/api/v1/commercial/reviews/{id}",
                    "/api/v1/commercial/external/{id}", "/api/v1/assurance/bulletin").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/comparisons").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/notifications/sms-receipts").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/commercial/payment-receipt", "/api/v1/commercial/schedule-receipt").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()))
            .build();
    }
}

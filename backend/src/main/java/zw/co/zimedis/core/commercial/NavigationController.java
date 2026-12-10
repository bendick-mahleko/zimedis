package zw.co.zimedis.core.commercial;

import static zw.co.zimedis.core.commercial.CommercialAccess.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/commercial")
class NavigationController {
    private static final Set<String> TOPICS = Set.of("SEARCH","BOOKING","PRICE","MEDICAL_AID","ACCESSIBILITY");
    private static final Set<String> ROUTES = Set.of("/","/booking","/status");
    private static final Answer DIRECTORY = new Answer("DIRECTORY","Use the directory and its filters to explore available services.",
        "ZIMEDIS directory","/");
    private static final Answer EMERGENCY = new Answer("EMERGENCY","If you need urgent help, contact local emergency services or a healthcare professional.",
        null,null);
    private final CommercialAccess access;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final String url;
    private final String token;
    private final int budget;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(750)).build();

    NavigationController(CommercialAccess access, TransactionTemplate transactions, ObjectMapper json,
        @Value("${zimedis.commercial.navigation-url:}") String url,
        @Value("${zimedis.commercial.navigation-token:}") String token,
        @Value("${zimedis.commercial.navigation-daily-budget:100}") int budget) {
        this.access = access;
        this.transactions = transactions;
        this.json = json;
        this.url = url;
        this.token = token;
        this.budget = budget;
    }

    @PostMapping("/navigation")
    Answer answer(@AuthenticationPrincipal Jwt jwt,@RequestBody Question question) {
        var actor = VerifiedIdentity.from(jwt);
        String text = label(question.question(),300);
        if (url.isBlank() || token.length()<32 || budget<1 || !access.active(Capability.NAVIGATION)) return DIRECTORY;
        var reserved = transactions.execute(status -> {
            access.require(Capability.NAVIGATION);
            access.patient(actor);
            return access.db.sql("""
                INSERT INTO commercial_navigation_budget(local_day,requests)
                VALUES ((statement_timestamp() AT TIME ZONE 'Africa/Harare')::date,1)
                ON CONFLICT(local_day) DO UPDATE SET requests=commercial_navigation_budget.requests+1
                WHERE commercial_navigation_budget.requests<:budget
                """).param("budget",budget).update()==1;
        });
        if (!Boolean.TRUE.equals(reserved)) return DIRECTORY;
        Classification result = classify(text);
        if (result==null || !access.active(Capability.NAVIGATION)) return DIRECTORY;
        if ("EMERGENCY".equals(result.kind())) return EMERGENCY;
        if (!"TOPIC".equals(result.kind()) || result.topic()==null || !TOPICS.contains(result.topic())) return DIRECTORY;
        return access.db.sql("""
            SELECT s.public_text,s.title,s.public_url FROM commercial_navigation_source s JOIN data_source d ON d.id=s.source_id
            WHERE s.topic=:topic AND s.revoked_at IS NULL AND s.expires_at>statement_timestamp() AND d.approved_at<=statement_timestamp()
            ORDER BY s.expires_at DESC,s.id LIMIT 1
            """).param("topic",result.topic()).query((rs,row) -> new Answer("TOPIC",rs.getString(1),rs.getString(2),rs.getString(3)))
            .optional().orElse(DIRECTORY);
    }

    @PostMapping("/operations/navigation")
    @Transactional
    SourceReference approve(@AuthenticationPrincipal Jwt jwt,@RequestBody Source source) {
        var actor = VerifiedIdentity.from(jwt);
        access.releaseAuthority(actor);
        var now = OffsetDateTime.now();
        if (source.sourceId()==null || source.topic()==null || !TOPICS.contains(source.topic()) || source.url()==null
            || !ROUTES.contains(source.url()) || source.expiresAt()==null || !source.expiresAt().isAfter(now)
            || source.expiresAt().isAfter(now.plusDays(90))) throw bad("Select an approved public source and expiry");
        UUID id = UUID.randomUUID();
        int created = access.db.sql("""
            INSERT INTO commercial_navigation_source(id,source_id,topic,title,public_text,public_url,expires_at,approved_by)
            SELECT :id,d.id,:topic,:title,:text,:url,:expiry,:actor FROM data_source d WHERE d.id=:source AND d.approved_at<=statement_timestamp()
            """).param("id",id).param("source",source.sourceId()).param("topic",source.topic())
            .param("title",label(source.title(),120)).param("text",label(source.text(),500)).param("url",source.url())
            .param("expiry",source.expiresAt()).param("actor",actor.subject()).update();
        if (created==0) throw missing();
        access.audit(actor,"NAVIGATION_SOURCE_APPROVED",id,"APPROVED");
        return new SourceReference(id);
    }

    @GetMapping("/operations/navigation")
    @Transactional
    List<SourceStatus> sources(@AuthenticationPrincipal Jwt jwt) {
        access.releaseAuthority(VerifiedIdentity.from(jwt));
        return access.db.sql("""
            SELECT id,topic,title,expires_at,revoked_at FROM commercial_navigation_source ORDER BY expires_at DESC LIMIT 200
            """).query((rs,row) -> new SourceStatus(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
            rs.getObject(4,OffsetDateTime.class),rs.getObject(5,OffsetDateTime.class))).list();
    }

    @PostMapping("/operations/navigation/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void revoke(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        var actor = VerifiedIdentity.from(jwt);
        access.releaseAuthority(actor);
        if (access.db.sql("UPDATE commercial_navigation_source SET revoked_at=clock_timestamp() WHERE id=:id AND revoked_at IS NULL")
            .param("id",id).update()==0) throw missing();
        access.audit(actor,"NAVIGATION_SOURCE_REVOKED",id,"REVOKED");
    }

    private Classification classify(String question) {
        try {
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2))
                .header("Content-Type","application/json").header("Authorization","Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(new Question(question)))).build();
            var response = client.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                if (response.statusCode()!=200) return null;
                byte[] result = body.readNBytes(1025);
                return result.length<=1024 ? json.readValue(result,Classification.class) : null;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.io.IOException | IllegalArgumentException ex) { return null; }
    }

    record Question(String question) {}
    record Classification(String kind,String topic) {}
    record Answer(String kind,String text,String citation,String url) {}
    record Source(UUID sourceId,String topic,String title,String text,String url,OffsetDateTime expiresAt) {}
    record SourceReference(UUID id) {}
    record SourceStatus(UUID id,String topic,String title,OffsetDateTime expiresAt,OffsetDateTime revokedAt) {}
}

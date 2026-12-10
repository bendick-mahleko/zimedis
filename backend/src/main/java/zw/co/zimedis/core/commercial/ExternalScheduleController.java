package zw.co.zimedis.core.commercial;

import static zw.co.zimedis.core.commercial.CommercialAccess.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/commercial")
class ExternalScheduleController {
    private final CommercialAccess access;
    private final ObjectMapper json;
    private final String origin;
    private final String secret;

    ExternalScheduleController(CommercialAccess access, ObjectMapper json,
        @Value("${zimedis.commercial.schedule-origin:}") String origin,
        @Value("${zimedis.commercial.schedule-secret:}") String secret) {
        this.access = access;
        this.json = json;
        this.origin = origin;
        this.secret = secret;
    }

    @GetMapping("/external/{id}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Availability availability(@PathVariable UUID id) {
        if (!access.active(Capability.EXTERNAL_SCHEDULE)) return new Availability(null, List.of());
        return access.db.sql("""
            SELECT c.id,c.booking_url FROM commercial_external_connection c
            JOIN pilot_public_offering p ON p.offering_id=c.offering_id AND p.facility_id=c.facility_id
            JOIN facility f ON f.id=c.facility_id AND f.tenant_id=c.tenant_id
            WHERE c.offering_id=:id AND c.revoked_at IS NULL
                AND c.refreshed_at>statement_timestamp()-interval '10 minutes'
            """).param("id",id).query((rs,row) -> new Connection(rs.getObject(1,UUID.class),rs.getString(2)))
            .optional().filter(connection -> trusted(connection.bookingUrl())).map(connection -> new Availability(
                connection.bookingUrl(),access.db.sql("""
                    SELECT starts_at,ends_at FROM commercial_external_slot
                    WHERE connection_id=:id AND starts_at>statement_timestamp() ORDER BY starts_at LIMIT 30
                    """).param("id",connection.id()).query((rs,row) ->
                    new Window(rs.getObject(1,OffsetDateTime.class),rs.getObject(2,OffsetDateTime.class))).list()))
            .orElseGet(() -> new Availability(null,List.of()));
    }

    @GetMapping("/operations/external")
    @Transactional
    List<Map<String,Object>> connections(@AuthenticationPrincipal Jwt jwt) {
        access.releaseAuthority(VerifiedIdentity.from(jwt));
        return access.db.sql("""
            SELECT id,offering_id,booking_url,contract_evidence,revision,refreshed_at,revoked_at
            FROM commercial_external_connection ORDER BY offering_id LIMIT 200
            """).query().listOfRows();
    }

    @PostMapping("/operations/external")
    @Transactional
    Connection provision(@AuthenticationPrincipal Jwt jwt,@RequestBody Provision request) {
        var actor = VerifiedIdentity.from(jwt);
        access.releaseAuthority(actor);
        if (!trusted(request.bookingUrl()) || secret.length()<32) throw bad("Configure the authorised schedule origin and receipt secret");
        var offering = access.offering(request.offeringId());
        UUID id = UUID.randomUUID();
        int created = access.db.sql("""
            INSERT INTO commercial_external_connection(id,offering_id,facility_id,tenant_id,booking_url,contract_evidence)
            VALUES(:id,:offering,:facility,:tenant,:url,:evidence)
            ON CONFLICT DO NOTHING
            """).param("id",id).param("offering",offering.id()).param("facility",offering.facility())
            .param("tenant",offering.tenant()).param("url",request.bookingUrl())
            .param("evidence",label(request.evidence(),250)).update();
        if (created==0) throw conflict("A connection already exists for this offering");
        access.audit(actor,"EXTERNAL_SCHEDULE_PROVISIONED",id,"APPROVED");
        return new Connection(id,request.bookingUrl());
    }

    @PostMapping("/operations/external/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void revoke(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        var actor = VerifiedIdentity.from(jwt);
        access.releaseAuthority(actor);
        if (access.db.sql("UPDATE commercial_external_connection SET revoked_at=clock_timestamp() WHERE id=:id AND revoked_at IS NULL")
            .param("id",id).update()==0) throw missing();
        access.audit(actor,"EXTERNAL_SCHEDULE_REVOKED",id,"REVOKED");
    }

    @PostMapping("/schedule-receipt")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void receive(@RequestHeader("X-Zimedis-Timestamp") String timestamp,@RequestHeader("X-Zimedis-Signature") String signature,
        HttpServletRequest request) {
        byte[] raw = SignedCommercialEvent.read(secret,timestamp,signature,request,65536);
        access.require(Capability.EXTERNAL_SCHEDULE);
        Snapshot event;
        try { event = json.readValue(raw,Snapshot.class); }
        catch (Exception ex) { throw bad("Invalid schedule snapshot"); }
        if (event==null || event.connectionId()==null || event.revision()==null || event.revision()<0
            || event.slots()==null || event.slots().size()>250) throw bad("Invalid schedule snapshot");
        String reference = SignedCommercialEvent.reference(event.eventId());
        long current = access.db.sql("""
            SELECT c.revision FROM commercial_external_connection c
            JOIN pilot_public_offering p ON p.offering_id=c.offering_id AND p.facility_id=c.facility_id
            JOIN facility f ON f.id=c.facility_id AND f.tenant_id=c.tenant_id
            WHERE c.id=:id AND c.revoked_at IS NULL FOR UPDATE OF c
            """).param("id",event.connectionId()).query(Long.class).optional().orElseThrow(CommercialAccess::missing);
        int added = access.db.sql("""
            INSERT INTO commercial_schedule_inbox(connection_id,event_id,revision) VALUES(:id,:event,:version)
            ON CONFLICT DO NOTHING
            """).param("id",event.connectionId()).param("event",reference).param("version",event.revision()).update();
        if (added==0 || event.revision()<=current) return;
        var references = new HashSet<String>();
        var now = OffsetDateTime.now();
        access.db.sql("DELETE FROM commercial_external_slot WHERE connection_id=:id").param("id",event.connectionId()).update();
        for (Slot slot : event.slots()) {
            if (slot==null || slot.startsAt()==null || slot.endsAt()==null || !slot.endsAt().isAfter(slot.startsAt())
                || !slot.endsAt().isAfter(now) || slot.endsAt().isAfter(now.plusDays(90))
                || !references.add(SignedCommercialEvent.reference(slot.reference()))) throw bad("Invalid schedule window");
            access.db.sql("""
                INSERT INTO commercial_external_slot(connection_id,slot_reference,starts_at,ends_at)
                VALUES(:id,:reference,:starts,:ends)
                """).param("id",event.connectionId()).param("reference",slot.reference())
                .param("starts",slot.startsAt()).param("ends",slot.endsAt()).update();
        }
        access.db.sql("UPDATE commercial_external_connection SET revision=:version,refreshed_at=clock_timestamp() WHERE id=:id")
            .param("version",event.revision()).param("id",event.connectionId()).update();
    }

    private boolean trusted(String value) {
        try {
            var url = URI.create(value);
            return value.length()<=1000 && "https".equals(url.getScheme()) && url.getHost()!=null && url.getUserInfo()==null
                && url.getFragment()==null && origin.equals("https://" + url.getRawAuthority());
        } catch (IllegalArgumentException | NullPointerException ex) { return false; }
    }

    record Provision(UUID offeringId, String bookingUrl, String evidence) {}
    record Connection(UUID id, String bookingUrl) {}
    record Window(OffsetDateTime startsAt, OffsetDateTime endsAt) {}
    record Availability(String bookingUrl, List<Window> windows) {}
    record Slot(String reference, OffsetDateTime startsAt, OffsetDateTime endsAt) {}
    record Snapshot(UUID connectionId, String eventId, Long revision, List<Slot> slots) {}
}

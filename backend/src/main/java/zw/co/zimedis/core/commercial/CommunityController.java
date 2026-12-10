package zw.co.zimedis.core.commercial;

import static zw.co.zimedis.core.commercial.CommercialAccess.*;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/commercial")
@Transactional
class CommunityController {
    private final CommercialAccess access;

    CommunityController(CommercialAccess access) { this.access=access; }

    @GetMapping("/outreach")
    List<Map<String,Object>> outreach() {
        return !access.active(Capability.OUTREACH) ? List.of() : access.db.sql("""
            SELECT e.id,d.service_name,d.facility_name,d.locality_name,e.starts_at,
                e.capacity-(SELECT count(*) FROM commercial_outreach_interest i WHERE i.event_id=e.id) AS places_remaining
            FROM commercial_outreach e JOIN pilot_public_offering d ON d.offering_id=e.offering_id AND d.facility_id=e.facility_id
            WHERE e.status='APPROVED' AND e.starts_at>statement_timestamp() ORDER BY e.starts_at,e.id LIMIT 100
            """).query().listOfRows();
    }

    @PostMapping("/outreach")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void proposeOutreach(@AuthenticationPrincipal Jwt jwt,@RequestBody Outreach body) {
        var actor=VerifiedIdentity.from(jwt);
        access.require(Capability.OUTREACH);
        var offering=access.offering(body.offeringId());
        access.provider(actor,offering.tenant());
        if (body.startsAt()==null || !body.startsAt().isAfter(Instant.now()) || body.startsAt().isAfter(Instant.now().plus(365,ChronoUnit.DAYS))
            || body.capacity()==null || body.capacity()<1 || body.capacity()>500) throw bad("Choose a future event and valid capacity");
        UUID id=UUID.randomUUID();
        access.db.sql("""
            INSERT INTO commercial_outreach(id,offering_id,facility_id,tenant_id,starts_at,capacity,status,proposed_by)
            VALUES (:id,:offering,:facility,:tenant,:start,:capacity,'PROPOSED',:actor)
            """).param("id",id).param("offering",offering.id()).param("facility",offering.facility()).param("tenant",offering.tenant())
            .param("start",Timestamp.from(body.startsAt())).param("capacity",body.capacity()).param("actor",actor.subject()).update();
        access.audit(actor,"OUTREACH_PROPOSED",id,"PROPOSED");
    }

    @GetMapping("/operations/outreach")
    List<Map<String,Object>> outreachQueue(@AuthenticationPrincipal Jwt jwt) {
        access.operator(VerifiedIdentity.from(jwt));
        return access.db.sql("""
            SELECT id,offering_id,starts_at,capacity,status,reviewed_at FROM commercial_outreach
            ORDER BY CASE status WHEN 'PROPOSED' THEN 0 ELSE 1 END,starts_at DESC LIMIT 100
            """).query().listOfRows();
    }

    @PostMapping("/operations/outreach/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decide(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Decision body) {
        var actor=VerifiedIdentity.from(jwt);
        access.operator(actor);
        String evidence=label(body.evidence(),240);
        if ("APPROVE".equals(body.action())) {
            access.require(Capability.OUTREACH);
            changed(access.db.sql("""
                UPDATE commercial_outreach e SET status='APPROVED',decision_reference=:evidence,reviewed_at=clock_timestamp()
                WHERE id=:id AND status IN ('PROPOSED','APPROVED') AND proposed_by<>:actor AND starts_at>statement_timestamp()
                    AND EXISTS(SELECT 1 FROM pilot_public_offering d WHERE d.offering_id=e.offering_id AND d.facility_id=e.facility_id)
                """).param("id",id).param("actor",actor.subject()).param("evidence",evidence).update());
        } else if ("CANCEL".equals(body.action())) {
            changed(access.db.sql("UPDATE commercial_outreach SET status='CANCELLED',decision_reference=:ref WHERE id=:id AND status<>'CANCELLED'")
                .param("id",id).param("ref",evidence).update());
            access.db.sql("""
                INSERT INTO commercial_patient_notice(patient_id,kind,reference)
                SELECT patient_id,'OUTREACH_CANCELLED',event_id FROM commercial_outreach_interest WHERE event_id=:id
                """).param("id",id).update();
        } else throw bad("Unknown outreach action");
        access.audit(actor,"OUTREACH_" + body.action(),id,evidence);
    }

    @PostMapping("/outreach/{id}/interest")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void interest(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        access.require(Capability.OUTREACH);
        UUID patient=access.patient(VerifiedIdentity.from(jwt));
        int capacity=access.db.sql("""
            SELECT e.capacity FROM commercial_outreach e WHERE e.id=:id AND e.status='APPROVED' AND e.starts_at>statement_timestamp()
                AND EXISTS (SELECT 1 FROM pilot_public_offering d WHERE d.offering_id=e.offering_id AND d.facility_id=e.facility_id)
            FOR UPDATE
            """).param("id",id).query(Integer.class).optional().orElseThrow(CommercialAccess::missing);
        if (access.db.sql("SELECT EXISTS(SELECT 1 FROM commercial_outreach_interest WHERE event_id=:id AND patient_id=:patient)")
            .param("id",id).param("patient",patient).query(Boolean.class).single()) return;
        if (access.db.sql("SELECT count(*) FROM commercial_outreach_interest WHERE event_id=:id")
            .param("id",id).query(Long.class).single()>=capacity) throw conflict("This event is full");
        access.db.sql("INSERT INTO commercial_outreach_interest(event_id,patient_id) VALUES (:id,:patient)")
            .param("id",id).param("patient",patient).update();
        notice(patient,"OUTREACH_INTEREST_RECORDED",id);
    }

    @GetMapping("/notices")
    List<Map<String,Object>> notices(@AuthenticationPrincipal Jwt jwt) {
        return access.db.sql("SELECT id,kind,reference,created_at FROM commercial_patient_notice WHERE patient_id=:patient ORDER BY created_at DESC LIMIT 100")
            .param("patient",access.patient(VerifiedIdentity.from(jwt))).query().listOfRows();
    }

    @PostMapping("/referrals/consent")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void consent(@AuthenticationPrincipal Jwt jwt,@RequestBody Consent body) {
        var actor=VerifiedIdentity.from(jwt);
        access.require(Capability.OUTREACH);
        UUID patient=access.patient(actor);
        if (!Boolean.TRUE.equals(body.accepted()) || body.appointmentId()==null || body.targetOfferingId()==null) throw bad("Explicit referral consent is required");
        var target=access.offering(body.targetOfferingId());
        access.db.sql("""
            UPDATE commercial_referral SET status='EXPIRED',updated_at=clock_timestamp()
            WHERE source_appointment_id=:appt AND target_offering_id=:offering AND patient_id=:patient
                AND status IN ('CONSENTED','REQUESTED','ACCEPTED') AND consent_expires_at<=statement_timestamp()
            """).param("appt",body.appointmentId()).param("offering",target.id()).param("patient",patient).update();
        UUID id=UUID.randomUUID();
        changed(access.db.sql("""
            INSERT INTO commercial_referral(id,source_appointment_id,patient_id,source_tenant_id,target_offering_id,
                target_facility_id,target_tenant_id,status,consent_expires_at)
            SELECT :id,a.id,a.patient_id,a.tenant_id,:offering,:facility,:tenant,'CONSENTED',clock_timestamp()+interval '30 days'
            FROM appointment a WHERE a.id=:appt AND a.patient_id=:patient AND a.status IN ('CONFIRMED','COMPLETED') AND a.tenant_id<>:tenant
            ON CONFLICT DO NOTHING
            """).param("id",id).param("offering",target.id()).param("facility",target.facility()).param("tenant",target.tenant())
            .param("appt",body.appointmentId()).param("patient",patient).update());
        access.audit(actor,"REFERRAL_CONSENTED",id,"LIMITED_COORDINATION");
    }

    @GetMapping("/referrals")
    List<Map<String,Object>> referrals(@AuthenticationPrincipal Jwt jwt) {
        return access.db.sql("""
            SELECT r.id,CASE WHEN r.status IN ('CONSENTED','REQUESTED','ACCEPTED') AND r.consent_expires_at<=statement_timestamp()
                THEN 'EXPIRED' ELSE r.status END AS status,r.consent_expires_at,f.name AS destination
            FROM commercial_referral r JOIN facility f ON f.id=r.target_facility_id
            WHERE r.patient_id=:patient ORDER BY r.updated_at DESC LIMIT 100
            """).param("patient",access.patient(VerifiedIdentity.from(jwt))).query().listOfRows();
    }

    @GetMapping("/referrals/tenants/{tenant}")
    List<Map<String,Object>> providerReferrals(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID tenant) {
        access.require(Capability.OUTREACH);
        access.provider(VerifiedIdentity.from(jwt),tenant);
        return access.db.sql("""
            SELECT r.id,r.status,r.consent_expires_at,f.name AS destination,
                CASE WHEN r.source_tenant_id=:tenant THEN 'SOURCE' ELSE 'TARGET' END AS direction
            FROM commercial_referral r JOIN facility f ON f.id=r.target_facility_id
            JOIN booking_account patient ON patient.id=r.patient_id AND patient.suspended_at IS NULL AND patient.consent_at IS NOT NULL
            WHERE (r.source_tenant_id=:tenant OR (r.target_tenant_id=:tenant AND r.status IN ('REQUESTED','ACCEPTED','DECLINED')))
                AND r.status<>'WITHDRAWN' AND r.consent_expires_at>statement_timestamp()
            ORDER BY r.updated_at DESC LIMIT 100
            """).param("tenant",tenant).query().listOfRows();
    }

    @PostMapping("/referrals/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void referralAction(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Decision body) {
        var actor=VerifiedIdentity.from(jwt);
        String action=label(body.action(),30);
        if (action.equals("WITHDRAW")) {
            changed(access.db.sql("""
                UPDATE commercial_referral SET status='WITHDRAWN',updated_at=clock_timestamp()
                WHERE id=:id AND patient_id=:patient AND status<>'WITHDRAWN'
                """).param("id",id).param("patient",access.payer(actor)).update());
        } else {
            access.require(Capability.OUTREACH);
            var row=access.db.sql("""
                SELECT * FROM commercial_referral WHERE id=:id AND consent_expires_at>statement_timestamp()
                FOR UPDATE
                """).param("id",id).query((rs,i)->new Referral(rs.getObject("patient_id",UUID.class),
                rs.getObject("source_tenant_id",UUID.class),rs.getObject("target_tenant_id",UUID.class),
                rs.getObject("target_offering_id",UUID.class),rs.getObject("target_facility_id",UUID.class),rs.getString("status")))
                .optional().orElseThrow(CommercialAccess::missing);
            boolean submit=action.equals("SEND");
            if (!submit && !List.of("ACCEPT","DECLINE").contains(action)) throw bad("Unknown referral action");
            access.provider(actor,submit ? row.source() : row.target());
            var target=access.offering(row.offering());
            if (!row.status().equals(submit ? "CONSENTED" : "REQUESTED") || !target.tenant().equals(row.target())
                || !target.facility().equals(row.facility())) throw conflict("Referral consent or destination changed");
            access.db.sql("""
                SELECT id FROM booking_account WHERE id=:id AND suspended_at IS NULL AND consent_at IS NOT NULL FOR SHARE
                """).param("id",row.patient()).query(UUID.class).optional().orElseThrow(CommercialAccess::missing);
            String next=submit ? "REQUESTED" : action.equals("ACCEPT") ? "ACCEPTED" : "DECLINED";
            access.db.sql("UPDATE commercial_referral SET status=:next,updated_at=clock_timestamp() WHERE id=:id")
                .param("next",next).param("id",id).update();
            notice(row.patient(),"REFERRAL_" + next,id);
        }
        access.audit(actor,"REFERRAL_" + action,id,"COORDINATION_STATUS");
    }

    @GetMapping("/reviews/eligible")
    List<Map<String,Object>> reviewCandidates(@AuthenticationPrincipal Jwt jwt) {
        if (!access.active(Capability.REVIEWS)) return List.of();
        return access.db.sql("""
            SELECT a.id,a.service_name,a.facility_name FROM appointment a JOIN pilot_public_offering d ON d.offering_id=a.offering_id
            WHERE a.patient_id=:patient AND a.status='COMPLETED'
                AND NOT EXISTS(SELECT 1 FROM commercial_review r WHERE r.appointment_id=a.id)
            ORDER BY a.created_at DESC LIMIT 50
            """).param("patient",access.patient(VerifiedIdentity.from(jwt))).query().listOfRows();
    }

    @PostMapping("/reviews")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@AuthenticationPrincipal Jwt jwt,@RequestBody Review body) {
        var actor=VerifiedIdentity.from(jwt);
        access.require(Capability.REVIEWS);
        UUID patient=access.patient(actor);
        String topic=one(body.topic(),"COMMUNICATION","SCHEDULING","ACCESSIBILITY");
        String experience=one(body.experience(),"EASY","MIXED","DIFFICULT");
        changed(access.db.sql("""
            INSERT INTO commercial_review(appointment_id,offering_id,tenant_id,patient_id,topic,experience,status)
            SELECT a.id,a.offering_id,a.tenant_id,a.patient_id,:topic,:experience,'PENDING'
            FROM appointment a JOIN pilot_public_offering d ON d.offering_id=a.offering_id AND d.facility_id=a.facility_id
            WHERE a.id=:appt AND a.patient_id=:patient AND a.status='COMPLETED'
                AND NOT EXISTS(SELECT 1 FROM booking_provider_membership m WHERE m.tenant_id=a.tenant_id AND m.subject=:actor
                    AND m.revoked_at IS NULL AND (m.expires_at IS NULL OR m.expires_at>statement_timestamp()))
            ON CONFLICT DO NOTHING
            """).param("appt",body.appointmentId()).param("patient",patient).param("actor",actor.subject())
            .param("topic",topic).param("experience",experience).update());
    }

    @GetMapping("/reviews/{id}")
    List<Map<String,Object>> published(@PathVariable UUID id) {
        return !access.active(Capability.REVIEWS) ? List.of() : access.db.sql("""
            SELECT topic,experience,count(DISTINCT r.patient_id) AS responses FROM commercial_review r
            JOIN pilot_public_offering d ON d.offering_id=r.offering_id
            JOIN facility f ON f.id=d.facility_id AND f.tenant_id=r.tenant_id
            WHERE r.offering_id=:id AND r.status='PUBLISHED' GROUP BY topic,experience
            HAVING count(DISTINCT r.patient_id)>=3 ORDER BY topic,experience
            """).param("id",id).query().listOfRows();
    }

    @GetMapping("/operations/reviews")
    List<Map<String,Object>> moderation(@AuthenticationPrincipal Jwt jwt) {
        access.operator(VerifiedIdentity.from(jwt));
        return access.db.sql("""
            SELECT id,offering_id,topic,experience,status,dispute_reference FROM commercial_review
            ORDER BY CASE WHEN status IN ('PENDING','DISPUTED') THEN 0 ELSE 1 END,created_at DESC LIMIT 100
            """).query().listOfRows();
    }

    @GetMapping("/reviews/tenants/{tenant}")
    List<Map<String,Object>> providerReviews(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID tenant) {
        access.require(Capability.REVIEWS);
        access.provider(VerifiedIdentity.from(jwt),tenant);
        return access.db.sql("""
            SELECT id AS review_id,offering_id,topic,experience,status FROM commercial_review
            WHERE tenant_id=:tenant AND status IN ('PUBLISHED','DISPUTED') ORDER BY created_at DESC LIMIT 100
            """).param("tenant",tenant).query().listOfRows();
    }

    @PostMapping("/reviews/{id}/dispute")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void dispute(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Decision body) {
        var actor=VerifiedIdentity.from(jwt);
        access.require(Capability.REVIEWS);
        UUID tenant=access.db.sql("SELECT tenant_id FROM commercial_review WHERE id=:id")
            .param("id",id).query(UUID.class).optional().orElseThrow(CommercialAccess::missing);
        access.provider(actor,tenant);
        String reference=label(body.evidence(),240);
        changed(access.db.sql("""
            UPDATE commercial_review SET status='DISPUTED',dispute_reference=:ref WHERE id=:id AND status='PUBLISHED'
            """).param("id",id).param("ref",reference).update());
        access.audit(actor,"REVIEW_DISPUTED",id,reference);
    }

    @PostMapping("/operations/reviews/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void moderate(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Decision body) {
        var actor=VerifiedIdentity.from(jwt);
        access.operator(actor);
        String next=one(body.action(),"PUBLISHED","REJECTED");
        if (next.equals("PUBLISHED")) access.require(Capability.REVIEWS);
        String reference=label(body.evidence(),240);
        changed(access.db.sql("""
            UPDATE commercial_review SET status=:status,decision_reference=:ref
            WHERE id=:id AND status IN ('PENDING','DISPUTED')
            """).param("id",id).param("ref",reference).param("status",next).update());
        access.audit(actor,"REVIEW_" + next,id,reference);
    }

    private void notice(UUID patient,String kind,UUID reference) {
        access.db.sql("INSERT INTO commercial_patient_notice(patient_id,kind,reference) VALUES (:patient,:kind,:ref)")
            .param("patient",patient).param("kind",kind).param("ref",reference).update();
    }

    private static void changed(int count) { if (count!=1) throw conflict("The authorised record changed or is unavailable"); }

    private static String one(String value,String... choices) {
        if (value==null || !List.of(choices).contains(value)) throw bad("Invalid selection");
        return value;
    }

    record Outreach(UUID offeringId, Instant startsAt, Integer capacity) {}
    record Consent(UUID appointmentId, UUID targetOfferingId, Boolean accepted) {}
    record Review(UUID appointmentId, String topic, String experience) {}
    record Decision(String action, String evidence) {}
    private record Referral(UUID patient,UUID source,UUID target,UUID offering,UUID facility,String status) {}
}

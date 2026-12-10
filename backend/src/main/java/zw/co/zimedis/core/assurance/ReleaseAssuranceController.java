package zw.co.zimedis.core.assurance;

import static zw.co.zimedis.core.assurance.AssuranceAccess.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.pilot.PilotDiscoveryMetrics;

@RestController
@RequestMapping("/api/v1/assurance")
@Transactional
class ReleaseAssuranceController {
    private static final Set<String> SERVICES = Set.of("DIRECTORY","BOOKING","MESSAGING","PAYMENTS","IDENTITY","OTHER");
    private static final Set<String> SEVERITIES = Set.of("MINOR","MAJOR","CRITICAL");
    private static final Set<String> FLAGS = Set.of("LIVE_BOOKING","NOTIFICATION_DELIVERY");
    private final AssuranceAccess access;
    private final PilotDiscoveryMetrics discovery;

    ReleaseAssuranceController(AssuranceAccess access,PilotDiscoveryMetrics discovery) {
        this.access = access;
        this.discovery = discovery;
    }

    @GetMapping("/bulletin")
    @Transactional(readOnly=true)
    Bulletin bulletin() {
        var incidents = access.db.sql("""
            SELECT id,service,severity,CASE WHEN state='REVIEWED' THEN 'RESOLVED' ELSE state END AS state,
                public_title AS title,public_update AS message,updated_at
            FROM assurance_incident WHERE public_title IS NOT NULL
                AND (resolved_at IS NULL OR resolved_at>statement_timestamp()-interval '14 days')
            ORDER BY CASE WHEN resolved_at IS NULL THEN 0 ELSE 1 END,updated_at DESC,id LIMIT 20
            """).query().listOfRows();
        var releases = access.db.sql("""
            SELECT version,release_note AS summary,updated_at AS published_at FROM assurance_release
            WHERE state='PROMOTED' ORDER BY updated_at DESC,id LIMIT 10
            """).query().listOfRows();
        var provinces = access.db.sql("""
            SELECT r.name FROM national_public_province n JOIN national_province_rollout r ON r.province_id=n.province_id ORDER BY r.name
            """).query(String.class).list();
        return new Bulletin(incidents,releases,provinces,discovery.rankingVersion());
    }

    @GetMapping("/operations/releases")
    List<Map<String,Object>> releases(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt);
        return access.db.sql("""
            SELECT * FROM assurance_release
            ORDER BY CASE WHEN state IN ('DRAFT','CANARY','ROLLBACK_REQUIRED') THEN 0 ELSE 1 END,updated_at DESC,id LIMIT 75
            """).query().listOfRows();
    }

    @PostMapping("/operations/releases")
    Reference prepare(@AuthenticationPrincipal Jwt jwt,@RequestBody Preparation body) {
        String actor = access.operator(jwt);
        String version = reference(body.version());
        if (body.flagCode()!=null && !FLAGS.contains(body.flagCode())) throw bad("Choose an existing feature flag");
        UUID id;
        try {
            id = access.db.sql("""
                INSERT INTO assurance_release(version,artifact,scope,prepared_by,readiness_reference,rollback_reference,flag_code,
                    minimum_requests,max_p95_ms,max_error_bps)
                VALUES(:version,:artifact,:scope,:actor,:readiness,:rollback,:flag,:minimum,:p95,:errors) RETURNING id
                """).param("version",version).param("artifact",reference(body.artifact())).param("scope",label(body.scope(),240))
                .param("actor",actor).param("readiness",reference(body.readinessReference())).param("rollback",reference(body.rollbackReference()))
                .param("flag",body.flagCode()).param("minimum",range(body.minimumRequests(),1,100000000))
                .param("p95",range(body.maxP95Ms(),1,60000)).param("errors",range(body.maxErrorBps(),0,10000)).query(UUID.class).single();
        } catch (DuplicateKeyException ex) { throw conflict("That release version already exists"); }
        access.audit(actor,"RELEASE_PREPARED","ASSURANCE_RELEASE",id,"DRAFT");
        return new Reference(id);
    }

    @PostMapping("/operations/releases/{id}")
    ReleaseState change(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody ReleaseDecision body) {
        String action = label(body.action(),12);
        String actor = action.equals("ROLLBACK") ? access.operator(jwt) : access.authority(jwt);
        String evidence = reference(body.evidence());
        var release = access.db.sql("""
            SELECT state,prepared_by,flag_code,minimum_requests,max_p95_ms,max_error_bps FROM assurance_release WHERE id=:id FOR UPDATE
            """).param("id",id).query((rs,row) -> new Release(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4),rs.getInt(5),rs.getInt(6)))
            .optional().orElseThrow(AssuranceAccess::missing);
        if (!action.equals("ROLLBACK") && actor.equals(release.preparedBy())) throw forbidden();
        String state = switch(action) {
            case "CANARY" -> startCanary(id,release,actor,evidence,body.percent());
            case "ASSESS" -> assess(id,release,evidence,body);
            case "ROLLBACK" -> {
                if (!Set.of("CANARY","PROMOTED","ROLLBACK_REQUIRED").contains(release.state())) throw conflict("This release has no active rollout");
                disableFlag(release.flag());
                access.db.sql("""
                    UPDATE assurance_release SET state='ROLLED_BACK',assessment_reference=:evidence,updated_at=clock_timestamp()
                    WHERE id=:id
                    """).param("evidence",evidence).param("id",id).update();
                yield "ROLLED_BACK";
            }
            default -> throw bad("Choose CANARY, ASSESS or ROLLBACK");
        };
        access.audit(actor,"RELEASE_" + action,"ASSURANCE_RELEASE",id,state + ":" + evidence);
        return new ReleaseState(state);
    }

    private String startCanary(UUID id,Release release,String actor,String evidence,Integer percent) {
        if (!"DRAFT".equals(release.state())) throw conflict("Only a draft can enter a canary");
        try {
            access.db.sql("""
                UPDATE assurance_release SET state='CANARY',approved_by=:actor,canary_reference=:evidence,
                    canary_percent=:percent,canary_started_at=clock_timestamp(),updated_at=clock_timestamp() WHERE id=:id
                """).param("actor",actor).param("evidence",evidence).param("percent",range(percent,1,25)).param("id",id).update();
        } catch (DuplicateKeyException ex) { throw conflict("A canary or rollback already controls this feature flag"); }
        return "CANARY";
    }

    private String assess(UUID id,Release release,String evidence,ReleaseDecision body) {
        if (!"CANARY".equals(release.state())) throw conflict("Start an approved canary first");
        int requests = range(body.requests(),1,100000000);
        int errors = range(body.errors(),0,requests);
        int p95 = range(body.p95Ms(),1,600000);
        if (requests<release.minimum()) throw conflict("The observation has not reached the minimum sample");
        boolean passed = p95<=release.maxP95() && (long) errors*10000<=(long) requests*release.maxErrors();
        String state = passed ? "PROMOTED" : "ROLLBACK_REQUIRED";
        String note = passed ? label(body.releaseNote(),500) : null;
        if (!passed) disableFlag(release.flag());
        access.db.sql("""
            UPDATE assurance_release SET state=:state,assessment_reference=:evidence,requests=:requests,errors=:errors,
                p95_ms=:p95,release_note=:note,updated_at=clock_timestamp() WHERE id=:id
            """).param("state",state).param("evidence",evidence).param("requests",requests).param("errors",errors)
            .param("p95",p95).param("note",note).param("id",id).update();
        return state;
    }

    private void disableFlag(String code) {
        if (code!=null) access.db.sql("UPDATE operations_feature_flag SET enabled=false,updated_at=clock_timestamp() WHERE code=:code")
            .param("code",code).update();
    }

    @GetMapping("/operations/incidents")
    List<Map<String,Object>> incidents(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt);
        return access.db.sql("""
            SELECT * FROM assurance_incident ORDER BY CASE WHEN state='REVIEWED' THEN 1 ELSE 0 END,updated_at DESC,id LIMIT 100
            """).query().listOfRows();
    }

    @PostMapping("/operations/incidents")
    Reference openIncident(@AuthenticationPrincipal Jwt jwt,@RequestBody IncidentReport body) {
        String actor = access.operator(jwt);
        if (body.service()==null || !SERVICES.contains(body.service()) || body.severity()==null
            || !SEVERITIES.contains(body.severity())) throw bad("Choose an affected service and severity");
        String evidence = reference(body.evidence());
        UUID id = access.db.sql("""
            INSERT INTO assurance_incident(service,severity,owner,reference) VALUES(:service,:severity,:owner,:reference) RETURNING id
            """).param("service",body.service()).param("severity",body.severity()).param("owner",label(body.owner(),120))
            .param("reference",evidence).query(UUID.class).single();
        access.audit(actor,"INCIDENT_OPENED","ASSURANCE_INCIDENT",id,evidence);
        return new Reference(id);
    }

    @PostMapping("/operations/incidents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateIncident(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody IncidentUpdate body) {
        String actor = Boolean.TRUE.equals(body.publish()) || "REVIEWED".equals(body.state()) ? access.authority(jwt) : access.operator(jwt);
        String evidence = reference(body.evidence());
        var incident = access.db.sql("""
            SELECT state,public_title IS NOT NULL,resolved_by FROM assurance_incident WHERE id=:id FOR UPDATE
            """).param("id",id).query((rs,row) -> new Incident(rs.getString(1),rs.getBoolean(2),rs.getString(3)))
            .optional().orElseThrow(AssuranceAccess::missing);
        String next = label(body.state(),20);
        if (!validIncidentTransition(incident.state(),next)) throw conflict("This incident transition is unavailable");
        if (next.equals("REVIEWED") && actor.equals(incident.resolvedBy())) throw forbidden();
        boolean updateBulletin = body.publish()!=null;
        if (incident.published() && !next.equals(incident.state()) && !next.equals("REVIEWED") && !updateBulletin) {
            throw bad("Update the public bulletin or explicitly withdraw it");
        }
        boolean publish = Boolean.TRUE.equals(body.publish());
        boolean resolve = next.equals("RESOLVED") && !next.equals(incident.state());
        boolean review = next.equals("REVIEWED");
        access.db.sql("""
            UPDATE assurance_incident SET state=:state,updated_at=clock_timestamp(),
                public_title=CASE WHEN :bulletin THEN :title ELSE public_title END,
                public_update=CASE WHEN :bulletin THEN :message ELSE public_update END,
                resolved_by=CASE WHEN :resolve THEN :actor ELSE resolved_by END,
                resolved_at=CASE WHEN :resolve THEN clock_timestamp() ELSE resolved_at END,
                resolution_reference=CASE WHEN :resolve THEN :reference ELSE resolution_reference END,
                review_due=CASE WHEN :resolve THEN :due ELSE review_due END,
                reviewed_by=CASE WHEN :review THEN :actor ELSE reviewed_by END,
                review_reference=CASE WHEN :review THEN :reference ELSE review_reference END WHERE id=:id
            """).param("state",next).param("bulletin",updateBulletin).param("title",publish ? label(body.title(),120) : null)
            .param("message",publish ? label(body.message(),500) : null).param("resolve",resolve).param("review",review)
            .param("actor",actor).param("reference",evidence).param("due",resolve ? deadline(body.reviewDue(),access.today()) : null)
            .param("id",id).update();
        access.audit(actor,"INCIDENT_" + next,"ASSURANCE_INCIDENT",id,evidence);
    }

    private static boolean validIncidentTransition(String current,String next) {
        return switch(current) {
            case "INVESTIGATING","MONITORING" -> Set.of("INVESTIGATING","MONITORING","RESOLVED").contains(next);
            case "RESOLVED" -> Set.of("RESOLVED","REVIEWED").contains(next);
            default -> false;
        };
    }

    record Preparation(String version,String artifact,String scope,String readinessReference,String rollbackReference,String flagCode,
        Integer minimumRequests,Integer maxP95Ms,Integer maxErrorBps) {}
    record ReleaseDecision(String action,String evidence,Integer percent,Integer requests,Integer errors,Integer p95Ms,String releaseNote) {}
    record ReleaseState(String state) {}
    record IncidentReport(String service,String severity,String owner,String evidence) {}
    record IncidentUpdate(String state,String evidence,Boolean publish,String title,String message,java.time.LocalDate reviewDue) {}
    record Bulletin(List<Map<String,Object>> incidents,List<Map<String,Object>> releases,List<String> provinces,String rankingVersion) {}
    private record Release(String state,String preparedBy,String flag,int minimum,int maxP95,int maxErrors) {}
    private record Incident(String state,boolean published,String resolvedBy) {}
}

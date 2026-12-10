package zw.co.zimedis.core.assurance;

import static zw.co.zimedis.core.assurance.AssuranceAccess.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.pilot.PilotGate;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/assurance")
@Transactional
class AssuranceController {
    private static final Set<String> CATEGORIES = Set.of("REGISTRATION","PRICE","CONTACT","LOCATION","ACCESSIBILITY","MEDICAL_AID");
    private static final String CONTACT_REVIEW = """
        FROM public_discovery_offering d JOIN public_directory_release r ON r.offering_id=d.offering_id
        LEFT JOIN assurance_contact_verification c ON c.offering_id=d.offering_id AND c.snapshot_revision=r.pilot_revision
        WHERE (nullif(btrim(d.public_contact),'') IS NULL OR c.checked_at IS NULL
            OR c.checked_at<statement_timestamp()-interval '3 months')
        """;
    private final AssuranceAccess access;
    private final AssuranceScheduler scheduler;
    private final PilotGate pilot;

    AssuranceController(AssuranceAccess access,AssuranceScheduler scheduler,PilotGate pilot) {
        this.access = access;
        this.scheduler = scheduler;
        this.pilot = pilot;
    }

    @GetMapping("/operations/queue")
    Queue queue(@AuthenticationPrincipal Jwt jwt) {
        var actor = access.staff(jwt);
        var controls = access.db.sql("SELECT * FROM assurance_control ORDER BY title").query().listOfRows();
        var runs = access.db.sql("""
            SELECT r.*,c.title,c.owner FROM assurance_run r JOIN assurance_control c ON c.code=r.control_code
            ORDER BY CASE WHEN r.status IN ('DUE','ACTION_REQUIRED') THEN 0 ELSE 1 END,r.due_on DESC,r.id LIMIT 150
            """).query().listOfRows();
        return new Queue(actor.role(),controls,runs);
    }

    @PostMapping("/operations/queue/refresh")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void refresh(@AuthenticationPrincipal Jwt jwt) {
        access.operator(jwt);
        scheduler.refresh();
    }

    @PostMapping("/operations/controls/{code}/owner")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void assign(@AuthenticationPrincipal Jwt jwt,@PathVariable String code,@RequestBody Assignment body) {
        String actor = access.operator(jwt);
        changed(access.db.sql("UPDATE assurance_control SET owner=:owner WHERE code=:code")
            .param("owner",label(body.owner(),120)).param("code",reference(code)).update());
        access.audit(actor,"ASSURANCE_OWNER_ASSIGNED","ASSURANCE_CONTROL",code,"ASSIGNED");
    }

    @PostMapping("/operations/runs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void record(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody RunResult body) {
        String actor = access.operator(jwt);
        String evidence = reference(body.evidence());
        String action = label(body.action(),12);
        if ("VERIFY".equals(action)) {
            changed(access.db.sql("""
                UPDATE assurance_run SET status='VERIFIED',resolution_reference=:evidence,resolved_by=:actor,resolved_at=clock_timestamp()
                WHERE id=:id AND status='ACTION_REQUIRED' AND recorded_by<>:actor
                """).param("evidence",evidence).param("actor",actor).param("id",id).update());
        } else {
            boolean failure = "FAIL".equals(action);
            if (!failure && !"PASS".equals(action)) throw bad("Choose PASS, FAIL or VERIFY");
            changed(access.db.sql("""
                UPDATE assurance_run SET status=:status,result_reference=:evidence,recorded_by=:actor,recorded_at=clock_timestamp(),
                    action_owner=:owner,action_due=:due WHERE id=:id AND status='DUE'
                """).param("status",failure ? "ACTION_REQUIRED" : "PASSED").param("evidence",evidence).param("actor",actor)
                .param("owner",failure ? label(body.actionOwner(),120) : null)
                .param("due",failure ? deadline(body.actionDue(),access.today()) : null).param("id",id).update());
        }
        access.audit(actor,"ASSURANCE_RUN_" + action,"ASSURANCE_RUN",id,evidence);
    }

    @GetMapping("/operations/freshness")
    List<Map<String,Object>> freshness(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt);
        return access.db.sql("""
            SELECT * FROM (VALUES
              ('REGISTRATION',(SELECT count(*) FROM public_discovery_offering WHERE registration_checked_at IS NULL
                OR registration_checked_at < statement_timestamp()-interval '1 month')),
              ('PRICE',(SELECT count(*) FROM public_discovery_price WHERE verified_at<statement_timestamp()-interval '1 month')),
              ('CONTACT',(SELECT count(*) %s)),
              ('GEOGRAPHY',(SELECT count(*) FROM province WHERE verified_at IS NULL
                OR verified_at<statement_timestamp()-interval '6 months')),
              ('OUTREACH',(SELECT count(*) FROM commercial_outreach WHERE starts_at>statement_timestamp()
                AND (status='PROPOSED' OR (status='APPROVED' AND (reviewed_at IS NULL OR reviewed_at<statement_timestamp()-interval '7 days'))))),
              ('CORRECTIONS',(SELECT count(*) FROM directory_correction WHERE status='PENDING'))
            ) AS flagged(check_name, flagged_records)
            """.formatted(CONTACT_REVIEW)).query().listOfRows();
    }

    @GetMapping("/operations/contacts")
    List<Map<String,Object>> contacts(@AuthenticationPrincipal Jwt jwt,@RequestParam(required=false) UUID after) {
        access.staff(jwt);
        return access.db.sql("""
            SELECT d.offering_id,d.facility_name,d.service_name,d.public_contact,c.checked_at
            %s AND (cast(:after AS uuid) IS NULL OR d.offering_id>:after) ORDER BY d.offering_id LIMIT 50
            """.formatted(CONTACT_REVIEW)).param("after",after).query().listOfRows();
    }

    @PostMapping("/operations/contacts/{id}/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verifyContact(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Check body) {
        String actor = access.operator(jwt);
        String evidence = reference(body.evidence());
        changed(access.db.sql("""
            INSERT INTO assurance_contact_verification(offering_id,snapshot_revision,checked_by,evidence)
            SELECT d.offering_id,r.pilot_revision,:actor,:evidence
            FROM public_discovery_offering d JOIN public_directory_release r ON r.offering_id=d.offering_id
            WHERE d.offering_id=:id AND nullif(btrim(d.public_contact),'') IS NOT NULL
            ON CONFLICT(offering_id) DO UPDATE SET snapshot_revision=excluded.snapshot_revision,
                checked_by=excluded.checked_by,evidence=excluded.evidence,checked_at=clock_timestamp()
            """).param("actor",actor).param("id",id).param("evidence",evidence).update());
        access.audit(actor,"DIRECTORY_CONTACT_VERIFIED","SERVICE_OFFERING",id,evidence);
    }

    @PostMapping("/corrections")
    Reference correction(@AuthenticationPrincipal Jwt jwt,@RequestBody Correction body) {
        String actor = VerifiedIdentity.from(jwt).subject();
        String category = label(body.category(),20);
        if (body.offeringId()==null || !CATEGORIES.contains(category)) throw bad("Choose a public offering and correction category");
        String details = label(body.details(),500);
        var id = access.db.sql("""
            INSERT INTO directory_correction(id,facility_id,offering_id,category,submitted_by,proposed_change,status)
            SELECT gen_random_uuid(),d.facility_id,d.offering_id,:category,:actor,jsonb_build_object('description',cast(:details AS text)),'PENDING'
            FROM %s d WHERE d.offering_id=:offering
            ON CONFLICT DO NOTHING RETURNING id
            """.formatted(pilot.directoryView())).param("category",category).param("actor",actor).param("details",details)
            .param("offering",body.offeringId()).query(UUID.class).optional();
        if (id.isEmpty()) {
            return new Reference(access.db.sql("""
                SELECT id FROM directory_correction WHERE submitted_by=:actor AND offering_id=:offering AND category=:category AND status='PENDING'
                """).param("category",category).param("actor",actor).param("offering",body.offeringId()).query(UUID.class)
                .optional().orElseThrow(AssuranceAccess::missing));
        }
        access.audit(actor,"DIRECTORY_CORRECTION_SUBMITTED","DIRECTORY_CORRECTION",id.get(),"PENDING");
        return new Reference(id.get());
    }

    @PostMapping("/operations/audit/search")
    List<Map<String,Object>> audit(@AuthenticationPrincipal Jwt jwt,@RequestBody AuditQuery query) {
        var actor = access.staff(jwt);
        if (!"AUDITOR".equals(actor.role())) throw forbidden();
        String evidence = reference(query.caseReference());
        if (query.from()==null || query.to()==null || query.to().isBefore(query.from())
            || query.to().isAfter(access.today()) || query.from().plusDays(30).isBefore(query.to())) throw bad("Choose a window of at most 31 days");
        var entries = access.db.sql("""
            SELECT id,occurred_at,action,resource_type,resource_reference,actor_reference
            FROM audit_event WHERE occurred_at>=(cast(:start AS date)::timestamp AT TIME ZONE 'Africa/Harare')
                AND occurred_at<((cast(:end AS date)+1)::timestamp AT TIME ZONE 'Africa/Harare')
                AND (cast(:cursor AS uuid) IS NULL OR (occurred_at,id) <
                    (SELECT occurred_at,id FROM audit_event WHERE id=:cursor))
            ORDER BY occurred_at DESC,id DESC LIMIT 100
            """).param("start",query.from()).param("end",query.to()).param("cursor",query.before()).query().listOfRows();
        access.audit(actor.subject(),"AUDIT_ACCESS","ASSURANCE_AUDIT",evidence,"REVIEWED");
        return entries;
    }

    record Assignment(String owner) {}
    record Check(String evidence) {}
    record RunResult(String action,String evidence,String actionOwner,java.time.LocalDate actionDue) {}
    record Correction(UUID offeringId,String category,String details) {}
    record AuditQuery(java.time.LocalDate from,java.time.LocalDate to,UUID before,String caseReference) {}
    record Queue(String role,List<Map<String,Object>> controls,List<Map<String,Object>> runs) {}
}

package zw.co.zimedis.core.assurance;

import static zw.co.zimedis.core.assurance.AssuranceAccess.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/assurance")
@Transactional
class PrivacyController {
    private static final Set<String> KINDS = Set.of("ACCESS","CORRECTION","DELETION","RESTRICTION","LIFT_RESTRICTION");
    private final AssuranceAccess access;
    private final int responseDays;

    PrivacyController(AssuranceAccess access,@Value("${zimedis.assurance.privacy-response-days:30}") int responseDays) {
        this.access = access;
        if (responseDays<1 || responseDays>365) throw new IllegalArgumentException("Invalid operating privacy response interval");
        this.responseDays = responseDays;
    }

    @GetMapping("/privacy/requests")
    ResponseEntity<List<Map<String,Object>>> mine(@AuthenticationPrincipal Jwt jwt) {
        var records = access.db.sql("""
            SELECT id,kind,state,submitted_at,due_on,decision_message,decided_at,access_until FROM assurance_privacy_request
            WHERE subject=:actor ORDER BY submitted_at DESC,id LIMIT 100
            """).param("actor",VerifiedIdentity.from(jwt).subject()).query().listOfRows();
        return privateResponse(records);
    }

    @PostMapping("/privacy/requests")
    Reference submit(@AuthenticationPrincipal Jwt jwt,@RequestBody Request body) {
        String actor = VerifiedIdentity.from(jwt).subject();
        String kind = label(body.kind(),20);
        if (!KINDS.contains(kind)) throw bad("Choose a supported privacy request");
        String details = body.details()==null || body.details().isBlank() ? null : label(body.details(),500);
        var id = access.db.sql("""
            INSERT INTO assurance_privacy_request(subject,kind,details,due_on)
            VALUES(:actor,:kind,:details,:due) ON CONFLICT DO NOTHING RETURNING id
            """).param("actor",actor).param("kind",kind).param("details",details)
            .param("due",access.today().plusDays(responseDays)).query(UUID.class).optional();
        if (id.isEmpty()) {
            return new Reference(access.db.sql("""
                SELECT id FROM assurance_privacy_request WHERE subject=:actor AND kind=:kind AND state IN ('SUBMITTED','IN_REVIEW')
                """).param("actor",actor).param("kind",kind).query(UUID.class).optional()
                .orElseThrow(() -> conflict("The existing request changed. Try again")));
        }
        access.audit(actor,"PRIVACY_REQUEST_SUBMITTED","PRIVACY_REQUEST",id.get(),kind);
        return new Reference(id.get());
    }

    @PostMapping("/privacy/requests/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        String actor = VerifiedIdentity.from(jwt).subject();
        changed(access.db.sql("""
            UPDATE assurance_privacy_request SET state='CANCELLED',decided_at=clock_timestamp()
            WHERE id=:id AND subject=:actor AND state IN ('SUBMITTED','IN_REVIEW')
            """).param("id",id).param("actor",actor).update());
        access.audit(actor,"PRIVACY_REQUEST_CANCELLED","PRIVACY_REQUEST",id,"CANCELLED");
    }

    @GetMapping("/operations/privacy")
    ResponseEntity<List<Map<String,Object>>> queue(@AuthenticationPrincipal Jwt jwt) {
        access.privacyOfficer(jwt);
        return privateResponse(access.db.sql("""
            SELECT id,kind,state,submitted_at,due_on,assigned_to FROM assurance_privacy_request
            ORDER BY CASE WHEN state IN ('SUBMITTED','IN_REVIEW') THEN 0 ELSE 1 END,due_on,id LIMIT 150
            """).query().listOfRows());
    }

    @GetMapping("/operations/privacy/{id}")
    ResponseEntity<Map<String,Object>> request(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        String actor = access.privacyOfficer(jwt);
        var result = access.db.sql("""
            SELECT r.id,r.kind,r.state,r.details,r.due_on,r.assigned_to,r.decision_reference,r.decision_message,a.id AS account_id
            FROM assurance_privacy_request r LEFT JOIN booking_account a ON a.subject=r.subject WHERE r.id=:id
            """).param("id",id).query().listOfRows().stream().findFirst().orElseThrow(AssuranceAccess::missing);
        access.audit(actor,"PRIVACY_CASE_READ","PRIVACY_REQUEST",id,"REVIEWED");
        return privateResponse(result);
    }

    @PostMapping("/operations/privacy/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decide(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Decision body) {
        String actor = access.privacyOfficer(jwt);
        var request = access.db.sql("""
            SELECT subject,kind,state,assigned_to FROM assurance_privacy_request WHERE id=:id FOR UPDATE
            """).param("id",id).query((rs,row) -> new Case(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)))
            .optional().orElseThrow(AssuranceAccess::missing);
        if (actor.equals(request.subject())) throw forbidden();
        String action = label(body.action(),12);
        if ("REVIEW".equals(action)) {
            changed(access.db.sql("""
                UPDATE assurance_privacy_request SET state='IN_REVIEW',assigned_to=:actor WHERE id=:id AND state='SUBMITTED'
                """).param("actor",actor).param("id",id).update());
            access.audit(actor,"PRIVACY_CASE_ASSIGNED","PRIVACY_REQUEST",id,"IN_REVIEW");
            return;
        }
        if (!"IN_REVIEW".equals(request.state()) || !actor.equals(request.assignee())) throw conflict("Assign the case before deciding");
        boolean approved = "COMPLETE".equals(action);
        if (!approved && !"DECLINE".equals(action)) throw bad("Choose COMPLETE or DECLINE");
        String evidence = reference(body.evidence());
        String message = label(body.message(),500);
        if (approved && Set.of("ACCESS","RESTRICTION","LIFT_RESTRICTION").contains(request.kind())) {
            var account = access.db.sql("SELECT id FROM booking_account WHERE subject=:actor FOR UPDATE")
                .param("actor",request.subject()).query(UUID.class).optional().orElseThrow(() -> conflict("The request has no booking account"));
            if ("RESTRICTION".equals(request.kind())) restrict(account);
            if ("LIFT_RESTRICTION".equals(request.kind())) {
                changed(access.db.sql("""
                    UPDATE booking_account SET processing_restricted_at=NULL WHERE id=:id AND processing_restricted_at IS NOT NULL
                    """).param("id",account).update());
            }
        }
        access.db.sql("""
            UPDATE assurance_privacy_request SET state=:state,decision_reference=:evidence,decision_message=:message,decided_at=clock_timestamp(),
                access_until=CASE WHEN :access THEN clock_timestamp()+interval '7 days' ELSE NULL END WHERE id=:id
            """).param("state",approved ? "COMPLETED" : "DECLINED").param("evidence",evidence).param("message",message)
            .param("access",approved && "ACCESS".equals(request.kind())).param("id",id).update();
        access.audit(actor,"PRIVACY_CASE_" + action,"PRIVACY_REQUEST",id,evidence);
    }

    @GetMapping("/privacy/requests/{id}/export")
    ResponseEntity<Export> export(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,
        @RequestParam(defaultValue="account") String dataset,@RequestParam(required=false) UUID after) {
        String actor = VerifiedIdentity.from(jwt).subject();
        UUID account = access.db.sql("""
            SELECT a.id FROM assurance_privacy_request r JOIN booking_account a ON a.subject=r.subject
            WHERE r.id=:id AND r.subject=:actor AND r.kind='ACCESS' AND r.state='COMPLETED'
                AND r.access_until>statement_timestamp() FOR SHARE OF r
            """).param("id",id).param("actor",actor).query(UUID.class).optional().orElseThrow(AssuranceAccess::missing);
        String query = switch (dataset) {
            case "account" -> """
                SELECT id,consent_version,consent_at,suspended_at,processing_restricted_at FROM booking_account WHERE id=:account
                """;
            case "appointments" -> """
                SELECT id,facility_name,service_name,status,preferred_start,created_at FROM appointment WHERE patient_id=:account
                    AND (cast(:after AS uuid) IS NULL OR id>:after) ORDER BY id LIMIT 101
                """;
            case "payments" -> """
                SELECT id,amount,currency,status,created_at,updated_at FROM commercial_payment WHERE payer_id=:account
                    AND (cast(:after AS uuid) IS NULL OR id>:after) ORDER BY id LIMIT 101
                """;
            default -> throw bad("Choose account, appointments or payments");
        };
        var statement = access.db.sql(query).param("account",account);
        var rows = ("account".equals(dataset) ? statement : statement.param("after",after)).query().listOfRows();
        UUID next = rows.size()>100 ? (UUID) rows.get(99).get("id") : null;
        access.audit(actor,"PRIVACY_EXPORT_READ","PRIVACY_REQUEST",id,dataset);
        return privateResponse(new Export(dataset,rows.subList(0,Math.min(rows.size(),100)),next));
    }

    private void restrict(UUID account) {
        access.db.sql("""
            UPDATE booking_account SET processing_restricted_at=coalesce(processing_restricted_at,clock_timestamp()),
                consent_at=NULL,consent_version=NULL WHERE id=:id
            """).param("id",account).update();
        access.db.sql("""
            UPDATE booking_delegation SET revoked_at=clock_timestamp()
            WHERE revoked_at IS NULL AND (patient_id=:id OR caregiver_id=:id)
            """).param("id",account).update();
        access.db.sql("""
            UPDATE notification_preference SET opted_in_at=NULL,destination=NULL,updated_at=clock_timestamp()
            WHERE account_id=:id AND opted_in_at IS NOT NULL
            """).param("id",account).update();
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    record Request(String kind,String details) {}
    record Decision(String action,String evidence,String message) {}
    record Export(String dataset,List<Map<String,Object>> records,UUID next) {}
    private record Case(String subject,String kind,String state,String assignee) {}
}

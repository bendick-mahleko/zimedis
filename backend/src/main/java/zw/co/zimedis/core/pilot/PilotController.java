package zw.co.zimedis.core.pilot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/pilot")
@Transactional
class PilotController {
    private static final String LOCAL_DAY = "(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date";
    private final PilotGate gate;
    private final JdbcClient db;
    private final ObjectMapper json;

    PilotController(PilotGate gate, JdbcClient db, ObjectMapper json) {
        this.gate = gate;
        this.db = db;
        this.json = json;
    }

    @GetMapping("/status")
    public PilotGate.Status status() {
        return gate.status();
    }

    @GetMapping("/provider")
    public List<Map<String, Object>> provider(@AuthenticationPrincipal Jwt jwt) {
        String subject = VerifiedIdentity.privileged(jwt).subject();
        return db.sql("""
            SELECT e.id, f.name, e.province_name, e.locality_name, coalesce(a.status,'UNSUBMITTED') AS application
            FROM pilot_eligible_facility e JOIN facility f ON f.id = e.id
            LEFT JOIN pilot_provider_application a ON a.facility_id = e.id AND a.tenant_id = e.tenant_id
            JOIN booking_provider_membership m ON m.tenant_id = e.tenant_id
            WHERE m.subject = :subject AND m.revoked_at IS NULL AND (m.expires_at IS NULL OR m.expires_at > statement_timestamp())
            ORDER BY f.name, e.id LIMIT 50
            """).param("subject", subject).query().listOfRows();
    }

    @PostMapping("/provider/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void apply(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        String subject = VerifiedIdentity.privileged(jwt).subject();
        if (!gate.lockForChange().onboarding()) throw conflict("Pilot applications are closed");
        int changed = db.sql("""
            INSERT INTO pilot_provider_application(facility_id, tenant_id, status, requested_by)
            SELECT e.id, e.tenant_id, 'PENDING', :subject FROM pilot_eligible_facility e
            JOIN booking_provider_membership m ON m.tenant_id = e.tenant_id
            WHERE e.id = :id AND m.subject = :subject AND m.revoked_at IS NULL
                AND (m.expires_at IS NULL OR m.expires_at > clock_timestamp())
            ON CONFLICT (facility_id) DO NOTHING
            """).param("id", id).param("subject", subject).update();
        if (changed != 1) throw conflict("Facility is unavailable or already has a pilot application");
        journal(subject, "PROVIDER_APPLIED", id.toString(), "Authorised facility staff application");
    }

    @GetMapping("/operations")
    public Dashboard dashboard(@AuthenticationPrincipal Jwt jwt) {
        var actor = actor(jwt);
        var release = db.sql("SELECT * FROM pilot_release WHERE singleton")
            .query((rs, row) -> new Release(rs.getString("phase"), rs.getLong("revision"),
                new Capabilities(rs.getBoolean("booking_enabled"), rs.getBoolean("onboarding_enabled"),
                    rs.getBoolean("maps_enabled"), rs.getBoolean("messaging_enabled"), rs.getInt("messages_per_day")))).single();
        var checks = db.sql("SELECT code, passed, evidence, reviewed_at FROM pilot_readiness_check ORDER BY code").query().listOfRows();
        var incidents = db.sql("""
            SELECT id, summary, owner, due_on, status, disposition FROM pilot_incident
            ORDER BY CASE status WHEN 'OPEN' THEN 0 WHEN 'ACCEPTED' THEN 1 ELSE 2 END, due_on, id LIMIT 50
            """).query().listOfRows();
        var reviews = db.sql("""
            SELECT local_day, submitted_at, data_accuracy, search_and_booking, delivery_and_support, incidents_and_feedback,
                   metrics::text AS metrics FROM pilot_daily_review ORDER BY local_day DESC LIMIT 14
            """).query().listOfRows();
        var decisions = db.sql("""
            SELECT action, target, evidence, occurred_at FROM pilot_release_event
            ORDER BY id DESC LIMIT 25
            """).query().listOfRows();
        return new Dashboard(actor.writable(), actor.authority(), release, checks, incidents, reviews, decisions, metrics());
    }

    @GetMapping("/cohort")
    public Cohort cohort(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) UUID facility,
                         @RequestParam(defaultValue = "0") int page) {
        actor(jwt);
        if (page < 0 || page > 10000) throw bad("Invalid page");
        var facilities = db.sql("""
            SELECT e.id, f.name, e.province_name, e.locality_name, coalesce(a.status,'UNSUBMITTED') AS application,
                coalesce(p.tenant_id = e.tenant_id AND p.locality_id = e.locality_id
                    AND p.province_id = e.province_id AND p.revoked_at IS NULL,false) AS approved
            FROM pilot_eligible_facility e JOIN facility f ON f.id = e.id
            LEFT JOIN pilot_provider_application a ON a.facility_id = e.id AND a.tenant_id = e.tenant_id
            LEFT JOIN pilot_facility_approval p ON p.facility_id = e.id
            ORDER BY f.name,e.id LIMIT 26 OFFSET :offset
            """).param("offset", page * 25).query().listOfRows();
        // Include previously approved records even when their underlying eligibility has been withdrawn.
        var offerings = facility == null ? List.<Map<String, Object>>of() : db.sql("""
            SELECT d.offering_id AS id, d.service_name, d.facility_name, d.published_at,
                EXISTS (SELECT 1 FROM pilot_eligible_offering p WHERE p.offering_id = d.offering_id) AS approved
            FROM public_discovery_offering d JOIN pilot_eligible_facility f ON f.id = d.facility_id
            WHERE d.facility_id = :id AND d.booking_mode IN ('CONTACT_ONLY','REQUEST')
            ORDER BY d.service_name, d.offering_id LIMIT 100
            """).param("id", facility).query().listOfRows();
        var approvals = db.sql("""
            SELECT p.facility_id AS id, f.name, p.approved_at FROM pilot_facility_approval p
            JOIN facility f ON f.id = p.facility_id WHERE p.revoked_at IS NULL
            ORDER BY p.approved_at DESC,p.facility_id LIMIT 50
            """).query().listOfRows();
        return new Cohort(facilities.subList(0, Math.min(25, facilities.size())), facilities.size() > 25, offerings, approvals);
    }

    @PostMapping("/command")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void command(@AuthenticationPrincipal Jwt jwt, @RequestBody Command command) {
        Staff actor = actor(jwt);
        if (!actor.writable()) throw forbidden();
        if (command.action() == null || command.revision() == null) throw bad("Action and revision are required");
        String evidence = label(command.evidence(), "Evidence or decision reference", 240);
        var release = db.sql("SELECT phase, revision FROM pilot_release WHERE singleton FOR UPDATE")
            .query((rs, row) -> new Phase(rs.getString("phase"), rs.getLong("revision"))).single();
        if (release.revision() != command.revision()) throw conflict("The pilot changed. Refresh the console");
        String target = switch (command.action()) {
            case "CONFIGURE" -> {
                authority(actor);
                configure(command.capabilities());
                yield "CAPABILITIES";
            }
            case "REVIEW_CHECK" -> {
                authority(actor);
                if (command.passed() == null) throw bad("Select a readiness result");
                changed(db.sql("""
                    UPDATE pilot_readiness_check SET passed = :passed, evidence = :evidence, reviewed_by = :actor,
                        reviewed_at = clock_timestamp() WHERE code = :code
                    """).param("passed", command.passed()).param("evidence", evidence).param("actor", actor.subject())
                    .param("code", label(command.target(), "Readiness check", 100)).update());
                if (!command.passed() && visible(release.name())) {
                    phase("PAUSED");
                    journal(actor.subject(), "PAUSED_BY_READINESS_FAILURE", command.target(), evidence);
                }
                yield command.target();
            }
            case "APPROVE_FACILITY" -> {
                authority(actor);
                UUID id = id(command.target());
                approveFacility(id, actor.subject(), evidence);
                yield id.toString();
            }
            case "REVOKE_FACILITY", "REVOKE_OFFERING" -> {
                UUID id = id(command.target());
                boolean facility = "REVOKE_FACILITY".equals(command.action());
                String sql = facility ? "UPDATE pilot_facility_approval SET revoked_at = clock_timestamp() WHERE facility_id = :id AND revoked_at IS NULL"
                    : "UPDATE pilot_offering_approval SET revoked_at = clock_timestamp() WHERE offering_id = :id AND revoked_at IS NULL";
                changed(db.sql(sql).param("id", id).update());
                if (facility) db.sql("UPDATE pilot_provider_application SET status='WITHDRAWN' WHERE facility_id = :id AND status='APPROVED'")
                    .param("id", id).update();
                yield id.toString();
            }
            case "REJECT_APPLICATION" -> {
                UUID id = id(command.target());
                changed(db.sql("UPDATE pilot_provider_application SET status='REJECTED' WHERE facility_id = :id AND status='PENDING'")
                    .param("id", id).update());
                yield id.toString();
            }
            case "APPROVE_OFFERING" -> {
                authority(actor);
                UUID id = id(command.target());
                approveOffering(id, actor.subject(), evidence);
                yield id.toString();
            }
            case "START_PREVIEW", "OPEN_REQUESTS", "PAUSE", "CONTINUE" -> transition(command.action(), release, actor);
            case "DAILY_REVIEW" -> {
                if (!visible(release.name()) && !release.name().equals("PAUSED")) throw conflict("A pilot review requires a running or paused pilot");
                saveReview(command.review(), actor.subject());
                yield day().toString();
            }
            case "REPORT_INCIDENT" -> {
                if (command.dueOn() == null || command.dueOn().isBefore(day())) throw bad("Enter a current or future due date");
                UUID id = UUID.randomUUID();
                db.sql("INSERT INTO pilot_incident(id,summary,owner,due_on,status) VALUES (:id,:summary,:owner,:due,'OPEN')")
                    .param("id", id).param("summary", label(command.target(), "Incident summary", 180))
                    .param("owner", label(command.owner(), "Owner", 120)).param("due", command.dueOn()).update();
                yield id.toString();
            }
            case "ACCEPT_INCIDENT", "RESOLVE_INCIDENT" -> {
                boolean accept = command.action().equals("ACCEPT_INCIDENT");
                if (accept) authority(actor);
                UUID id = id(command.target());
                changed(db.sql("""
                    UPDATE pilot_incident SET status = :status, disposition = :evidence, updated_at = clock_timestamp()
                    WHERE id = :id AND status <> 'RESOLVED' AND (:status = 'RESOLVED' OR due_on >= %s)
                    """.formatted(LOCAL_DAY)).param("id", id).param("status", accept ? "ACCEPTED" : "RESOLVED")
                    .param("evidence", evidence).update());
                yield id.toString();
            }
            default -> throw bad("Unknown pilot action");
        };
        db.sql("UPDATE pilot_release SET revision = revision + 1, updated_at = clock_timestamp() WHERE singleton").update();
        journal(actor.subject(), command.action(), target, evidence);
    }

    private String transition(String action, Phase current, Staff actor) {
        if (action.equals("PAUSE")) {
            if (!visible(current.name())) throw conflict("Only a running pilot can be paused");
            phase("PAUSED");
            return "PAUSED";
        }
        authority(actor);
        if (action.equals("START_PREVIEW") && List.of("PREPARATION", "PAUSED").contains(current.name())) {
            requireReady();
            phase("PREVIEW");
            return "PREVIEW";
        }
        if (action.equals("OPEN_REQUESTS") && current.name().equals("PREVIEW")) {
            requireReady();
            if (!db.sql("SELECT booking_enabled FROM pilot_release WHERE singleton").query(Boolean.class).single()) {
                throw conflict("Request booking must be enabled in the pilot capabilities");
            }
            if (!db.sql("""
                SELECT EXISTS (SELECT 1 FROM pilot_eligible_offering p JOIN booking_policy b ON p.facility_id = b.facility_id
                    WHERE p.booking_mode = 'REQUEST' AND b.published_at <= statement_timestamp())
                """).query(Boolean.class).single()) throw conflict("An approved request-mode offering needs a current policy");
            db.sql("""
                UPDATE pilot_release SET phase='OPEN', first_opened_at=coalesce(first_opened_at,clock_timestamp()) WHERE singleton
                """).update();
            return "OPEN";
        }
        if (action.equals("CONTINUE") && current.name().equals("OPEN")) {
            requireReady();
            if (!db.sql("SELECT EXISTS (SELECT 1 FROM pilot_daily_review WHERE local_day = " + LOCAL_DAY + ")")
                .query(Boolean.class).single()) throw conflict("Today's pilot review is required");
            return "CONTINUATION_APPROVED";
        }
        throw conflict("That decision is not available in the current phase");
    }

    private void requireReady() {
        if (!db.sql("SELECT NOT EXISTS (SELECT 1 FROM pilot_readiness_check WHERE NOT passed)").query(Boolean.class).single()) {
            throw conflict("Review all release checks first");
        }
        if (!db.sql("SELECT EXISTS (SELECT 1 FROM pilot_eligible_offering)").query(Boolean.class).single()) {
            throw conflict("Approve at least one current listing");
        }
        if (db.sql("SELECT EXISTS (SELECT 1 FROM pilot_incident WHERE status='OPEN' OR (status='ACCEPTED' AND due_on < "
                + LOCAL_DAY + "))").query(Boolean.class).single()) throw conflict("Resolve incidents or record current acceptance");
    }

    private void approveFacility(UUID id, String actor, String evidence) {
        boolean expansion = db.sql("""
            SELECT EXISTS (SELECT 1 FROM pilot_release_event WHERE action='CONTINUE')
                AND NOT EXISTS (SELECT 1 FROM pilot_facility_approval a JOIN pilot_eligible_facility f ON f.id=a.facility_id
                    WHERE a.facility_id=:id AND a.revoked_at IS NULL AND a.tenant_id=f.tenant_id
                        AND a.locality_id=f.locality_id AND a.province_id=f.province_id)
            """).param("id", id).query(Boolean.class).single();
        if (expansion) {
            requireReady();
            if (!db.sql("""
                SELECT coalesce((SELECT outcome='SCALE' AND period_end >= %s - 89 FROM pilot_learning_decision
                    WHERE decided_at IS NOT NULL ORDER BY decided_at DESC,id DESC LIMIT 1),false)
                """.formatted(LOCAL_DAY)).query(Boolean.class).single()) {
                throw conflict("Expansion after pilot continuation requires a current signed scale decision");
            }
        }
        changed(db.sql("""
            INSERT INTO pilot_facility_approval(facility_id,tenant_id,locality_id,province_id,evidence,approved_by)
            SELECT id,tenant_id,locality_id,province_id,:evidence,:actor FROM pilot_eligible_facility WHERE id=:id
            ON CONFLICT (facility_id) DO UPDATE SET tenant_id=excluded.tenant_id,locality_id=excluded.locality_id,
                province_id=excluded.province_id,evidence=excluded.evidence,approved_by=excluded.approved_by,
                approved_at=clock_timestamp(),revoked_at=NULL
            """).param("id", id).param("actor", actor).param("evidence", evidence).update());
        db.sql("""
            UPDATE pilot_provider_application a SET status='APPROVED'
            FROM pilot_facility_approval p WHERE a.facility_id = p.facility_id AND p.facility_id=:id AND a.tenant_id = p.tenant_id
            """).param("id", id).update();
    }

    private void approveOffering(UUID id, String actor, String evidence) {
        changed(db.sql("""
            INSERT INTO pilot_offering_approval(offering_id,facility_id,snapshot_revision,booking_mode,service_id,practitioner_id,evidence,approved_by)
            SELECT d.offering_id,d.facility_id,r.pilot_revision,d.booking_mode,d.service_id,d.practitioner_id,:evidence,:actor
            FROM public_discovery_offering d JOIN public_directory_release r ON r.offering_id=d.offering_id
            JOIN pilot_eligible_facility f ON f.id=d.facility_id
            JOIN pilot_facility_approval a ON a.facility_id=f.id AND a.tenant_id=f.tenant_id
                AND a.locality_id=f.locality_id AND a.province_id=f.province_id AND a.revoked_at IS NULL
            WHERE d.offering_id=:id AND d.booking_mode IN ('CONTACT_ONLY','REQUEST')
                AND lower(btrim(d.province_name))=lower(btrim(f.province_name))
                AND lower(btrim(d.locality_name))=lower(btrim(f.locality_name))
            ON CONFLICT (offering_id) DO UPDATE SET facility_id=excluded.facility_id, snapshot_revision=excluded.snapshot_revision,
                booking_mode=excluded.booking_mode,
                service_id=excluded.service_id,practitioner_id=excluded.practitioner_id,
                evidence=excluded.evidence,approved_by=excluded.approved_by,approved_at=clock_timestamp(),revoked_at=NULL
            """).param("id", id).param("actor", actor).param("evidence", evidence).update());
    }

    private void configure(Capabilities config) {
        if (config == null || config.booking() == null || config.onboarding() == null || config.maps() == null
            || config.messaging() == null || config.messagesPerDay() == null || config.messagesPerDay() < 0
            || config.messagesPerDay() > 5000 || (config.messaging() && config.messagesPerDay() == 0)) {
            throw bad("Set all capabilities and a valid daily message limit");
        }
        db.sql("""
            UPDATE pilot_release SET booking_enabled=:booking,onboarding_enabled=:onboarding,maps_enabled=:maps,
                messaging_enabled=:messaging,messages_per_day=:limit WHERE singleton
            """).param("booking", config.booking()).param("onboarding", config.onboarding()).param("maps", config.maps())
            .param("messaging", config.messaging()).param("limit", config.messagesPerDay()).update();
    }

    private void phase(String value) {
        db.sql("UPDATE pilot_release SET phase = :phase WHERE singleton").param("phase", value).update();
    }

    private void saveReview(Review review, String actor) {
        if (review == null) throw bad("Review details are required");
        String snapshot;
        try {
            snapshot = json.writeValueAsString(metrics());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not record pilot metrics", e);
        }
        db.sql("""
            INSERT INTO pilot_daily_review(local_day,reviewer,metrics,data_accuracy,search_and_booking,delivery_and_support,
                incidents_and_feedback) VALUES (%s,:actor,cast(:metrics as jsonb),:data,:search,:delivery,:incidents)
            ON CONFLICT (local_day) DO UPDATE SET reviewer=excluded.reviewer,metrics=excluded.metrics,
                data_accuracy=excluded.data_accuracy,search_and_booking=excluded.search_and_booking,
                delivery_and_support=excluded.delivery_and_support,incidents_and_feedback=excluded.incidents_and_feedback,
                submitted_at=clock_timestamp()
            """.formatted(LOCAL_DAY)).param("actor", actor).param("metrics", snapshot)
            .param("data", label(review.dataAccuracy(), "Data accuracy findings", 600))
            .param("search", label(review.searchAndBooking(), "Search and booking findings", 600))
            .param("delivery", label(review.deliveryAndSupport(), "Delivery and support findings", 600))
            .param("incidents", label(review.incidentsAndFeedback(), "Incidents and feedback", 600)).update();
    }

    private Map<String, Long> metrics() {
        return db.sql("""
            WITH period AS (SELECT greatest(coalesce(first_opened_at,'infinity'),
                date_trunc('day',statement_timestamp() AT TIME ZONE 'Africa/Harare') AT TIME ZONE 'Africa/Harare') AS since FROM pilot_release),
            today AS (SELECT a.id FROM appointment a, period p WHERE a.created_at >= p.since)
            SELECT (SELECT count(*) FROM pilot_public_offering) AS visible_listings,
                (SELECT count(*) FROM pilot_eligible_offering WHERE registration_checked_at IS NULL
                    OR registration_checked_at <= statement_timestamp() - interval '1 month') AS stale_listings,
                (SELECT count(*) FROM today) AS new_requests,
                (SELECT count(*) FROM today t WHERE EXISTS (SELECT 1 FROM appointment_event e
                    WHERE e.appointment_id=t.id AND e.action='CONFIRMED')) AS confirmed_new_requests,
                (SELECT count(*) FROM notification_delivery d, period p WHERE d.updated_at>=p.since AND status IN ('ACCEPTED','DELIVERED')) AS accepted_deliveries,
                (SELECT count(*) FROM notification_delivery d, period p WHERE d.updated_at>=p.since AND status IN ('REVIEW','FAILED')
                    AND failure_code IS DISTINCT FROM 'REVIEW_CLOSED') AS delivery_review,
                (SELECT count(*) FROM pilot_provider_application WHERE status='PENDING') AS pending_providers,
                (SELECT count(*) FROM pilot_incident WHERE status='OPEN') AS open_incidents,
                coalesce((SELECT attempts FROM pilot_message_budget WHERE local_day=%s),0) AS message_attempts
            """.formatted(LOCAL_DAY)).query((rs, row) -> {
                Map<String, Long> counters = new LinkedHashMap<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) counters.put(rs.getMetaData().getColumnLabel(i), rs.getLong(i));
                return counters;
            }).single();
    }

    private Staff actor(Jwt jwt) {
        String subject = VerifiedIdentity.privileged(jwt).subject();
        String role = db.sql("""
            SELECT role FROM operations_membership WHERE subject=:actor AND revoked_at IS NULL
            AND (expires_at IS NULL OR expires_at>clock_timestamp()) FOR SHARE
            """).param("actor", subject).query(String.class).optional().orElseThrow(PilotController::forbidden);
        boolean authority = role.equals("OPERATOR") && db.sql("""
            SELECT subject FROM pilot_release_authority WHERE subject=:actor AND revoked_at IS NULL
            AND expires_at>clock_timestamp() FOR SHARE
            """).param("actor", subject).query(String.class).optional().isPresent();
        return new Staff(subject, role.equals("OPERATOR"), authority);
    }

    private LocalDate day() {
        return db.sql("SELECT " + LOCAL_DAY).query(LocalDate.class).single();
    }

    private void journal(String actor, String action, String target, String evidence) {
        db.sql("INSERT INTO pilot_release_event(action,actor_subject,target,evidence) VALUES (:action,:actor,:target,:evidence)")
            .param("action", action).param("actor", actor).param("target", target).param("evidence", evidence).update();
    }

    private static boolean visible(String phase) { return phase.equals("PREVIEW") || phase.equals("OPEN"); }

    private static void authority(Staff actor) { if (!actor.authority()) throw forbidden(); }

    private static void changed(int count) { if (count != 1) throw conflict("The target is unavailable or ineligible"); }

    private static UUID id(String value) {
        try {
            if (value != null) return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            throw bad("Invalid record reference");
        }
        throw bad("A record reference is required");
    }

    private static String label(String value, String name, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum
            || value.codePoints().anyMatch(Character::isISOControl)) throw bad(name + " is required and must be plain text");
        return value.strip();
    }

    private static ResponseStatusException bad(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason); }
    private static ResponseStatusException conflict(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT, reason); }
    private static ResponseStatusException forbidden() { return new ResponseStatusException(HttpStatus.FORBIDDEN, "Pilot access is required"); }

    record Capabilities(Boolean booking, Boolean onboarding, Boolean maps, Boolean messaging, Integer messagesPerDay) {}
    record Review(String dataAccuracy, String searchAndBooking, String deliveryAndSupport, String incidentsAndFeedback) {}
    record Command(String action, Long revision, String target, String evidence, Boolean passed, Capabilities capabilities,
                   Review review, String owner, LocalDate dueOn) {}
    record Release(String phase, long revision, Capabilities capabilities) {}
    record Dashboard(boolean writable, boolean authority, Release release, List<Map<String, Object>> checks,
                     List<Map<String, Object>> incidents, List<Map<String, Object>> reviews, List<Map<String, Object>> decisions,
                     Map<String, Long> metrics) {}
    record Cohort(List<Map<String, Object>> facilities, boolean more, List<Map<String, Object>> offerings, List<Map<String, Object>> approvals) {}
    private record Phase(String name, long revision) {}
    private record Staff(String subject, boolean writable, boolean authority) {}
}

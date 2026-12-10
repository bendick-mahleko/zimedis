package zw.co.zimedis.core.pilot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
@RequestMapping("/api/v1/pilot/learning")
@Transactional
class PilotLearningController {
    private static final Set<String> TOPICS = Set.of("ONBOARDING","SEARCH","DATA_ACCURACY","BOOKING","ACCESSIBILITY","CONNECTIVITY","SUPPORT");
    private static final Set<String> CATEGORIES = Set.of("ONBOARDING","SEARCH","DATA_QUALITY","PROVIDER_OPERATIONS","ACCESSIBILITY","CONNECTIVITY","SUPPORT","RANKING");
    private final JdbcClient db;
    private final PilotGate gate;
    private final PilotLearningReport report;
    private final ObjectMapper json;

    PilotLearningController(JdbcClient db, PilotGate gate, PilotLearningReport report, ObjectMapper json) {
        this.db = db;
        this.gate = gate;
        this.report = report;
        this.json = json;
    }

    @PostMapping("/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void feedback(@AuthenticationPrincipal Jwt jwt, @RequestBody Feedback body) {
        var identity = VerifiedIdentity.from(jwt);
        if (!gate.enforced() || !gate.lockForChange().directory()) throw conflict("Pilot feedback is closed");
        String topic = choice(body.topic(), TOPICS, "feedback topic");
        String experience = choice(body.experience(), Set.of("EASY","MIXED","DIFFICULT"), "experience");
        String audience = choice(body.audience(), Set.of("PATIENT","PROVIDER"), "audience");
        if (audience.equals("PATIENT")) {
            if (!db.sql("""
                SELECT EXISTS (SELECT 1 FROM booking_account WHERE subject=:actor AND suspended_at IS NULL AND consent_at IS NOT NULL)
                """).param("actor", identity.subject()).query(Boolean.class).single()) throw forbidden();
        } else {
            VerifiedIdentity.privileged(jwt);
            if (!db.sql("""
                SELECT EXISTS (SELECT 1 FROM booking_provider_membership m JOIN pilot_eligible_facility f ON f.tenant_id=m.tenant_id
                    JOIN pilot_facility_approval a ON a.facility_id=f.id AND a.tenant_id=f.tenant_id
                        AND a.locality_id=f.locality_id AND a.province_id=f.province_id AND a.revoked_at IS NULL
                    WHERE m.subject=:actor AND m.revoked_at IS NULL AND (m.expires_at IS NULL OR m.expires_at>clock_timestamp()))
                """).param("actor", identity.subject()).query(Boolean.class).single()) throw forbidden();
        }
        db.sql("""
            INSERT INTO pilot_feedback(local_day,actor_subject,audience,topic,experience)
            VALUES (:day,:actor,:audience,:topic,:experience)
            ON CONFLICT (local_day,actor_subject,audience,topic) DO UPDATE SET experience=excluded.experience
            """).param("day", report.today()).param("actor", identity.subject()).param("audience", audience)
            .param("topic", topic).param("experience", experience).update();
    }

    @GetMapping("/dashboard")
    public Dashboard dashboard(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) LocalDate start,
                               @RequestParam(required = false) LocalDate end) {
        Staff actor = staff(jwt, false);
        var period = report.period(start, end);
        var improvements = db.sql("""
            SELECT id,category,summary,owner,due_on,evidence,status,verification_evidence FROM pilot_improvement
            ORDER BY CASE status WHEN 'OPEN' THEN 0 ELSE 1 END,due_on,id LIMIT 100
            """).query().listOfRows();
        var observations = db.sql("""
            SELECT local_day,support_contacts,support_minutes,uptime_up,uptime_samples,evidence FROM pilot_daily_observation
            WHERE local_day BETWEEN :start AND :end ORDER BY local_day DESC LIMIT 90
            """).param("start", period.start()).param("end", period.end()).query().listOfRows();
        var assurance = db.sql("""
            SELECT local_day,security_review,privacy_review,restore_exercise,risk_register,dpia,threat_model,procedures
            FROM pilot_assurance_review ORDER BY created_at DESC LIMIT 12
            """).query().listOfRows();
        var decisions = db.sql("""
            SELECT d.id,d.outcome,d.period_start,d.period_end,d.evidence,d.decided_at,d.metrics::text AS metrics,
                EXISTS(SELECT 1 FROM pilot_learning_signoff s WHERE s.decision_id=d.id AND s.role='BUSINESS') AS signed_business,
                EXISTS(SELECT 1 FROM pilot_learning_signoff s WHERE s.decision_id=d.id AND s.role='PRODUCT') AS signed_product
            FROM pilot_learning_decision d ORDER BY proposed_at DESC LIMIT 30
            """).query().listOfRows();
        var versions = db.sql("""
            SELECT r.version,r.evidence,r.created_at,(r.version=s.ranking_version) AS active
            FROM pilot_ranking_revision r CROSS JOIN pilot_learning_state s ORDER BY r.created_at DESC LIMIT 30
            """).query().listOfRows();
        var services = db.sql("SELECT DISTINCT service_id,service_name FROM pilot_eligible_offering ORDER BY service_name,service_id LIMIT 250")
            .query().listOfRows();
        return new Dashboard(actor.writable(), actor.tuningAuthority(), actor.reviewRole(), period, report.metrics(period),
            report.feedback(period), observations, improvements, assurance, decisions, versions, services);
    }

    @PostMapping("/observation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void observation(@AuthenticationPrincipal Jwt jwt, @RequestBody Observation body) {
        Staff actor = staff(jwt, true);
        report.period(body.day(), body.day());
        if (body.day() == null || negatives(body.supportContacts(), body.supportMinutes(), body.uptimeUp(), body.uptimeSamples())
            || body.uptimeUp() > body.uptimeSamples()) throw bad("Provide valid daily counts and a monitoring sample denominator");
        String evidence = label(body.evidence(), "Monitoring and support evidence");
        db.sql("""
            INSERT INTO pilot_daily_observation(local_day,support_contacts,support_minutes,uptime_up,uptime_samples,evidence,recorded_by)
            VALUES (:day,:contacts,:minutes,:up,:samples,:evidence,:actor)
            ON CONFLICT (local_day) DO UPDATE SET support_contacts=excluded.support_contacts,support_minutes=excluded.support_minutes,
                uptime_up=excluded.uptime_up,uptime_samples=excluded.uptime_samples,evidence=excluded.evidence,
                recorded_by=excluded.recorded_by,updated_at=clock_timestamp()
            """).param("day", body.day()).param("contacts", body.supportContacts()).param("minutes", body.supportMinutes())
            .param("up", body.uptimeUp()).param("samples", body.uptimeSamples()).param("evidence", evidence)
            .param("actor", actor.subject()).update();
        journal(actor, "PILOT_DAILY_OBSERVATION", body.day().toString(), evidence);
    }

    @PostMapping("/improvements")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void improvement(@AuthenticationPrincipal Jwt jwt, @RequestBody Improvement body) {
        Staff actor = staff(jwt, true);
        if (body.dueOn() == null || body.dueOn().isBefore(report.today())) throw bad("Provide an improvement due date");
        UUID id = UUID.randomUUID();
        String evidence = label(body.evidence(), "Finding evidence");
        db.sql("""
            INSERT INTO pilot_improvement(id,category,summary,owner,due_on,evidence)
            VALUES (:id,:category,:summary,:owner,:due,:evidence)
            """).param("id", id).param("category", choice(body.category(), CATEGORIES, "improvement category"))
            .param("summary", label(body.summary(), "Improvement summary")).param("owner", label(body.owner(), "Owner"))
            .param("due", body.dueOn()).param("evidence", evidence).update();
        journal(actor, "PILOT_IMPROVEMENT_OPENED", id.toString(), evidence);
    }

    @PostMapping("/improvements/{id}/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void verify(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody Evidence body) {
        Staff actor = staff(jwt, true);
        String evidence = label(body.evidence(), "Verification evidence");
        if (db.sql("""
            UPDATE pilot_improvement SET status='VERIFIED',verification_evidence=:evidence,verified_at=clock_timestamp()
            WHERE id=:id AND status='OPEN'
            """).param("id", id).param("evidence", evidence).update() != 1) throw conflict("Open improvement required");
        journal(actor, "PILOT_IMPROVEMENT_VERIFIED", id.toString(), evidence);
    }

    @PostMapping("/assurance")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assurance(@AuthenticationPrincipal Jwt jwt, @RequestBody Assurance body) {
        Staff actor = staff(jwt, true);
        UUID id = UUID.randomUUID();
        db.sql("""
            INSERT INTO pilot_assurance_review(id,local_day,security_review,privacy_review,restore_exercise,risk_register,
                dpia,threat_model,procedures,recorded_by)
            VALUES (:id,:day,:security,:privacy,:restore,:risks,:dpia,:threats,:procedures,:actor)
            """).param("id", id).param("day", report.today())
            .param("security", label(body.securityReview(), "Security evidence"))
            .param("privacy", label(body.privacyReview(), "Privacy evidence"))
            .param("restore", label(body.restoreExercise(), "Restore evidence"))
            .param("risks", label(body.riskRegister(), "Risk register reference")).param("dpia", label(body.dpia(), "DPIA reference"))
            .param("threats", label(body.threatModel(), "Threat model reference"))
            .param("procedures", label(body.procedures(), "Procedure reference")).param("actor", actor.subject()).update();
        journal(actor, "PILOT_ASSURANCE_RECORDED", id.toString(), body.restoreExercise().strip());
    }

    @PostMapping("/ranking")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void tune(@AuthenticationPrincipal Jwt jwt, @RequestBody Tuning body) {
        Staff actor = staff(jwt, true);
        if (!actor.tuningAuthority()) throw forbidden();
        if (!gate.enforced() || !gate.lockForChange().directory()) throw conflict("An active pilot is required");
        String evidence = label(body.evidence(), "Ranking evidence");
        String currency = choice(body.currency(), Set.of("USD","ZWG"), "currency");
        String fee = label(body.feeType(), "Fee type");
        if (!fee.matches("[A-Z][A-Z0-9_]{0,39}") || body.serviceId() == null || body.improvementId() == null
            || body.upperAmount() == null || body.upperAmount().signum() <= 0 || body.upperAmount().scale() > 4
            || body.upperAmount().compareTo(new BigDecimal("999999999999999.9999")) > 0) {
            throw bad("Provide an eligible service, evidence-backed improvement, and positive price bound");
        }
        if (!db.sql("""
            SELECT EXISTS (SELECT 1 FROM pilot_improvement WHERE id=:id AND category='RANKING' AND status='VERIFIED')
                AND EXISTS (SELECT 1 FROM pilot_eligible_offering o
                    JOIN public_discovery_price p ON p.offering_id=o.offering_id
                    WHERE o.service_id=:service AND p.currency=:currency AND upper(p.fee_type)=:fee)
            """).param("id", body.improvementId()).param("service", body.serviceId()).param("currency", currency)
            .param("fee", fee).query(Boolean.class).single()) throw conflict("Verified ranking evidence and a matching pilot price are required");
        var state = db.sql("SELECT ranking_version,next_revision FROM pilot_learning_state WHERE singleton FOR UPDATE")
            .query((rs,row) -> new RankingState(rs.getString(1), rs.getInt(2))).single();
        String version = "1." + state.next();
        db.sql("INSERT INTO pilot_ranking_revision(version,previous_version,evidence,improvement_id) VALUES (:version,:previous,:evidence,:item)")
            .param("version", version).param("previous", state.version()).param("evidence", evidence).param("item", body.improvementId()).update();
        db.sql("""
            INSERT INTO public_comparison_price_bound(policy_version,service_id,currency,fee_type,upper_amount)
            SELECT :version,service_id,currency,fee_type,upper_amount FROM public_comparison_price_bound
            WHERE policy_version=:previous AND NOT (service_id=:service AND currency=:currency AND fee_type=:fee)
            UNION ALL SELECT :version,cast(:service AS uuid),cast(:currency AS char(3)),:fee,cast(:amount AS numeric)
            """).param("version", version).param("previous", state.version()).param("service", body.serviceId())
            .param("currency", currency).param("fee", fee).param("amount", body.upperAmount()).update();
        db.sql("UPDATE pilot_learning_state SET ranking_version=:version,next_revision=next_revision+1 WHERE singleton")
            .param("version", version).update();
        journal(actor, "PILOT_RANKING_ACTIVATED", version, evidence);
    }

    @PostMapping("/ranking/{version}/activate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void activate(@AuthenticationPrincipal Jwt jwt, @PathVariable String version, @RequestBody Evidence body) {
        Staff actor = staff(jwt, true);
        if (!actor.tuningAuthority()) throw forbidden();
        String evidence = label(body.evidence(), "Rollback evidence");
        if (db.sql("""
            UPDATE pilot_learning_state SET ranking_version=:version WHERE singleton AND ranking_version<>:version
                AND EXISTS (SELECT 1 FROM pilot_ranking_revision WHERE version=:version)
            """).param("version", version).update() != 1) throw conflict("Choose a different existing ranking revision");
        journal(actor, "PILOT_RANKING_REACTIVATED", version, evidence);
    }

    @PostMapping("/decisions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void propose(@AuthenticationPrincipal Jwt jwt, @RequestBody Proposal body) {
        Staff actor = staff(jwt, true);
        var period = report.period(body.start(), body.end());
        String outcome = choice(body.outcome(), Set.of("SCALE","REMEDIATE","PAUSE","NARROW"), "decision outcome");
        String evidence = label(body.evidence(), "Decision evidence");
        Map<String, Number> metrics = report.metrics(period);
        if (outcome.equals("SCALE")) requireScaleEvidence(metrics);
        UUID id = UUID.randomUUID();
        try {
            db.sql("""
                INSERT INTO pilot_learning_decision(id,outcome,period_start,period_end,evidence,metrics,proposed_by)
                VALUES (:id,:outcome,:start,:end,:evidence,cast(:metrics AS jsonb),:actor)
                """).param("id", id).param("outcome", outcome).param("start", period.start()).param("end", period.end())
                .param("evidence", evidence).param("metrics", json.writeValueAsString(metrics)).param("actor", actor.subject()).update();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not save the pilot decision evidence", e);
        }
        journal(actor, "PILOT_DECISION_PROPOSED", id.toString(), evidence);
    }

    @PostMapping("/decisions/{id}/sign")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sign(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody Evidence body) {
        Staff actor = staff(jwt, true);
        if (actor.reviewRole() == null) throw forbidden();
        String evidence = label(body.evidence(), "Sign-off evidence");
        var decision = db.sql("SELECT outcome,period_start,period_end FROM pilot_learning_decision WHERE id=:id AND decided_at IS NULL FOR UPDATE")
            .param("id", id).query((rs, row) -> new Proposal(rs.getString(1), rs.getObject(2, LocalDate.class),
                rs.getObject(3, LocalDate.class), null)).optional().orElseThrow(() -> conflict("A current unsigned decision is required"));
        if (decision.outcome().equals("SCALE")) requireScaleEvidence(report.metrics(report.period(decision.start(), decision.end())));
        if (db.sql("""
            INSERT INTO pilot_learning_signoff(decision_id,role,subject,evidence)
            VALUES (:id,:role,:actor,:evidence) ON CONFLICT DO NOTHING
            """).param("id", id).param("role", actor.reviewRole()).param("actor", actor.subject()).param("evidence", evidence).update() != 1) {
            throw conflict("This reviewer or role has already signed");
        }
        db.sql("""
            UPDATE pilot_learning_decision SET decided_at=clock_timestamp() WHERE id=:id
                AND (SELECT count(*) FROM pilot_learning_signoff WHERE decision_id=:id)=2
            """).param("id", id).update();
        journal(actor, "PILOT_DECISION_SIGNED_" + actor.reviewRole(), id.toString(), evidence);
    }

    private void requireScaleEvidence(Map<String, Number> metrics) {
        if (!gate.enforced() || !gate.lockForChange().phase().equals("OPEN")
            || metrics.get("booking_requests").longValue() == 0 || metrics.get("measured_searches").longValue() == 0
            || !db.sql("""
                SELECT NOT EXISTS (SELECT 1 FROM pilot_readiness_check WHERE NOT passed)
                    AND NOT EXISTS (SELECT 1 FROM pilot_incident WHERE status='OPEN' OR (status='ACCEPTED' AND due_on<:day))
                    AND EXISTS (SELECT 1 FROM pilot_assurance_review
                        WHERE local_day>=date_trunc('quarter',cast(:day AS timestamp))::date AND local_day<=:day)
                    AND (SELECT count(DISTINCT category) FROM pilot_improvement
                        WHERE category IN ('DATA_QUALITY','PROVIDER_OPERATIONS') AND status='VERIFIED'
                        AND verified_at>=(cast(:day AS timestamp) AT TIME ZONE 'Africa/Harare')-interval '90 days')=2
                """).param("day", report.today()).query(Boolean.class).single()) {
            throw conflict("Scaling requires an open pilot with measured use, readiness, current assurance and verified data and provider operations");
        }
    }

    private Staff staff(Jwt jwt, boolean write) {
        String subject = VerifiedIdentity.privileged(jwt).subject();
        String role = db.sql("""
            SELECT role FROM operations_membership WHERE subject=:actor AND revoked_at IS NULL
                AND (expires_at IS NULL OR expires_at>clock_timestamp()) FOR SHARE
            """).param("actor", subject).query(String.class).optional().orElseThrow(PilotLearningController::forbidden);
        boolean writable = role.equals("OPERATOR");
        if (!writable && write) throw forbidden();
        boolean tuning = writable && db.sql("""
            SELECT subject FROM pilot_release_authority WHERE subject=:actor AND revoked_at IS NULL
                AND expires_at>clock_timestamp() FOR SHARE
            """).param("actor", subject).query(String.class).optional().isPresent();
        String reviewer = !writable ? null : db.sql("""
            SELECT role FROM pilot_learning_reviewer WHERE subject=:actor AND revoked_at IS NULL
                AND expires_at>clock_timestamp() FOR SHARE
            """).param("actor", subject).query(String.class).optional().orElse(null);
        return new Staff(subject, writable, tuning, reviewer);
    }

    private void journal(Staff actor, String action, String target, String evidence) {
        db.sql("INSERT INTO pilot_release_event(action,actor_subject,target,evidence) VALUES (:action,:actor,:target,:evidence)")
            .param("action", action).param("actor", actor.subject()).param("target", target).param("evidence", evidence).update();
    }

    private static boolean negatives(Integer... values) {
        return java.util.Arrays.stream(values).anyMatch(value -> value == null || value < 0);
    }

    private static String label(String value, String name) {
        if (value == null || value.isBlank() || value.length() > 240 || value.codePoints().anyMatch(Character::isISOControl)) {
            throw bad(name + " is required and must be plain text");
        }
        return value.strip();
    }

    private static String choice(String value, Set<String> allowed, String name) {
        if (value == null || !allowed.contains(value)) throw bad("Invalid " + name);
        return value;
    }

    private static ResponseStatusException bad(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason); }
    private static ResponseStatusException conflict(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT, reason); }
    private static ResponseStatusException forbidden() { return new ResponseStatusException(HttpStatus.FORBIDDEN, "Pilot learning access required"); }

    record Feedback(String audience, String topic, String experience) {}
    record Evidence(String evidence) {}
    record Observation(LocalDate day, Integer supportContacts, Integer supportMinutes, Integer uptimeUp, Integer uptimeSamples, String evidence) {}
    record Improvement(String category, String summary, String owner, LocalDate dueOn, String evidence) {}
    record Assurance(String securityReview, String privacyReview, String restoreExercise, String riskRegister,
                     String dpia, String threatModel, String procedures) {}
    record Tuning(UUID serviceId, String currency, String feeType, BigDecimal upperAmount, UUID improvementId, String evidence) {}
    record Proposal(String outcome, LocalDate start, LocalDate end, String evidence) {}
    record Dashboard(boolean writable, boolean tuningAuthority, String reviewRole, PilotLearningReport.Period period,
                     Map<String, Number> metrics, List<Map<String,Object>> feedback, List<Map<String,Object>> observations,
                     List<Map<String,Object>> improvements, List<Map<String,Object>> assurance, List<Map<String,Object>> decisions,
                     List<Map<String,Object>> rankingVersions, List<Map<String,Object>> services) {}
    private record Staff(String subject, boolean writable, boolean tuningAuthority, String reviewRole) {}
    private record RankingState(String version, int next) {}
}

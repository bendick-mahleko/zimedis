package zw.co.zimedis.core.operations;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/v1/operations")
@Transactional
class OperationsController {
    private final JdbcClient db;
    private final OperationsReport reports;
    private final MeterRegistry metrics;

    OperationsController(JdbcClient db, OperationsReport reports, MeterRegistry metrics) {
        this.db = db;
        this.reports = reports;
        this.metrics = metrics;
    }

    @GetMapping("/summary")
    public Summary summary(@AuthenticationPrincipal Jwt jwt) {
        return new Summary(role(jwt, false), reports.current());
    }

    @GetMapping("/report.csv")
    public ResponseEntity<String> export(@AuthenticationPrincipal Jwt jwt) {
        role(jwt, false);
        StringBuilder csv = new StringBuilder("measure,value\r\n");
        reports.current().forEach((measure, value) -> csv.append(measure).append(',').append(value).append("\r\n"));
        audit(VerifiedIdentity.from(jwt).subject(), "EXPORT", "REPORT", "AGGREGATE");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=zimedis-operations.csv")
            .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=utf-8").body(csv.toString());
    }

    @GetMapping("/records/{kind}")
    public Records records(@AuthenticationPrincipal Jwt jwt, @PathVariable String kind,
                           @RequestParam(defaultValue = "0") int page) {
        String role = role(jwt, false);
        if (page < 0 || page > 10000) throw bad("Invalid page");
        String query = switch (kind) {
            case "accounts" -> """
                SELECT id::text, 'Booking account', CASE WHEN suspended_at IS NULL THEN 'ACTIVE' ELSE 'SUSPENDED' END, ''
                FROM booking_account""";
            case "facilities" -> "SELECT id::text, name, status, facility_type FROM facility";
            case "practitioners" -> "SELECT id::text, display_name, status, coalesce(council,'') FROM practitioner";
            case "districts" -> "SELECT id::text, name, district_type, code FROM district";
            case "localities" -> "SELECT id::text, name, 'LOCALITY', '' FROM locality";
            case "catalogue" -> "SELECT id::text, version, status, '' FROM catalogue_version";
            case "aid-plans" -> "SELECT id::text, name, code, '' FROM aid_plan";
            case "verification" -> """
                SELECT id::text, dimension, decision, coalesce(facility_id, practitioner_id)::text
                FROM directory_verification""";
            case "corrections" -> """
                SELECT id::text, 'Correction', status, coalesce(facility_id, practitioner_id)::text
                FROM directory_correction""";
            case "plans" -> "SELECT code, name, CASE WHEN active THEN 'ACTIVE' ELSE 'DRAFT' END, '' FROM operations_plan";
            case "flags" -> "SELECT code, code, CASE WHEN enabled THEN 'ON' ELSE 'OFF' END, '' FROM operations_effective_feature_flag";
            case "deliveries" -> """
                SELECT id::text, channel || ' · ' || template, status, coalesce(failure_code, '')
                FROM notification_delivery WHERE status IN ('REVIEW','FAILED') AND failure_code IS DISTINCT FROM 'REVIEW_CLOSED'""";
            case "imports" -> "SELECT id::text, mapping_version, status, source_id::text FROM import_batch";
            default -> throw bad("Unknown record group");
        };
        var records = db.sql("SELECT * FROM (" + query + ") AS r(id, label, state, detail) ORDER BY id LIMIT 26 OFFSET :offset")
            .param("offset", page * 25).query((rs, row) -> new Row(rs.getString(1), rs.getString(2),
                rs.getString(3), rs.getString(4))).list();
        return new Records("OPERATOR".equals(role), records.subList(0, Math.min(25, records.size())), records.size() > 25);
    }

    @GetMapping("/corrections/{id}")
    public Map<String, String> correction(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        role(jwt, true);
        return db.sql("SELECT proposed_change::text FROM directory_correction WHERE id = :id")
            .param("id", id).query(String.class).optional().map(proposal -> Map.of("proposal", proposal))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping("/command")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(@AuthenticationPrincipal Jwt jwt, @RequestBody Command command) {
        role(jwt, true);
        if (command.action() == null || command.id() == null) throw bad("An action and record are required");
        String subject = VerifiedIdentity.from(jwt).subject();
        int changed = switch (command.action()) {
            case "SUSPEND_ACCOUNT" -> update("UPDATE booking_account SET suspended_at = statement_timestamp() WHERE id = :id AND suspended_at IS NULL", command);
            case "RESTORE_ACCOUNT" -> update("UPDATE booking_account SET suspended_at = NULL WHERE id = :id AND suspended_at IS NOT NULL", command);
            case "SUSPEND_FACILITY" -> update("UPDATE facility SET status = 'SUSPENDED', version = version + 1 WHERE id = :id AND status = 'ACTIVE'", command);
            case "SUSPEND_PRACTITIONER" -> update("UPDATE practitioner SET status = 'SUSPENDED', version = version + 1 WHERE id = :id AND status = 'ACTIVE'", command);
            case "RENAME_DISTRICT" -> rename("district", command);
            case "RENAME_LOCALITY" -> rename("locality", command);
            case "RENAME_AID_PLAN" -> rename("aid_plan", command);
            case "RETIRE_CATALOGUE" -> update("UPDATE catalogue_version SET status = 'RETIRED' WHERE id = :id AND status <> 'RETIRED'", command);
            case "APPROVE_CORRECTION", "REJECT_CORRECTION" -> db.sql("""
                UPDATE directory_correction SET status = :status, reviewer = :reviewer, reviewed_at = statement_timestamp(),
                    review_reason = :reason WHERE id = :id AND status = 'PENDING'
                """).param("id", id(command.id())).param("reviewer", subject).param("reason", label(command.value(), 240))
                .param("status", "APPROVE_CORRECTION".equals(command.action()) ? "APPROVED" : "REJECTED").update();
            case "VERIFY_FACILITY", "VERIFY_PRACTITIONER", "REVOKE_FACILITY", "REVOKE_PRACTITIONER" ->
                verification(command, subject);
            case "SET_FLAG" -> db.sql("""
                UPDATE operations_feature_flag f SET enabled=:value,updated_at=statement_timestamp() WHERE f.code=:id
                    AND (NOT :value OR NOT EXISTS(SELECT 1 FROM assurance_release r WHERE r.flag_code=f.code AND r.state='ROLLBACK_REQUIRED'))
                """)
                .param("id", command.id()).param("value", bool(command.value())).update();
            case "SAVE_PLAN" -> savePlan(command);
            case "RETIRE_PLAN" -> db.sql("UPDATE operations_plan SET active = false WHERE code = :id AND active")
                .param("id", command.id()).update();
            case "RETRY_SMS" -> update("""
                UPDATE notification_delivery SET status = 'QUEUED', due_at = statement_timestamp(), updated_at = statement_timestamp()
                WHERE id = :id AND channel = 'SMS' AND status = 'REVIEW' AND provider_reference IS NULL
                """, command);
            case "CLOSE_DELIVERY" -> update("""
                UPDATE notification_delivery SET status = 'FAILED', failure_code = 'REVIEW_CLOSED', updated_at = statement_timestamp()
                WHERE id = :id AND status IN ('REVIEW','FAILED') AND failure_code IS DISTINCT FROM 'REVIEW_CLOSED'
                """, command);
            default -> throw bad("Unknown operation");
        };
        if (changed != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "The record is unavailable or has already changed");
        audit(subject, command.action(), "OPERATIONS", command.id());
    }

    private String role(Jwt jwt, boolean mutation) {
        var identity = VerifiedIdentity.privileged(jwt);
        String role = db.sql("""
            SELECT role FROM operations_membership WHERE subject = :subject AND revoked_at IS NULL
                AND (expires_at IS NULL OR expires_at > clock_timestamp()) FOR SHARE
            """).param("subject", identity.subject()).query(String.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Operations access is required"));
        if (mutation && !"OPERATOR".equals(role)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Operator required");
        return role;
    }

    private int update(String sql, Command command) {
        return db.sql(sql).param("id", id(command.id())).update();
    }

    private int rename(String table, Command command) {
        return db.sql("UPDATE " + table + " SET name = :name WHERE id = :id")
            .param("id", id(command.id())).param("name", label(command.value(), 120)).update();
    }

    private int verification(Command command, String subject) {
        boolean facility = command.action().endsWith("_FACILITY");
        String table = facility ? "facility" : "practitioner";
        String column = facility ? "facility_id" : "practitioner_id";
        return db.sql("""
            INSERT INTO directory_verification(id, %s, dimension, decision, evidence_reference, reviewer, decided_at)
            SELECT gen_random_uuid(), id, 'REGISTRATION', :decision, :evidence, :actor, clock_timestamp()
            FROM %s WHERE id = :id
            """.formatted(column, table)).param("id", id(command.id())).param("actor", subject)
            .param("decision", command.action().startsWith("REVOKE") ? "REVOKED" : "APPROVED")
            .param("evidence", label(command.value(), 240)).update();
    }

    private int savePlan(Command command) {
        if (!command.id().matches("[A-Z][A-Z0-9_]{0,39}")) throw bad("Use an uppercase plan code");
        return db.sql("""
            INSERT INTO operations_plan(code, name) VALUES (:id,:name)
            ON CONFLICT (code) DO UPDATE SET name = excluded.name
            """).param("id", command.id()).param("name", label(command.value(), 120)).update();
    }

    private void audit(String actor, String action, String type, String reference) {
        try {
            db.sql("""
                INSERT INTO audit_event(id, actor_reference, action, resource_type, resource_reference, outcome, correlation_id)
                VALUES (gen_random_uuid(), :actor, :action, :type, :reference, 'COMPLETED', gen_random_uuid())
                """).param("actor", actor).param("action", action).param("type", type).param("reference", reference).update();
        } catch (DataAccessException failure) {
            metrics.counter("zimedis.audit.failures").increment();
            throw failure;
        }
    }

    private static String label(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max || value.codePoints().anyMatch(Character::isISOControl)) {
            throw bad("A concise valid value is required");
        }
        return value.strip();
    }

    private static UUID id(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            throw bad("Invalid record reference");
        }
    }

    private static boolean bool(String value) {
        if (!"true".equals(value) && !"false".equals(value)) throw bad("Use true or false");
        return Boolean.parseBoolean(value);
    }

    private static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    record Command(String action, String id, String value) {}
    record Summary(String role, Map<String, Long> metrics) {}
    record Row(String id, String label, String state, String detail) {}
    record Records(boolean writable, List<Row> rows, boolean more) {}
}

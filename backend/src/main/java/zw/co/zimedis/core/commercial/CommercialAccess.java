package zw.co.zimedis.core.commercial;

import static org.springframework.http.HttpStatus.*;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import zw.co.zimedis.core.security.VerifiedIdentity;

@Component
class CommercialAccess {
    enum Capability { SUBSCRIPTIONS, PAYMENTS, NAVIGATION, OUTREACH, EXTERNAL_SCHEDULE, REVIEWS }

    final JdbcClient db;
    private final boolean environmentEnabled;

    CommercialAccess(JdbcClient db, @Value("${zimedis.commercial.enabled:false}") boolean environmentEnabled) {
        this.db = db;
        this.environmentEnabled = environmentEnabled;
    }

    boolean pilotReady() {
        return environmentEnabled && db.sql("""
            SELECT EXISTS (SELECT 1 FROM pilot_release WHERE phase='OPEN')
                AND NOT EXISTS (SELECT 1 FROM pilot_readiness_check WHERE NOT passed)
                AND NOT EXISTS (SELECT 1 FROM pilot_incident WHERE status='OPEN'
                    OR (status='ACCEPTED' AND due_on < (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date))
                AND coalesce((SELECT d.outcome='SCALE'
                    AND d.period_end BETWEEN (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date - 89
                        AND (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date
                    AND (SELECT count(*) FROM pilot_learning_signoff s WHERE s.decision_id=d.id)=2
                    FROM pilot_learning_decision d WHERE d.decided_at IS NOT NULL ORDER BY d.decided_at DESC,d.id DESC LIMIT 1),false)
            """).query(Boolean.class).single();
    }

    boolean active(Capability capability) {
        return pilotReady() && db.sql("SELECT enabled FROM commercial_release WHERE capability=:cap")
            .param("cap", capability.name()).query(Boolean.class).single();
    }

    void require(Capability capability) {
        if (!pilotReady() || !db.sql("SELECT enabled FROM commercial_release WHERE capability=:cap FOR SHARE")
            .param("cap", capability.name()).query(Boolean.class).single()) throw unavailable("This commercial feature is closed");
    }

    void operator(VerifiedIdentity actor) {
        privileged(actor);
        db.sql("""
            SELECT subject FROM operations_membership WHERE subject=:actor AND role='OPERATOR' AND revoked_at IS NULL
            AND (expires_at IS NULL OR expires_at>statement_timestamp()) FOR SHARE
            """).param("actor", actor.subject()).query(String.class).optional().orElseThrow(CommercialAccess::forbidden);
    }

    void releaseAuthority(VerifiedIdentity actor) {
        operator(actor);
        db.sql("""
            SELECT subject FROM pilot_release_authority WHERE subject=:actor AND revoked_at IS NULL AND expires_at>statement_timestamp() FOR SHARE
            """).param("actor", actor.subject()).query(String.class).optional().orElseThrow(CommercialAccess::forbidden);
    }

    void finance(VerifiedIdentity actor) {
        operator(actor);
        db.sql("""
            SELECT subject FROM commercial_finance_member WHERE subject=:actor AND revoked_at IS NULL AND expires_at>statement_timestamp() FOR SHARE
            """).param("actor", actor.subject()).query(String.class).optional().orElseThrow(CommercialAccess::forbidden);
    }

    void provider(VerifiedIdentity actor, UUID tenant) {
        privileged(actor);
        db.sql("""
            SELECT tenant_id FROM booking_provider_membership WHERE subject=:actor AND tenant_id=:tenant
                AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at>statement_timestamp()) FOR SHARE
            """).param("actor", actor.subject()).param("tenant", tenant).query(UUID.class).optional()
            .orElseThrow(CommercialAccess::missing);
    }

    UUID patient(VerifiedIdentity actor) {
        return db.sql("""
            SELECT id FROM booking_account WHERE subject=:actor AND suspended_at IS NULL AND consent_at IS NOT NULL FOR SHARE
            """).param("actor", actor.subject()).query(UUID.class).optional().orElseThrow(CommercialAccess::forbidden);
    }

    UUID payer(VerifiedIdentity actor) {
        return db.sql("SELECT id FROM booking_account WHERE subject=:actor").param("actor", actor.subject())
            .query(UUID.class).optional().orElseThrow(CommercialAccess::forbidden);
    }

    Offering offering(UUID id) {
        return db.sql("""
            SELECT d.offering_id,d.facility_id,f.tenant_id,d.service_name,d.facility_name
            FROM pilot_public_offering d JOIN facility f ON f.id=d.facility_id WHERE d.offering_id=:id
            """).param("id", id).query((rs, row) -> new Offering(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5))).optional().orElseThrow(CommercialAccess::missing);
    }

    void audit(VerifiedIdentity actor, String action, Object target, String outcome) {
        db.sql("""
            INSERT INTO audit_event(id,actor_reference,action,resource_type,resource_reference,outcome,correlation_id)
            VALUES(gen_random_uuid(),:actor,:action,'COMMERCIAL',:target,:outcome,gen_random_uuid())
            """).param("actor", actor.subject()).param("action", action).param("target", String.valueOf(target))
            .param("outcome", outcome).update();
    }

    private static void privileged(VerifiedIdentity actor) {
        if (!actor.mfa()) throw forbidden();
    }

    static String label(String value, int max) {
        if (value == null || value.isBlank() || value.length()>max || value.codePoints().anyMatch(Character::isISOControl)) {
            throw bad("A valid value is required");
        }
        return value.strip();
    }

    static String currency(String value) {
        if (!"USD".equals(value) && !"ZWG".equals(value)) throw bad("Unsupported currency");
        return value;
    }

    static java.math.BigDecimal amount(java.math.BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.scale() > 4
            || value.compareTo(new java.math.BigDecimal("999999999999999.9999")) > 0) throw bad("Invalid positive amount");
        return value;
    }

    static ResponseStatusException bad(String reason) { return new ResponseStatusException(BAD_REQUEST, reason); }
    static ResponseStatusException conflict(String reason) { return new ResponseStatusException(CONFLICT, reason); }
    static ResponseStatusException unavailable(String reason) { return new ResponseStatusException(SERVICE_UNAVAILABLE, reason); }
    static ResponseStatusException forbidden() { return new ResponseStatusException(FORBIDDEN, "Commercial access is required"); }
    static ResponseStatusException missing() { return new ResponseStatusException(NOT_FOUND, "Commercial resource unavailable"); }

    record Offering(UUID id, UUID facility, UUID tenant, String serviceName, String facilityName) {}
}

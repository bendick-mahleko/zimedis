package zw.co.zimedis.core.national;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import zw.co.zimedis.core.security.VerifiedIdentity;

@Component
class NationalAccess {
    final JdbcClient db;

    NationalAccess(JdbcClient db) {
        this.db = db;
    }

    String staff(Jwt jwt, boolean write) {
        String subject = VerifiedIdentity.privileged(jwt).subject();
        return db.sql("""
            SELECT subject FROM operations_membership WHERE subject=:actor AND revoked_at IS NULL
                AND (expires_at IS NULL OR expires_at>statement_timestamp()) AND (NOT :write OR role='OPERATOR') FOR SHARE
            """).param("actor",subject).param("write",write).query(String.class).optional().orElseThrow(NationalAccess::forbidden);
    }

    String authority(Jwt jwt) {
        String subject = staff(jwt,true);
        return db.sql("""
            SELECT subject FROM pilot_release_authority WHERE subject=:actor AND revoked_at IS NULL
                AND expires_at>statement_timestamp() FOR SHARE
            """).param("actor",subject).query(String.class).optional().orElseThrow(NationalAccess::forbidden);
    }

    void requireSource(UUID source) {
        db.sql("SELECT id FROM data_source WHERE id=:id AND approved_at<=statement_timestamp() FOR SHARE")
            .param("id",source).query(UUID.class).optional().orElseThrow(() -> conflict("A current approved source is required"));
    }

    void audit(String actor, String action, Object target, String evidence) {
        db.sql("""
            INSERT INTO audit_event(id,actor_reference,action,resource_type,resource_reference,outcome,correlation_id)
            VALUES(gen_random_uuid(),:actor,:action,'NATIONAL',:target,:outcome,gen_random_uuid())
            """).param("actor",actor).param("action",action).param("target",String.valueOf(target))
            .param("outcome",evidence).update();
    }

    static String label(String value,int max) {
        if (value==null || value.isBlank() || value.length()>max || value.codePoints().anyMatch(Character::isISOControl)) {
            throw bad("A valid value is required");
        }
        return value.strip();
    }

    static String reference(String value) {
        if (value==null || !value.matches("[A-Za-z0-9._:-]{1,120}")) throw bad("Invalid reference");
        return value;
    }

    static int range(Integer value,int minimum,int maximum) {
        if (value==null || value<minimum || value>maximum) throw bad("A value in the supported range is required");
        return value;
    }

    static OffsetDateTime past(OffsetDateTime date) {
        if (date==null || date.isAfter(OffsetDateTime.now())) throw bad("The measurement cannot be in the future");
        return date;
    }

    static ResponseStatusException bad(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,reason); }
    static ResponseStatusException conflict(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT,reason); }
    static ResponseStatusException forbidden() { return new ResponseStatusException(HttpStatus.FORBIDDEN,"National rollout access is required"); }
    static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Reference unavailable"); }

    record Reference(UUID id) {}
}

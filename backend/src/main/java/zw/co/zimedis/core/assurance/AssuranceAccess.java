package zw.co.zimedis.core.assurance;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import zw.co.zimedis.core.security.VerifiedIdentity;

@Component
class AssuranceAccess {
    static final String LOCAL_DAY = "(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date";
    final JdbcClient db;

    AssuranceAccess(JdbcClient db) {
        this.db = db;
    }

    Staff staff(Jwt jwt) {
        String actor = VerifiedIdentity.privileged(jwt).subject();
        return db.sql("""
            SELECT role FROM operations_membership WHERE subject=:actor AND revoked_at IS NULL
                AND (expires_at IS NULL OR expires_at>statement_timestamp()) FOR SHARE
            """).param("actor",actor).query(String.class).optional().map(role -> new Staff(actor,role)).orElseThrow(AssuranceAccess::forbidden);
    }

    String operator(Jwt jwt) {
        var staff = staff(jwt);
        if (!"OPERATOR".equals(staff.role())) throw forbidden();
        return staff.subject();
    }

    String authority(Jwt jwt) {
        String subject = operator(jwt);
        return db.sql("""
            SELECT subject FROM pilot_release_authority WHERE subject=:actor AND revoked_at IS NULL
                AND expires_at>statement_timestamp() FOR SHARE
            """).param("actor",subject).query(String.class).optional().orElseThrow(AssuranceAccess::forbidden);
    }

    String privacyOfficer(Jwt jwt) {
        String subject = operator(jwt);
        return db.sql("""
            SELECT subject FROM assurance_privacy_officer WHERE subject=:actor AND revoked_at IS NULL
                AND expires_at>statement_timestamp() FOR SHARE
            """).param("actor",subject).query(String.class).optional().orElseThrow(AssuranceAccess::forbidden);
    }

    String finance(Jwt jwt) {
        String subject = operator(jwt);
        return db.sql("""
            SELECT subject FROM commercial_finance_member WHERE subject=:actor AND revoked_at IS NULL
                AND expires_at>statement_timestamp() FOR SHARE
            """).param("actor",subject).query(String.class).optional().orElseThrow(AssuranceAccess::forbidden);
    }

    LocalDate today() {
        return db.sql("SELECT " + LOCAL_DAY).query(LocalDate.class).single();
    }

    void audit(String actor,String action,String resource,Object reference,String outcome) {
        db.sql("""
            INSERT INTO audit_event(id,actor_reference,action,resource_type,resource_reference,outcome,correlation_id)
            VALUES(gen_random_uuid(),:actor,:action,:resource,:reference,:outcome,gen_random_uuid())
            """).param("actor",actor).param("action",action).param("resource",resource)
            .param("reference",String.valueOf(reference)).param("outcome",outcome).update();
    }

    static String label(String value,int limit) {
        if (value==null || value.isBlank() || value.length()>limit || value.codePoints().anyMatch(Character::isISOControl)) {
            throw bad("A concise valid value is required");
        }
        return value.strip();
    }

    static String reference(String value) {
        if (value==null || !value.matches("[A-Za-z0-9._:/-]{1,160}")) throw bad("A valid evidence reference is required");
        return value;
    }

    static LocalDate deadline(LocalDate value,LocalDate today) {
        if (value==null || value.isBefore(today) || value.isAfter(today.plusYears(1))) throw bad("Choose a due date within one year");
        return value;
    }

    static int range(Integer value,int minimum,int maximum) {
        if (value==null || value<minimum || value>maximum) throw bad("Enter a value within the supported range");
        return value;
    }

    static void changed(int count) {
        if (count!=1) throw conflict("The record changed or is unavailable for this action");
    }

    static ResponseStatusException bad(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,reason); }
    static ResponseStatusException conflict(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT,reason); }
    static ResponseStatusException forbidden() { return new ResponseStatusException(HttpStatus.FORBIDDEN,"Assurance access is required"); }
    static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Reference unavailable"); }

    record Staff(String subject,String role) {}
    record Reference(UUID id) {}
}

package zw.co.zimedis.core.assurance;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class AssuranceScheduler {
    private final JdbcClient db;
    private final int privacyDetailRetentionDays;

    AssuranceScheduler(JdbcClient db,@Value("${zimedis.assurance.privacy-detail-retention-days:0}") int privacyDetailRetentionDays) {
        this.db = db;
        if (privacyDetailRetentionDays<0 || privacyDetailRetentionDays>3650) throw new IllegalArgumentException("Invalid privacy detail retention interval");
        this.privacyDetailRetentionDays = privacyDetailRetentionDays;
    }

    @Scheduled(fixedDelayString="${zimedis.assurance.poll-ms:900000}")
    public void refresh() {
        db.sql("""
            WITH due AS (
                SELECT code,next_due,cadence_days FROM assurance_control
                WHERE next_due<=%s FOR UPDATE SKIP LOCKED
            ), queued AS (
                INSERT INTO assurance_run(control_code,due_on)
                SELECT code,next_due FROM due ON CONFLICT DO NOTHING
            )
            UPDATE assurance_control c SET next_due=d.next_due+d.cadence_days FROM due d WHERE c.code=d.code
            """.formatted(AssuranceAccess.LOCAL_DAY)).update();
        if (privacyDetailRetentionDays>0) {
            db.sql("""
                WITH expired AS (
                    SELECT id FROM assurance_privacy_request WHERE details IS NOT NULL AND state IN ('COMPLETED','DECLINED','CANCELLED')
                        AND decided_at<statement_timestamp()-make_interval(days=>:days)
                    ORDER BY decided_at,id LIMIT 500 FOR UPDATE SKIP LOCKED
                ), redacted AS (
                    UPDATE assurance_privacy_request SET details=NULL WHERE id IN (SELECT id FROM expired) RETURNING id
                )
                INSERT INTO audit_event(id,actor_reference,action,resource_type,resource_reference,outcome,correlation_id)
                SELECT gen_random_uuid(),'assurance-retention','PRIVACY_DETAIL_REDACTED','PRIVACY_REQUEST',id::text,'RETENTION',gen_random_uuid()
                FROM redacted
                """).param("days",privacyDetailRetentionDays).update();
        }
    }
}

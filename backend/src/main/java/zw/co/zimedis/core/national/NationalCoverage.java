package zw.co.zimedis.core.national;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class NationalCoverage {
    private final JdbcClient db;

    NationalCoverage(JdbcClient db) {
        this.db = db;
    }

    @Scheduled(fixedDelayString="${zimedis.national.coverage-poll-ms:60000}")
    @Transactional(timeout=45)
    public void refresh() {
        if (db.sql("""
            SELECT EXISTS(SELECT 1 FROM national_province_rollout WHERE state='OPEN')
                AND pg_try_advisory_xact_lock(853400,11)
            """).query(Boolean.class).single()) refresh(null);
    }

    void refresh(UUID province) {
        db.sql("SELECT national_refresh_coverage(cast(:province AS uuid))").param("province",province).query(Integer.class).single();
    }
}

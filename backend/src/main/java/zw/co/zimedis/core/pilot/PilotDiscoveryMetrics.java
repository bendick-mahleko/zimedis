package zw.co.zimedis.core.pilot;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PilotDiscoveryMetrics {
    private final JdbcClient db;
    private final PilotGate gate;

    public PilotDiscoveryMetrics(JdbcClient db, PilotGate gate) {
        this.db = db;
        this.gate = gate;
    }

    @Transactional(propagation = Propagation.NESTED)
    public UUID impression(List<UUID> offeringIds) {
        if (!gate.enforced() || !gate.status().directory()) return null;
        UUID id = UUID.randomUUID();
        db.sql("""
            INSERT INTO pilot_search_observation(id,local_day,shown_offerings,expires_at)
            VALUES (:id,(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date,
                cast(:offerings AS uuid[]),statement_timestamp()+interval '30 minutes')
            """).param("id", id).param("offerings", "{" + String.join(",", offeringIds.stream().map(UUID::toString).toList()) + "}").update();
        return offeringIds.isEmpty() ? null : id;
    }

    @Transactional(propagation = Propagation.NESTED)
    public void profileOpened(UUID journey, UUID offering) {
        if (journey == null || !gate.enforced()) return;
        db.sql("""
            UPDATE pilot_search_observation SET profile_opened=true
            WHERE id=:journey AND NOT profile_opened AND expires_at>statement_timestamp() AND :offering=ANY(shown_offerings)
            """).param("journey", journey).param("offering", offering).update();
    }

    public String rankingVersion() {
        if (!gate.enforced()) return "1.0";
        return db.sql("SELECT ranking_version FROM pilot_learning_state WHERE singleton").query(String.class).single();
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000)
    public void prune() {
        db.sql("""
            DELETE FROM pilot_search_observation WHERE id IN (SELECT id FROM pilot_search_observation
                WHERE local_day < (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date - 90
                ORDER BY local_day LIMIT 10000)
            """).update();
        db.sql("""
            DELETE FROM pilot_feedback WHERE local_day < (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date - 90
            """).update();
    }
}

package zw.co.zimedis.core.operations;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class OperationsReport {
    private static final String QUERY = """
        SELECT
            (SELECT count(*) FROM booking_account WHERE suspended_at IS NULL) AS active_accounts,
            (SELECT count(*) FROM appointment WHERE status = 'PENDING') AS pending_appointments,
            (SELECT count(*) FROM appointment WHERE status = 'CONFIRMED') AS confirmed_appointments,
            (SELECT count(*) FROM import_batch WHERE status IN ('STAGED','REVIEW')) AS imports_awaiting_review,
            (SELECT count(*) FROM directory_correction WHERE status = 'PENDING') AS corrections_awaiting_review,
            (SELECT count(*) FROM public_discovery_offering WHERE registration_checked_at IS NULL
                OR registration_checked_at <= statement_timestamp() - interval '1 month') AS stale_directory_offerings,
            (SELECT count(*) FROM outbox_event WHERE event_type = 'APPOINTMENT_NOTIFICATION' AND processed_at IS NULL) AS pending_outbox,
            (SELECT count(*) FROM notification_delivery WHERE status IN ('REVIEW','FAILED')
                AND failure_code IS DISTINCT FROM 'REVIEW_CLOSED') AS delivery_review,
            (SELECT count(*) FROM notification_delivery WHERE status = 'QUEUED' AND due_at <= statement_timestamp()) AS deliveries_due,
            (SELECT count(*) FROM audit_event WHERE occurred_at >= statement_timestamp() - interval '1 day') AS audit_events_24h,
            (SELECT count(*) FROM national_source_health WHERE status='STALE') AS national_stale_sources,
            (SELECT coalesce(sum(pending_batches),0)::bigint FROM national_source_health) AS national_batches_awaiting_review,
            (SELECT count(*) FROM national_province_rollout r WHERE r.state='OPEN' AND NOT EXISTS
                (SELECT 1 FROM national_public_province n WHERE n.province_id=r.province_id)) AS national_suspended_provinces,
            (SELECT count(*) FROM assurance_run WHERE (status='DUE' AND due_on<(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date)
                OR (status='ACTION_REQUIRED' AND action_due<(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date)) AS overdue_assurance,
            (SELECT count(*) FROM assurance_privacy_request WHERE state IN ('SUBMITTED','IN_REVIEW')
                AND due_on<(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date) AS overdue_privacy,
            (SELECT count(*) FROM assurance_incident WHERE state='RESOLVED'
                AND review_due<(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date) AS overdue_incident_reviews,
            (SELECT count(*) FROM assurance_release WHERE state='ROLLBACK_REQUIRED') AS releases_awaiting_rollback,
            (SELECT coalesce(extract(epoch FROM statement_timestamp() - min(created_at)), 0)::bigint FROM outbox_event
                WHERE event_type = 'APPOINTMENT_NOTIFICATION' AND processed_at IS NULL) AS outbox_age_seconds,
            (SELECT coalesce(extract(epoch FROM statement_timestamp() - min(due_at)), 0)::bigint FROM notification_delivery
                WHERE status = 'QUEUED' AND due_at <= statement_timestamp()) AS delivery_age_seconds
        """;
    private final JdbcClient db;
    private final MeterRegistry metrics;
    private volatile Map<String, Long> sampled = Map.of();
    private volatile Instant sampledAt = Instant.EPOCH;

    OperationsReport(JdbcClient db, MeterRegistry metrics) {
        this.db = db;
        this.metrics = metrics;
        for (String key : new String[] {"active_accounts", "pending_appointments", "confirmed_appointments",
            "imports_awaiting_review", "corrections_awaiting_review", "stale_directory_offerings", "pending_outbox",
            "delivery_review", "deliveries_due", "audit_events_24h", "outbox_age_seconds", "delivery_age_seconds",
            "national_stale_sources", "national_batches_awaiting_review", "national_suspended_provinces",
            "overdue_assurance", "overdue_privacy", "overdue_incident_reviews", "releases_awaiting_rollback"}) {
            metrics.gauge("zimedis.operations", java.util.List.of(io.micrometer.core.instrument.Tag.of("measure", key)),
                this, report -> report.sampled.containsKey(key) ? report.sampled.get(key).doubleValue() : Double.NaN);
        }
        metrics.gauge("zimedis.operations.sample.age.seconds", this,
            report -> java.time.Duration.between(report.sampledAt, Instant.now()).toSeconds());
    }

    Map<String, Long> current() {
        return db.sql(QUERY).query((rs, row) -> {
            Map<String, Long> result = new LinkedHashMap<>();
            var metadata = rs.getMetaData();
            for (int i = 1; i <= metadata.getColumnCount(); i++) result.put(metadata.getColumnLabel(i), rs.getLong(i));
            return result;
        }).single();
    }

    @Scheduled(fixedDelayString = "${zimedis.operations.sample-ms:30000}")
    public void sample() {
        try {
            sampled = current();
            sampledAt = Instant.now();
        } catch (DataAccessException failure) {
            metrics.counter("zimedis.operations.sample.failures").increment();
        }
    }
}

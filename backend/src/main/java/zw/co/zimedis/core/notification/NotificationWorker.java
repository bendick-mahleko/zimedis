package zw.co.zimedis.core.notification;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import zw.co.zimedis.core.pilot.PilotGate;

@Component
class NotificationWorker {
    private static final int MAX_ATTEMPTS = 5;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final DeliveryTransport transport;
    private final MeterRegistry metrics;
    private final boolean enabled;
    private final String bookingUrl;
    private final PilotGate pilot;

    NotificationWorker(JdbcClient db, TransactionTemplate tx, DeliveryTransport transport, MeterRegistry metrics, PilotGate pilot,
                       @Value("${zimedis.notifications.enabled:false}") boolean enabled,
                       @Value("${zimedis.notifications.booking-url:http://localhost:3000/booking}") String bookingUrl) {
        this.db = db;
        this.tx = tx;
        this.transport = transport;
        this.metrics = metrics;
        this.enabled = enabled;
        this.bookingUrl = bookingUrl;
        this.pilot = pilot;
        var uri = java.net.URI.create(bookingUrl);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
            || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
            && java.util.List.of("localhost", "127.0.0.1").contains(uri.getHost())))) {
            throw new IllegalArgumentException("Configure a trusted HTTPS booking URL");
        }
    }

    @Scheduled(fixedDelayString = "${zimedis.notifications.poll-ms:5000}")
    public void run() {
        if (!enabled) return;
        tx.executeWithoutResult(status -> {
            if (permitted() && (!pilot.enforced() || pilot.lockForChange().messaging())) {
                prepare();
                recoverLeases();
            }
        });
        for (int i = 0; i < 10; i++) {
            Job job = tx.execute(status -> {
                if (!permitted() || (pilot.enforced() && !pilot.lockForChange().messaging())) return null;
                Job candidate = claim();
                if (candidate != null && !pilot.reserveMessage()) {
                    status.setRollbackOnly();
                    return null;
                }
                return candidate;
            });
            if (job == null) return;
            String destination = currentDestination(job);
            var outcome = destination == null ? new DeliveryTransport.Result("SUPPRESSED", null, null)
                : transport.send(job.channel(), job.id(), destination, message(job.template()));
            tx.executeWithoutResult(status -> finish(job, outcome));
        }
    }

    private boolean permitted() {
        return db.sql("SELECT enabled FROM operations_effective_feature_flag WHERE code = 'NOTIFICATION_DELIVERY'")
            .query(Boolean.class).optional().orElse(false);
    }

    private void prepare() {
        db.sql("""
            WITH next_events AS (
                SELECT id, aggregate_id, created_at, payload->>'action' AS action
                FROM outbox_event WHERE event_type = 'APPOINTMENT_NOTIFICATION' AND processed_at IS NULL
                ORDER BY created_at, id LIMIT 100 FOR UPDATE SKIP LOCKED
            ), recipients AS (
                SELECT e.id, e.action, e.aggregate_id, a.patient_id, a.preferred_start, a.status, p.channel
                FROM next_events e JOIN appointment a ON a.id = e.aggregate_id
                JOIN notification_preference p ON p.account_id = a.patient_id AND p.opted_in_at <= e.created_at
                WHERE e.created_at > statement_timestamp() - interval '24 hours'
            ), deliveries AS (
                INSERT INTO notification_delivery(id, outbox_id, appointment_id, account_id, channel, template,
                    reminder_start, dedupe_key, status, due_at)
                SELECT gen_random_uuid(), id, aggregate_id, patient_id, channel, action, NULL,
                    'UPDATE:' || id || ':' || channel, 'QUEUED', statement_timestamp() FROM recipients
                UNION ALL
                SELECT gen_random_uuid(), id, aggregate_id, patient_id, channel, 'REMINDER', preferred_start,
                    'REMINDER:' || aggregate_id || ':' || extract(epoch FROM preferred_start) || ':' || channel,
                    'QUEUED', greatest(statement_timestamp(), preferred_start - interval '24 hours')
                FROM recipients WHERE action IN ('CONFIRMED', 'RESCHEDULE_CONFIRMED') AND status = 'CONFIRMED'
                    AND preferred_start > statement_timestamp() + interval '1 hour'
                ON CONFLICT (dedupe_key) DO NOTHING
            )
            UPDATE outbox_event SET processed_at = statement_timestamp() WHERE id IN (SELECT id FROM next_events)
            """).update();
    }

    private void recoverLeases() {
        db.sql("""
            WITH recovered AS (
                UPDATE notification_delivery SET status = CASE WHEN channel = 'SMS' AND attempts < :max THEN 'QUEUED' ELSE 'REVIEW' END,
                    due_at = statement_timestamp(), lease_id = NULL, lease_until = NULL,
                    failure_code = 'LEASE_EXPIRED', updated_at = statement_timestamp()
                WHERE status = 'SENDING' AND lease_until <= statement_timestamp() RETURNING id, attempts
            )
            INSERT INTO notification_attempt(delivery_id, attempt, outcome)
            SELECT id, attempts, 'LEASE_EXPIRED' FROM recovered
            """).param("max", MAX_ATTEMPTS).update();
    }

    private Job claim() {
        return db.sql("""
            WITH candidate AS (
                SELECT id FROM notification_delivery WHERE status = 'QUEUED' AND due_at <= statement_timestamp()
                ORDER BY due_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
            )
            UPDATE notification_delivery d SET status = 'SENDING', lease_id = gen_random_uuid(),
                lease_until = statement_timestamp() + interval '2 minutes', attempts = attempts + 1,
                updated_at = statement_timestamp()
            FROM candidate c WHERE d.id = c.id
            RETURNING d.id, d.channel, d.template, d.lease_id, d.attempts
            """).query((rs, row) -> new Job(rs.getObject("id", UUID.class), rs.getString("channel"), rs.getString("template"),
                rs.getObject("lease_id", UUID.class), rs.getInt("attempts"))).optional().orElse(null);
    }

    private String currentDestination(Job job) {
        String cohort = pilot.enforced() ? """
              AND EXISTS (SELECT 1 FROM pilot_public_offering v WHERE v.offering_id = a.offering_id AND v.facility_id = a.facility_id)
              AND EXISTS (SELECT 1 FROM pilot_release WHERE phase = 'OPEN' AND messaging_enabled)
            """ : "";
        return db.sql("""
            SELECT p.destination FROM notification_delivery d JOIN appointment a ON a.id = d.appointment_id
            JOIN outbox_event e ON e.id = d.outbox_id
            JOIN booking_account b ON b.id = d.account_id
            JOIN notification_preference p ON p.account_id = d.account_id AND p.channel = d.channel
            WHERE d.id = :id AND d.lease_id = :lease AND p.opted_in_at <= e.created_at
              AND b.suspended_at IS NULL AND b.consent_at <= e.created_at
              AND ((d.reminder_start IS NULL AND e.created_at > statement_timestamp() - interval '24 hours')
                OR (a.status = 'CONFIRMED' AND a.preferred_start = d.reminder_start AND a.preferred_start > statement_timestamp()))
            """ + cohort).param("id", job.id()).param("lease", job.lease()).query(String.class).optional().orElse(null);
    }

    private void finish(Job job, DeliveryTransport.Result outcome) {
        if (outcome.reference() != null) NotificationController.lockReference(db, outcome.reference());
        String status = "QUEUED".equals(outcome.status()) && job.attempts() >= MAX_ATTEMPTS ? "REVIEW" : outcome.status();
        int changed = db.sql("""
            UPDATE notification_delivery d SET status = CASE
                    WHEN :status = 'ACCEPTED' AND d.channel = 'SMS'
                    THEN coalesce((SELECT i.outcome FROM notification_inbox i WHERE i.provider_reference = :reference
                        ORDER BY CASE WHEN outcome = 'DELIVERED' THEN 0 ELSE 1 END, received_at DESC LIMIT 1), :status)
                    ELSE :status END,
                provider_reference = :reference, failure_code = :failure,
                lease_id = NULL, lease_until = NULL, updated_at = statement_timestamp(),
                due_at = CASE WHEN :status = 'QUEUED' THEN statement_timestamp() + make_interval(secs => :delay) ELSE due_at END
            WHERE d.id = :id AND d.lease_id = :lease
            """).param("status", status).param("reference", outcome.reference()).param("failure", outcome.failure())
            .param("delay", 10 * Math.pow(2, Math.min(job.attempts(), MAX_ATTEMPTS) - 1))
            .param("id", job.id()).param("lease", job.lease()).update();
        if (changed > 0) {
            db.sql("INSERT INTO notification_attempt(delivery_id, attempt, outcome) VALUES (:id,:attempt,:outcome)")
                .param("id", job.id()).param("attempt", job.attempts())
                .param("outcome", outcome.failure() == null ? status : outcome.failure()).update();
            metrics.counter("zimedis.notifications.attempts", "channel", job.channel(), "outcome", status).increment();
        }
    }

    private String message(String template) {
        return ("REMINDER".equals(template) ? "ZIMEDIS booking reminder. Check your appointment details: "
            : "There is an update in your ZIMEDIS booking portal: ") + bookingUrl;
    }

    private record Job(UUID id, String channel, String template, UUID lease, int attempts) {}
}

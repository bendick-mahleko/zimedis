package zw.co.zimedis.core.pilot;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class PilotLearningReport {
    static final String LOCAL_DAY = "(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date";
    private final JdbcClient db;

    PilotLearningReport(JdbcClient db) {
        this.db = db;
    }

    LocalDate today() {
        return db.sql("SELECT " + LOCAL_DAY).query(LocalDate.class).single();
    }

    Period period(LocalDate start, LocalDate end) {
        LocalDate today = today();
        LocalDate selectedEnd = end == null ? today : end;
        LocalDate selectedStart = start == null ? selectedEnd.minusDays(13) : start;
        long days = ChronoUnit.DAYS.between(selectedStart, selectedEnd) + 1;
        if (days < 1 || days > 90 || selectedEnd.isAfter(today) || selectedStart.isBefore(today.minusDays(89))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a period within the past 90 days");
        }
        return new Period(selectedStart, selectedEnd, selectedStart.minusDays(days), days);
    }

    Map<String, Number> metrics(Period period) {
        return db.sql("""
            WITH times AS (
                SELECT greatest(coalesce(first_opened_at,'infinity'),cast(:start AS timestamp) AT TIME ZONE 'Africa/Harare') AS start_at,
                    (cast(:end AS date)+1)::timestamp AT TIME ZONE 'Africa/Harare' AS end_at,
                    greatest(coalesce(first_opened_at,'infinity'),cast(:prior AS timestamp) AT TIME ZONE 'Africa/Harare') AS prior_at
                FROM pilot_release
            ), bookings AS (
                SELECT a.id, a.patient_id, a.created_at FROM appointment a, times t
                WHERE a.created_at >= t.start_at AND a.created_at < t.end_at
            ), outcomes AS (
                SELECT a.id, first_response, first_confirmation, last_status, a.created_at
                FROM bookings a CROSS JOIN times t
                LEFT JOIN LATERAL (
                    SELECT min(occurred_at) FILTER(WHERE action IN ('ALTERNATIVE_OFFERED','DECLINED','CONFIRMED')) AS first_response,
                        min(occurred_at) FILTER(WHERE action='CONFIRMED') AS first_confirmation,
                        (array_agg(status ORDER BY id DESC))[1] AS last_status
                    FROM appointment_event e WHERE e.appointment_id=a.id AND e.occurred_at<t.end_at
                ) events ON true
            ), prior_patients AS (
                SELECT DISTINCT patient_id FROM appointment a, times t
                WHERE a.created_at >= t.prior_at AND a.created_at < cast(:start AS timestamp) AT TIME ZONE 'Africa/Harare'
            ), listings AS (SELECT * FROM pilot_eligible_offering),
            searches AS (SELECT * FROM pilot_search_observation WHERE local_day BETWEEN :start AND :end),
            observed AS (SELECT * FROM pilot_daily_observation WHERE local_day BETWEEN :start AND :end)
            SELECT
                (SELECT count(*) FROM listings) AS eligible_listings,
                (SELECT count(*) FROM listings WHERE registration_checked_at <= statement_timestamp()
                    AND ((registration_checked_at AT TIME ZONE 'UTC')+interval '1 month') AT TIME ZONE 'UTC' > statement_timestamp()) AS current_registration_checks,
                (SELECT count(*) FROM listings l WHERE NOT EXISTS (SELECT 1 FROM public_discovery_price p WHERE p.offering_id=l.offering_id)) AS listings_without_price,
                (SELECT count(*) FROM listings l WHERE NOT EXISTS (SELECT 1 FROM public_discovery_aid a WHERE a.offering_id=l.offering_id)) AS listings_without_aid,
                (SELECT count(*) FROM listings WHERE location IS NULL) AS listings_without_coordinates,
                (SELECT count(*) FROM searches) AS measured_searches,
                (SELECT count(*) FROM searches WHERE cardinality(shown_offerings)=0) AS empty_searches,
                (SELECT count(*) FROM searches WHERE profile_opened) AS searches_opening_profile,
                (SELECT count(*) FROM bookings) AS booking_requests,
                (SELECT count(*) FROM outcomes WHERE first_confirmation IS NOT NULL) AS confirmed_requests,
                (SELECT count(*) FROM outcomes WHERE first_response IS NOT NULL) AS responded_requests,
                (SELECT round(avg(extract(epoch FROM first_response-created_at)/60),1) FROM outcomes) AS average_provider_response_minutes,
                (SELECT count(*) FROM outcomes WHERE last_status='CANCELLED') AS cancellations,
                (SELECT count(*) FROM outcomes WHERE last_status='NO_SHOW') AS no_shows,
                (SELECT count(*) FROM outcomes WHERE last_status='COMPLETED') AS completed,
                (SELECT count(*) FROM prior_patients) AS prior_period_patients,
                (SELECT count(*) FROM prior_patients p WHERE EXISTS (SELECT 1 FROM bookings b WHERE b.patient_id=p.patient_id)) AS returning_patients,
                (SELECT sum(support_contacts) FROM observed) AS support_contacts,
                (SELECT sum(support_minutes) FROM observed) AS support_minutes,
                (SELECT sum(uptime_up) FROM observed WHERE uptime_samples>0) AS uptime_up_samples,
                (SELECT sum(uptime_samples) FROM observed WHERE uptime_samples>0) AS uptime_total_samples,
                (SELECT count(*) FROM observed WHERE uptime_samples>0) AS uptime_observed_days,
                (SELECT count(*) FROM observed) AS support_observed_days
            """).param("start", period.start()).param("end", period.end()).param("prior", period.prior())
            .query((rs, row) -> {
                Map<String, Number> values = new LinkedHashMap<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    values.put(rs.getMetaData().getColumnLabel(i), (Number) rs.getObject(i));
                }
                return values;
            }).single();
    }

    List<Map<String, Object>> feedback(Period period) {
        return db.sql("""
            SELECT audience, topic, experience, count(*) AS responses FROM pilot_feedback
            WHERE local_day BETWEEN :start AND :end GROUP BY audience,topic,experience
            ORDER BY audience,topic,experience
            """).param("start", period.start()).param("end", period.end()).query().listOfRows();
    }

    record Period(LocalDate start, LocalDate end, LocalDate prior, long days) {}
}

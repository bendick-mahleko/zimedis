package zw.co.zimedis.core.discovery;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import zw.co.zimedis.core.pilot.PilotGate;

@Repository
class DiscoveryRepository {
    private static final String POINT = "ST_SetSRID(ST_MakePoint(:longitude, :latitude), 4326)::geography";
    private final JdbcClient jdbc;
    private final PilotGate pilot;

    DiscoveryRepository(JdbcClient jdbc, PilotGate pilot) {
        this.jdbc = jdbc;
        this.pilot = pilot;
    }

    Instant now() {
        return jdbc.sql("SELECT statement_timestamp()").query(java.sql.Timestamp.class).single().toInstant();
    }

    List<Offering> search(DiscoveryController.Search filters, DiscoveryController.Origin origin, Instant now, boolean maps) {
        StringBuilder sql = new StringBuilder(select(origin, maps));
        sql.append(" WHERE true");
        var params = new HashMap<String, Object>();
        if (filters.q != null) {
            sql.append("""
                 AND (d.search_text LIKE :pattern ESCAPE '!'
                      OR (:fuzzy AND d.search_text %> :keyword))
                """);
            String keyword = filters.q.toLowerCase(Locale.ROOT);
            params.put("keyword", keyword);
            params.put("pattern", "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
            params.put("fuzzy", keyword.length() >= 4);
        }
        equal(sql, params, "province_name", "province", filters.province);
        contains(sql, params, "districts", "district", filters.district);
        equal(sql, params, "locality_name", "locality", filters.locality);
        equal(sql, params, "facility_name", "facility", filters.facility);
        equal(sql, params, "practitioner_name", "practitioner", filters.practitioner);
        equal(sql, params, "service_name", "service", filters.service);
        equal(sql, params, "booking_mode", "bookingMode", filters.bookingMode);
        equal(sql, params, "ownership", "ownership", filters.ownership);
        equal(sql, params, "modality", "modality", filters.modality);
        contains(sql, params, "specialties", "specialty", filters.specialty);
        contains(sql, params, "languages", "language", filters.language);
        contains(sql, params, "age_groups", "ageGroup", filters.ageGroup);
        contains(sql, params, "accessibility", "accessibility", filters.accessibility);
        exact(sql, params, "referral_required", "referral", filters.referral);
        exact(sql, params, "outreach", "outreach", filters.outreach);
        exact(sql, params, "facility_id", "facilityId", filters.facilityId);
        exact(sql, params, "practitioner_id", "practitionerId", filters.practitionerId);
        exact(sql, params, "service_id", "serviceId", filters.serviceId);
        if (filters.verified) {
            sql.append("""
                 AND ((d.registration_checked_at AT TIME ZONE 'UTC') + interval '1 month') AT TIME ZONE 'UTC' > :now
                 AND d.registration_checked_at <= :now
                """);
            params.put("now", java.sql.Timestamp.from(now));
        }
        if (filters.aidPlan != null) {
            sql.append("""
                 AND EXISTS (SELECT 1 FROM public_discovery_aid a WHERE a.offering_id = d.offering_id
                   AND a.acceptance IN ('FULL', 'PARTIAL')
                   AND (lower(a.plan_name) = lower(:plan) OR a.plan_id::text = lower(:plan)))
                """);
            params.put("plan", filters.aidPlan);
        }
        if (filters.maxFee != null) {
            sql.append("""
                 AND EXISTS (SELECT 1 FROM public_discovery_price p WHERE p.offering_id = d.offering_id
                   AND p.currency = :currency AND lower(p.fee_type) = lower(:feeType) AND p.amount <= :maxFee)
                """);
            params.put("currency", filters.currency);
            params.put("feeType", filters.feeType);
            params.put("maxFee", filters.maxFee);
        }
        if (filters.radiusKm != null) {
            sql.append(" AND ST_DWithin(d.location, ").append(POINT).append(", :radiusMeters)");
            params.put("radiusMeters", filters.radiusKm * 1000);
        }
        if (filters.after != null) {
            sql.append(" AND d.offering_id > :after");
            params.put("after", filters.after);
        }
        sql.append(" ORDER BY d.offering_id LIMIT :limit");
        params.put("limit", filters.limit + 1);
        return query(sql.toString(), origin).params(params).query(DiscoveryRepository::offering).list();
    }

    List<Offering> offerings(List<UUID> ids, DiscoveryController.Origin origin, boolean maps) {
        return query(select(origin, maps) + " WHERE d.offering_id IN (:ids)", origin)
            .param("ids", ids).query(DiscoveryRepository::offering).list();
    }

    List<Price> prices(List<UUID> ids) {
        return jdbc.sql("""
            SELECT * FROM public_discovery_price WHERE offering_id IN (:ids)
            ORDER BY currency, fee_type
            """).param("ids", ids).query((rs, row) -> new Price(
            rs.getObject("offering_id", UUID.class), rs.getBigDecimal("amount"), rs.getString("currency").strip(),
            rs.getString("fee_type"), rs.getString("price_kind"), rs.getObject("valid_from", LocalDate.class),
            instant(rs, "verified_at"), rs.getString("source_name"))).list();
    }

    List<Aid> aid(List<UUID> ids) {
        return jdbc.sql("""
            SELECT * FROM public_discovery_aid WHERE offering_id IN (:ids)
            ORDER BY society_name, plan_name, plan_id
            """).param("ids", ids).query((rs, row) -> new Aid(
            rs.getObject("offering_id", UUID.class), rs.getObject("plan_id", UUID.class), rs.getString("plan_name"),
            rs.getString("society_name"), rs.getString("acceptance"), rs.getObject("direct_billing", Boolean.class),
            instant(rs, "verified_at"), rs.getString("source_name"))).list();
    }

    BigDecimal priceBound(String version, UUID service, String currency, String feeType) {
        return jdbc.sql("""
            SELECT upper_amount FROM public_comparison_price_bound
            WHERE policy_version = :version AND service_id = :service AND currency = :currency AND fee_type = :feeType
            """).param("version", version).param("service", service).param("currency", currency)
            .param("feeType", feeType).query(BigDecimal.class).optional().orElse(null);
    }

    private String select(DiscoveryController.Origin origin, boolean maps) {
        String distance = origin == null ? "NULL::double precision" : "ST_Distance(d.location, " + POINT + ") / 1000";
        String coordinates = maps ? "ST_Y(d.location::geometry) AS latitude, ST_X(d.location::geometry) AS longitude, "
            : "NULL::double precision AS latitude, NULL::double precision AS longitude, ";
        return "SELECT d.*, " + coordinates + distance + " AS distance_km FROM " + pilot.directoryView() + " d";
    }

    private JdbcClient.StatementSpec query(String sql, DiscoveryController.Origin origin) {
        var statement = jdbc.sql(sql);
        if (origin != null) statement.param("latitude", origin.latitude()).param("longitude", origin.longitude());
        return statement;
    }

    private static void equal(StringBuilder sql, Map<String, Object> params,
                              String column, String name, String value) {
        if (value == null) return;
        sql.append(" AND lower(d.").append(column).append(") = lower(:").append(name).append(")");
        params.put(name, value);
    }

    private static void contains(StringBuilder sql, Map<String, Object> params,
                                 String column, String name, String value) {
        if (value == null) return;
        sql.append(" AND EXISTS (SELECT 1 FROM unnest(d.").append(column)
            .append(") AS v(label) WHERE lower(v.label) = lower(:").append(name).append("))");
        params.put(name, value);
    }

    private static void exact(StringBuilder sql, Map<String, Object> params,
                              String column, String name, Object value) {
        if (value == null) return;
        sql.append(" AND d.").append(column).append(" = :").append(name);
        params.put(name, value);
    }

    private static Offering offering(ResultSet rs, int row) throws SQLException {
        return new Offering(rs.getObject("offering_id", UUID.class), rs.getObject("service_id", UUID.class),
            rs.getObject("facility_id", UUID.class), rs.getObject("practitioner_id", UUID.class),
            rs.getString("facility_name"), rs.getString("practitioner_name"), rs.getString("service_name"),
            strings(rs, "specialties"), rs.getString("province_name"), strings(rs, "districts"),
            rs.getString("locality_name"), rs.getString("address"), rs.getString("public_contact"),
            rs.getString("ownership"), strings(rs, "languages"), strings(rs, "age_groups"),
            strings(rs, "accessibility"), rs.getString("modality"), rs.getObject("referral_required", Boolean.class),
            rs.getObject("outreach", Boolean.class), rs.getString("booking_mode"),
            rs.getObject("latitude", Double.class), rs.getObject("longitude", Double.class),
            rs.getObject("distance_km", Double.class), instant(rs, "registration_checked_at"),
            instant(rs, "published_at"), rs.getString("source_name"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static List<String> strings(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        try {
            return Arrays.stream((String[]) array.getArray()).filter(Objects::nonNull).toList();
        } finally {
            array.free();
        }
    }

    record Offering(UUID id, UUID serviceId, UUID facilityId, UUID practitionerId, String facilityName,
                    String practitionerName, String serviceName, List<String> specialties, String province,
                    List<String> districts, String locality, String address, String publicContact, String ownership,
                    List<String> languages, List<String> ageGroups, List<String> accessibility, String modality,
                    Boolean referralRequired, Boolean outreach, String bookingMode, Double latitude, Double longitude,
                    Double distanceKm, Instant registrationCheckedAt, Instant publishedAt, String sourceName) {}

    record Price(UUID offeringId, BigDecimal amount, String currency, String feeType, String priceKind,
                 LocalDate validFrom, Instant verifiedAt, String sourceName) {}

    record Aid(UUID offeringId, UUID planId, String planName, String societyName, String acceptance,
               Boolean directBilling, Instant verifiedAt, String sourceName) {}
}

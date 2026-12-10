package zw.co.zimedis.core.discovery;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;

import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import zw.co.zimedis.core.directory.DirectoryPolicy;
import zw.co.zimedis.core.directory.DirectoryPolicy.DataKind;
import zw.co.zimedis.core.directory.DirectoryPolicy.Freshness;
import zw.co.zimedis.core.pilot.PilotGate;
import zw.co.zimedis.core.pilot.PilotDiscoveryMetrics;

@RestController
@RequestMapping("/api/v1")
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class DiscoveryController {
    private final DiscoveryRepository database;
    private final PilotGate pilot;
    private final MeterRegistry metrics;
    private final PilotDiscoveryMetrics learning;

    DiscoveryController(DiscoveryRepository database, PilotGate pilot, MeterRegistry metrics, PilotDiscoveryMetrics learning) {
        this.database = database;
        this.pilot = pilot;
        this.metrics = metrics;
        this.learning = learning;
    }

    @GetMapping("/search")
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Page search(@RequestParam Map<String, String> parameters) {
        Search filters = new Search(parameters);
        boolean maps = pilot.status().maps();
        if (!maps && filters.radiusKm != null) throw invalid("Distance filters are unavailable");
        Instant now = database.now();
        List<DiscoveryRepository.Offering> rows = database.search(filters, maps ? filters.origin : null, now, maps);
        boolean hasNext = rows.size() > filters.limit;
        List<DiscoveryRepository.Offering> page = rows.subList(0, Math.min(rows.size(), filters.limit));
        UUID journey = null;
        if ("true".equals(parameters.get("measure"))) {
            try {
                journey = learning.impression(page.stream().map(DiscoveryRepository.Offering::id).toList());
            } catch (DataAccessException ex) {
                metrics.counter("zimedis.pilot.measurement.failures").increment();
            }
        }
        var result = new Page(details(page, now), hasNext ? cursor(page.getLast().id()) : null, now, journey);
        metrics.counter("zimedis.discovery.search", "result", page.isEmpty() ? "empty" : "matched").increment();
        return result;
    }

    @GetMapping("/service-offerings/{id}")
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Listing profile(@PathVariable UUID id, @RequestParam(required = false) UUID journey) {
        var rows = database.offerings(List.of(id), null, pilot.status().maps());
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND, "Listing unavailable");
        try {
            learning.profileOpened(journey, id);
        } catch (DataAccessException ex) {
            metrics.counter("zimedis.pilot.measurement.failures").increment();
        }
        return details(rows, database.now()).getFirst();
    }

    @PostMapping("/comparisons")
    public Comparison compare(@RequestBody CompareRequest request) {
        List<UUID> ids = request.offeringIds();
        if (ids == null || ids.size() < 2 || ids.size() > 4 || ids.stream().anyMatch(Objects::isNull)
                || ids.stream().distinct().count() != ids.size()) {
            throw invalid("Select two to four distinct offerings");
        }
        String currency = currency(request.currency());
        String feeType = feeType(request.feeType());
        String aidPlan = label(request.aidPlan(), "aid plan");
        Origin origin = Origin.of(request.latitude(), request.longitude());
        Weights weights = request.weights() == null ? Weights.DEFAULT : request.weights();
        if (!weights.valid()) throw invalid("The five weights must be integers from 0 to 100 and sum to 100");
        boolean maps = pilot.status().maps();
        var rows = database.offerings(ids, maps ? origin : null, maps);
        if (rows.size() != ids.size()) throw new ResponseStatusException(NOT_FOUND, "A selected listing is unavailable");
        UUID service = rows.getFirst().serviceId();
        if (rows.stream().anyMatch(row -> !service.equals(row.serviceId()))) {
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY, "Select offerings for the same service");
        }
        Instant now = database.now();
        String version = learning.rankingVersion();
        BigDecimal priceBound = database.priceBound(version, service, currency, feeType);
        List<Ranked> results = new ArrayList<>();
        for (Listing listing : details(rows, now)) {
            if (request.verified() && listing.registrationFreshness() != Freshness.CURRENT) {
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY, "A registration check is no longer current");
            }
            var price = listing.prices().stream().filter(p -> p.price().currency().equals(currency)
                && p.price().feeType().equalsIgnoreCase(feeType)).findFirst().orElse(null);
            List<AidDetail> aid = aidPlan == null ? List.of() : listing.aid().stream()
                .filter(p -> p.aid().planName().equalsIgnoreCase(aidPlan)
                    || p.aid().planId().toString().equalsIgnoreCase(aidPlan)).toList();
            var score = RankingPolicy.score(listing, price, priceBound, aid, weights);
            results.add(new Ranked(listing, price, aid, score));
        }
        results.sort(Comparator.comparingDouble((Ranked r) -> r.score().total()).reversed()
            .thenComparing(Comparator.comparingInt((Ranked r) -> r.score().known()).reversed())
            .thenComparing(r -> r.listing().offering().id()));
        return new Comparison(version, currency, feeType, priceBound, weights, results, now);
    }

    private List<Listing> details(List<DiscoveryRepository.Offering> rows, Instant now) {
        if (rows.isEmpty()) return List.of();
        List<UUID> ids = rows.stream().map(DiscoveryRepository.Offering::id).toList();
        var prices = database.prices(ids).stream().collect(Collectors.groupingBy(DiscoveryRepository.Price::offeringId));
        var aid = database.aid(ids).stream().collect(Collectors.groupingBy(DiscoveryRepository.Aid::offeringId));
        return rows.stream().map(row -> new Listing(row,
            DirectoryPolicy.freshness(DataKind.REGISTRATION, row.registrationCheckedAt(), now),
            prices.getOrDefault(row.id(), List.of()).stream()
                .map(p -> new PriceDetail(p, DirectoryPolicy.freshness(DataKind.PRICE, p.verifiedAt(), now))).toList(),
            aid.getOrDefault(row.id(), List.of()).stream()
                .map(a -> new AidDetail(a, DirectoryPolicy.freshness(DataKind.AID, a.verifiedAt(), now))).toList())).toList();
    }

    static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(BAD_REQUEST, message);
    }

    private static String label(String value, String name) {
        if (value == null || value.isBlank()) return null;
        if (value.length() > 120 || value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("Invalid " + name);
        }
        return value.strip();
    }

    private static String currency(String value) {
        String code = value == null || value.isBlank() ? "USD" : value.strip().toUpperCase(Locale.ROOT);
        if (!List.of("USD", "ZWG").contains(code)) throw invalid("Use USD or ZWG for currency");
        return code;
    }

    private static String feeType(String value) {
        String type = value == null || value.isBlank() ? "INITIAL" : value.strip().toUpperCase(Locale.ROOT);
        if (!type.matches("[A-Z][A-Z0-9_]{0,39}")) throw invalid("Invalid fee type");
        return type;
    }

    static String cursor(UUID id) {
        byte[] bytes = ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
            .putLong(id.getLeastSignificantBits()).array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static UUID cursorId(String token) {
        if (!token.matches("[A-Za-z0-9_-]{22}")) throw invalid("Invalid page cursor");
        ByteBuffer bytes = ByteBuffer.wrap(Base64.getUrlDecoder().decode(token));
        return new UUID(bytes.getLong(), bytes.getLong());
    }

    record Origin(double latitude, double longitude) {
        static Origin of(Double latitude, Double longitude) {
            if (latitude == null && longitude == null) return null;
            if (latitude == null || longitude == null || !Double.isFinite(latitude) || !Double.isFinite(longitude)
                || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
                throw invalid("Provide a latitude from -90 to 90 and a longitude from -180 to 180");
            }
            return new Origin(latitude, longitude);
        }
    }

    static final class Search {
        final String q, province, district, locality, facility, practitioner, service, specialty, aidPlan,
            currency, feeType, bookingMode, ownership, language, ageGroup, accessibility, modality;
        final UUID facilityId, practitionerId, serviceId, after;
        final BigDecimal maxFee;
        final Boolean referral, outreach;
        final boolean verified;
        final Origin origin;
        final Double radiusKm;
        final int limit;

        Search(Map<String, String> values) {
            q = label(values.get("q"), "search term");
            province = label(values.get("province"), "province");
            district = label(values.get("district"), "district");
            locality = label(values.get("locality"), "locality");
            facility = label(values.get("facility"), "facility");
            practitioner = label(values.get("practitioner"), "practitioner");
            service = label(values.get("service"), "service");
            specialty = label(values.get("specialty"), "specialty");
            aidPlan = label(values.get("aidPlan"), "aid plan");
            currency = currency(values.get("currency"));
            feeType = feeType(values.get("feeType"));
            bookingMode = label(values.get("bookingMode"), "booking mode");
            ownership = label(values.get("ownership"), "ownership");
            language = label(values.get("language"), "language");
            ageGroup = label(values.get("ageGroup"), "age group");
            accessibility = label(values.get("accessibility"), "accessibility");
            modality = label(values.get("modality"), "modality");
            referral = bool(values, "referral");
            outreach = bool(values, "outreach");
            verified = Boolean.TRUE.equals(bool(values, "verified"));
            facilityId = parse(values, "facilityId", UUID::fromString);
            practitionerId = parse(values, "practitionerId", UUID::fromString);
            serviceId = parse(values, "serviceId", UUID::fromString);
            after = parse(values, "after", DiscoveryController::cursorId);
            maxFee = parse(values, "maxFee", v -> {
                if (!v.matches("[0-9]{1,15}(\\.[0-9]{1,4})?")) throw invalid("Invalid maximum fee");
                return new BigDecimal(v);
            });
            origin = Origin.of(parse(values, "latitude", Double::valueOf), parse(values, "longitude", Double::valueOf));
            radiusKm = parse(values, "radiusKm", Double::valueOf);
            if (radiusKm != null && (origin == null || !Double.isFinite(radiusKm) || radiusKm <= 0 || radiusKm > 500)) {
                throw invalid("Provide coordinates and a radius greater than zero and at most 500 km");
            }
            Integer requestedLimit = parse(values, "limit", Integer::valueOf);
            limit = requestedLimit == null ? 20 : requestedLimit;
            if (limit < 1 || limit > 50) throw invalid("Limit must be between 1 and 50");
        }

        private static Boolean bool(Map<String, String> values, String name) {
            return parse(values, name, value -> switch (value) {
                case "true" -> true;
                case "false" -> false;
                default -> throw invalid("Invalid " + name);
            });
        }

        private static <T> T parse(Map<String, String> values, String name, Function<String, T> parse) {
            String value = label(values.get(name), name);
            if (value == null) return null;
            try {
                return parse.apply(value);
            } catch (IllegalArgumentException ex) {
                throw invalid("Invalid " + name);
            }
        }
    }

    record Weights(int availability, int price, int distance, int aid, int accessibility) {
        static final Weights DEFAULT = new Weights(30, 25, 20, 15, 10);

        boolean valid() {
            var values = List.of(availability, price, distance, aid, accessibility);
            return values.stream().allMatch(v -> v >= 0 && v <= 100)
                && values.stream().mapToInt(Integer::intValue).sum() == 100;
        }
    }

    record CompareRequest(List<UUID> offeringIds, String currency, String feeType, String aidPlan,
                          Double latitude, Double longitude, boolean verified, Weights weights) {}
    record Listing(DiscoveryRepository.Offering offering, Freshness registrationFreshness,
                   List<PriceDetail> prices, List<AidDetail> aid) {}
    record PriceDetail(DiscoveryRepository.Price price, Freshness freshness) {}
    record AidDetail(DiscoveryRepository.Aid aid, Freshness freshness) {}
    record Page(List<Listing> results, String next, Instant retrievedAt, UUID journey) {}
    record Ranked(Listing listing, PriceDetail comparisonPrice, List<AidDetail> selectedAid, RankingPolicy.Score score) {}
    record Comparison(String policyVersion, String currency, String feeType, BigDecimal priceUpperBound,
                      Weights weights, List<Ranked> results, Instant retrievedAt) {}
}

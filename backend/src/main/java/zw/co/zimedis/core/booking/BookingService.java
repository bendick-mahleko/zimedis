package zw.co.zimedis.core.booking;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static zw.co.zimedis.core.booking.BookingController.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import zw.co.zimedis.core.pilot.PilotGate;

@Service
@Transactional
class BookingService {
    private static final String CONSENT_VERSION = "1.0";
    private static final int PAGE_SIZE = 25;
    private static final Duration HOLD_TIME = Duration.ofMinutes(15);
    private static final Duration MAX_REQUEST_TIME = Duration.ofDays(7);
    private final JdbcClient db;
    private final boolean liveEnabled;
    private final PilotGate pilot;

    BookingService(JdbcClient db, PilotGate pilot, @Value("${zimedis.booking.live-enabled:false}") boolean liveEnabled) {
        this.db = db;
        this.pilot = pilot;
        this.liveEnabled = liveEnabled;
    }

    Account account(Actor actor) {
        return lookupAccount(actor.subject(), false);
    }

    Account register(Actor actor) {
        db.sql("INSERT INTO booking_account(id, subject) VALUES (:id, :subject) ON CONFLICT (subject) DO NOTHING")
            .param("id", UUID.randomUUID()).param("subject", actor.subject()).update();
        return account(actor);
    }

    Account consent(Actor actor, Consent consent) {
        if (!CONSENT_VERSION.equals(consent.version()) || consent.accepted() == null) {
            throw bad("Use the current booking consent version");
        }
        Account account = requireAccount(actor, false);
        int changed = db.sql("""
            UPDATE booking_account SET consent_version=:version,consent_at=:at
            WHERE id=:id AND (NOT :accepted OR processing_restricted_at IS NULL)
            """).param("accepted",consent.accepted())
            .param("version", consent.accepted() ? CONSENT_VERSION : null)
            .param("at", consent.accepted() ? time(now()) : null).param("id", account.id()).update();
        if (changed!=1) throw conflict("Booking consent is unavailable while processing is restricted");
        audit(actor, "BOOKING_CONSENT", account.id(), consent.accepted() ? "ACCEPTED:" + CONSENT_VERSION : "WITHDRAWN");
        return account(actor);
    }

    List<Delegation> delegations(Actor actor) {
        return db.sql("""
            SELECT * FROM booking_delegation WHERE patient_id = :id OR caregiver_id = :id
            ORDER BY granted_at DESC
            """).param("id", requireAccount(actor, false).id()).query((rs, row) -> new Delegation(
            id(rs, "patient_id"), id(rs, "caregiver_id"), instant(rs, "expires_at"), instant(rs, "revoked_at"))).list();
    }

    void grant(Actor actor, Grant grant) {
        Account account = requireAccount(actor, true);
        requireConsent(account);
        Instant now = now();
        if (grant.caregiverId() == null || account.id().equals(grant.caregiverId())
            || grant.expiresAt() == null || !grant.expiresAt().isAfter(now)
            || grant.expiresAt().isAfter(now.plus(Duration.ofDays(90)))) {
            throw bad("Choose a caregiver account and an expiry within 90 days");
        }
        if (db.sql("SELECT id FROM booking_account WHERE id = :id").param("id", grant.caregiverId())
            .query(UUID.class).optional().isEmpty()) throw missing();
        db.sql("""
            INSERT INTO booking_delegation(patient_id, caregiver_id, scope, granted_at, expires_at)
            VALUES (:patient, :caregiver, 'APPOINTMENT_REQUEST', :now, :expiry)
            ON CONFLICT (patient_id, caregiver_id) DO UPDATE SET granted_at = excluded.granted_at,
                expires_at = excluded.expires_at, revoked_at = NULL
            """).param("patient", account.id()).param("caregiver", grant.caregiverId())
            .param("now", time(now)).param("expiry", time(grant.expiresAt())).update();
        audit(actor, "BOOKING_DELEGATION", grant.caregiverId(), "GRANTED");
    }

    void revoke(Actor actor, UUID caregiver) {
        UUID patient = requireAccount(actor, false).id();
        int changed = db.sql("""
            UPDATE booking_delegation SET revoked_at = clock_timestamp()
            WHERE patient_id = :patient AND caregiver_id = :caregiver AND revoked_at IS NULL
            """).param("patient", patient).param("caregiver", caregiver).update();
        if (changed > 0) audit(actor, "BOOKING_DELEGATION", caregiver, "REVOKED");
    }

    Offer offer(UUID id) {
        return target(id).offer();
    }

    List<Slot> slots(UUID id) {
        requireLive(target(id));
        return db.sql("""
            SELECT s.* FROM booking_slot s WHERE s.offering_id = :offering AND s.starts_at > statement_timestamp()
              AND (SELECT count(*) FROM appointment a WHERE
                   (a.slot_id = s.id AND (a.status = 'CONFIRMED' OR
                       (a.status = 'PENDING' AND a.hold_until > statement_timestamp())))
                   OR (a.replacement_slot_id = s.id AND a.replacement_until > statement_timestamp())) < s.capacity
            ORDER BY starts_at LIMIT 100
            """).param("offering", id).query(BookingService::slot).list();
    }

    Slot createSlot(Actor actor, UUID id, NewSlot slot) {
        Target target = target(id);
        requireProvider(actor, target.tenant());
        requireLive(target);
        Instant now = now();
        Instant start = future(slot.startsAt(), now);
        Instant end = future(slot.endsAt(), start);
        if (slot.capacity() < 1 || slot.capacity() > 100 || end.isAfter(start.plus(Duration.ofHours(24)))) {
            throw bad("Invalid capacity or duration");
        }
        UUID key = UUID.randomUUID();
        try {
            db.sql("""
                INSERT INTO booking_slot(id, offering_id, starts_at, ends_at, capacity)
                VALUES (:id, :offering, :start, :end, :capacity)
                """).param("id", key).param("offering", id).param("start", time(start))
                .param("end", time(end)).param("capacity", slot.capacity()).update();
        } catch (DataIntegrityViolationException ex) {
            throw conflict("This slot overlaps an existing schedule");
        }
        audit(actor, "BOOKING_SLOT", key, "CREATED");
        return new Slot(key, id, start, end, slot.capacity());
    }

    Appointment request(Actor actor, UUID key, Request request) {
        Account requester = requireAccount(actor, true);
        requireConsent(requester);
        UUID patient = request.patientId() == null ? requester.id() : request.patientId();
        if (!patient.equals(requester.id())) requireDelegation(patient, requester.id(), true);
        if (request.offeringId() == null || request.policyVersion() == null
            || (request.slotId() == null) == (request.preferredStart() == null)) {
            throw bad("Supply an offering, policy version and either a preferred time or slot");
        }
        UUID newId = UUID.randomUUID();
        Instant preferred = request.preferredStart() == null ? null : request.preferredStart().truncatedTo(ChronoUnit.MICROS);
        String hash = fingerprint(patient, request.offeringId(), request.policyVersion(), preferred, request.slotId());
        int inserted = db.sql("""
            INSERT INTO appointment_request_key(requester_id, request_key, request_hash, appointment_id)
            VALUES (:requester, :key, :hash, :id) ON CONFLICT DO NOTHING
            """).param("requester", requester.id()).param("key", key).param("hash", hash).param("id", newId).update();
        if (inserted == 0) {
            return db.sql("""
                SELECT a.* FROM appointment_request_key k JOIN appointment a ON a.id = k.appointment_id
                WHERE k.requester_id = :requester AND k.request_key = :key AND k.request_hash = :hash
                """).param("requester", requester.id()).param("key", key).param("hash", hash)
                .query(BookingService::appointment).optional()
                .orElseThrow(() -> conflict("This request key is already associated with a different appointment"));
        }
        if (pilot.enforced() && !pilot.lockForChange().booking()) throw conflict("Pilot booking is currently unavailable");
        Target target = target(request.offeringId());
        if (!target.offer().requestable()) throw conflict("This offering cannot currently accept bookings");
        if (!Objects.equals(target.offer().policyVersion(), request.policyVersion())) {
            throw conflict("The provider policy changed. Review it before requesting again");
        }
        Instant now = now();
        Instant hold = null;
        if ("LIVE".equals(target.offer().mode())) {
            requireLive(target);
            Slot slot = availableSlot(target.offer().id(), request.slotId());
            now = now();
            preferred = future(slot.startsAt(), now);
            hold = earlier(preferred, now.plus(HOLD_TIME));
        } else {
            if (request.slotId() != null) throw bad("Enter a preferred time for request booking");
            preferred = future(preferred, now);
        }
        Instant expiry = hold != null ? hold : earlier(preferred, now.plus(MAX_REQUEST_TIME));
        db.sql("""
            INSERT INTO appointment(id, patient_id, requester_id, offering_id, facility_id, tenant_id, facility_name,
                service_name, policy_version, status, preferred_start, expires_at, slot_id, hold_until)
            VALUES (:id, :patient, :requester, :offering, :facility, :tenant, :facilityName, :serviceName,
                :policy, 'PENDING', :start, :expiry, :slot, :hold)
            """).param("id", newId).param("patient", patient).param("requester", requester.id())
            .param("offering", target.offer().id()).param("facility", target.offer().facilityId())
            .param("tenant", target.tenant()).param("facilityName", target.offer().facilityName())
            .param("serviceName", target.offer().serviceName()).param("policy", request.policyVersion())
            .param("start", time(preferred)).param("expiry", time(expiry)).param("slot", request.slotId())
            .param("hold", time(hold)).update();
        event(newId, actor, "REQUESTED", Status.PENDING);
        return get(newId, false);
    }

    Page appointments(Actor actor, UUID after, boolean provider) {
        UUID account = provider ? null : requireAccount(actor, false).id();
        if (provider) {
            requireMfa(actor);
            boolean member = db.sql("""
                SELECT EXISTS (SELECT 1 FROM booking_provider_membership
                    WHERE subject = :subject AND revoked_at IS NULL
                    AND (expires_at IS NULL OR expires_at > statement_timestamp()))
                """).param("subject", actor.subject()).query(Boolean.class).single();
            if (!member) throw new ResponseStatusException(FORBIDDEN, "Active provider membership required");
        }
        String authorized = provider ? """
            EXISTS (SELECT 1 FROM booking_provider_membership m WHERE m.tenant_id = a.tenant_id
                AND m.subject = :subject AND m.revoked_at IS NULL
                AND (m.expires_at IS NULL OR m.expires_at > statement_timestamp()))
            """ : """
            a.patient_id = :account OR (a.requester_id = :account AND EXISTS (
                SELECT 1 FROM booking_delegation d JOIN booking_account patient ON patient.id = d.patient_id
                WHERE d.patient_id = a.patient_id AND d.caregiver_id = :account AND d.revoked_at IS NULL
                AND d.scope = 'APPOINTMENT_REQUEST' AND d.expires_at > statement_timestamp()
                AND patient.consent_version = :consent AND patient.suspended_at IS NULL))
            """;
        var statement = db.sql("""
            SELECT a.* FROM appointment a WHERE (CAST(:after AS uuid) IS NULL OR a.id > :after) AND (
            """ + authorized + ") ORDER BY a.id LIMIT :limit").param("after", after).param("limit", PAGE_SIZE + 1);
        if (provider) statement.param("subject", actor.subject());
        else statement.param("account", account).param("consent", CONSENT_VERSION);
        List<Appointment> rows = statement.query(BookingService::appointment).list();
        return new Page(rows.subList(0, Math.min(rows.size(), PAGE_SIZE)),
            rows.size() > PAGE_SIZE ? rows.get(PAGE_SIZE - 1).id() : null);
    }

    Detail detail(Actor actor, UUID id, boolean provider) {
        Appointment appointment = get(id, false);
        if (provider) requireProvider(actor, appointment.tenantId());
        else authorizePatient(actor, appointment, false);
        var events = db.sql("SELECT action, status, occurred_at FROM appointment_event WHERE appointment_id = :id ORDER BY id")
            .param("id", id).query((rs, row) -> new Event(rs.getString("action"), Status.valueOf(rs.getString("status")),
                instant(rs, "occurred_at"))).list();
        String terms = db.sql("SELECT terms FROM booking_policy WHERE facility_id = :facility AND version = :version")
            .param("facility", appointment.facilityId()).param("version", appointment.policyVersion())
            .query(String.class).single();
        return new Detail(appointment, events, terms, appointment.serviceName(), appointment.facilityName());
    }

    Appointment patientAction(Actor actor, UUID id, Command command) {
        Appointment a = get(id, true);
        Account account = authorizePatient(actor, a, true);
        requireVersion(a, command);
        Instant now = now();
        return switch (command.action()) {
            case "CANCEL" -> {
                cancellable(a, now);
                yield save(a, actor, "CANCELLED_BY_PATIENT", Status.CANCELLED, a.preferredStart(), null, a.slotId(), null, null, null);
            }
            case "ACCEPT_ALTERNATIVE" -> {
                pending(a, now);
                requireConsent(account);
                if (a.alternativeStart() == null || a.slotId() != null) throw conflict("No active alternative");
                Instant start = future(a.alternativeStart(), now);
                yield save(a, actor, "ALTERNATIVE_ACCEPTED", Status.PENDING, start, null, null, null, null, null);
            }
            case "REQUEST_RESCHEDULE" -> {
                reschedulable(a, now);
                if (a.alternativeStart() != null) throw conflict("A reschedule request is already pending");
                requireConsent(account);
                ensureActive(a);
                if (a.slotId() != null) {
                    if (!liveActive()) throw conflict("Live scheduling is disabled");
                    if (a.slotId().equals(command.slotId())) throw bad("Choose a different slot");
                    Slot replacement = availableSlot(a.offeringId(), command.slotId());
                    now = now();
                    Instant start = future(replacement.startsAt(), now);
                    Instant hold = earlier(earlier(start, a.preferredStart()), now.plus(HOLD_TIME));
                    if (!hold.isAfter(now)) throw conflict("The original appointment has already started");
                    yield save(a, actor, "RESCHEDULE_REQUESTED", Status.CONFIRMED, a.preferredStart(), start,
                        a.slotId(), null, replacement.id(), hold);
                }
                Instant start = future(command.start(), now);
                if (start.equals(a.preferredStart())) throw bad("Choose a different time");
                yield save(a, actor, "RESCHEDULE_REQUESTED", Status.CONFIRMED, a.preferredStart(), start, null, null, null, null);
            }
            default -> throw bad("Unknown patient action");
        };
    }

    Appointment providerAction(Actor actor, UUID id, Command command) {
        Appointment a = get(id, true);
        requireProvider(actor, a.tenantId());
        requireVersion(a, command);
        Instant now = now();
        return switch (command.action()) {
            case "CONFIRM" -> {
                pending(a, now);
                if (a.alternativeStart() != null) throw conflict("The patient must respond to the alternative first");
                ensureActive(a);
                if (a.slotId() != null) {
                    lockSlot(a.offeringId(), a.slotId());
                    pending(a, now());
                    if (!liveActive() || a.holdUntil() == null || !a.holdUntil().isAfter(now())) {
                        throw conflict("The slot is no longer held");
                    }
                }
                yield save(a, actor, "CONFIRMED", Status.CONFIRMED, a.preferredStart(), null, a.slotId(), null, null, null);
            }
            case "DECLINE" -> {
                pending(a, now);
                yield save(a, actor, "DECLINED", Status.DECLINED, a.preferredStart(), null, a.slotId(), null, null, null);
            }
            case "OFFER_ALTERNATIVE" -> {
                pending(a, now);
                if (a.slotId() != null) throw conflict("Decline the held slot and ask the patient to select another");
                ensureActive(a);
                Instant alternative = future(command.start(), now);
                yield save(a, actor, "ALTERNATIVE_OFFERED", Status.PENDING, a.preferredStart(), alternative, null, null, null, null);
            }
            case "CANCEL" -> {
                cancellable(a, now);
                yield save(a, actor, "CANCELLED_BY_PROVIDER", Status.CANCELLED, a.preferredStart(), null, a.slotId(), null, null, null);
            }
            case "COMPLETE", "NO_SHOW" -> {
                if (a.status() != Status.CONFIRMED || a.preferredStart().isAfter(now)) {
                    throw conflict("This action requires a confirmed appointment that has started");
                }
                Status status = "COMPLETE".equals(command.action()) ? Status.COMPLETED : Status.NO_SHOW;
                yield save(a, actor, status.name(), status, a.preferredStart(), null, a.slotId(), null, null, null);
            }
            case "CONFIRM_RESCHEDULE", "DECLINE_RESCHEDULE" -> {
                reschedulable(a, now);
                if (a.alternativeStart() == null) throw conflict("No active reschedule request");
                boolean confirm = "CONFIRM_RESCHEDULE".equals(command.action());
                if (confirm) {
                    ensureActive(a);
                    future(a.alternativeStart(), now);
                    if (a.slotId() != null) {
                        if (!liveActive() || a.replacementSlotId() == null) throw conflict("Live scheduling is unavailable");
                        lockSlot(a.offeringId(), a.replacementSlotId());
                        Instant confirmedAt = now();
                        reschedulable(a, confirmedAt);
                        if (!a.replacementUntil().isAfter(confirmedAt)) throw conflict("The replacement slot is no longer held");
                    }
                }
                yield save(a, actor, confirm ? "RESCHEDULE_CONFIRMED" : "RESCHEDULE_DECLINED", Status.CONFIRMED,
                    confirm ? a.alternativeStart() : a.preferredStart(), null,
                    confirm && a.slotId() != null ? a.replacementSlotId() : a.slotId(), null, null, null);
            }
            default -> throw bad("Unknown provider action");
        };
    }

    @Scheduled(fixedDelayString = "${zimedis.booking.sweep-delay-ms:60000}")
    public void expire() {
        expireBatch(false);
        expireBatch(true);
    }

    private void expireBatch(boolean replacement) {
        // The same instant is used for picking and updating all rows in a sweep.
        String condition = replacement ? "replacement_until <= statement_timestamp()"
            : "status = 'PENDING' AND expires_at <= statement_timestamp()";
        String change = replacement ? "replacement_slot_id = NULL, replacement_until = NULL"
            : "status = 'EXPIRED', hold_until = NULL";
        db.sql("""
            WITH candidates AS (SELECT id FROM appointment WHERE %s ORDER BY id LIMIT 200 FOR UPDATE SKIP LOCKED),
                 updated AS (UPDATE appointment a SET %s, alternative_start = NULL, version = version + 1
                             FROM candidates c WHERE a.id = c.id RETURNING a.id, a.status)
            INSERT INTO appointment_event(appointment_id, action, status)
            SELECT id, :action, status FROM updated
            """.formatted(condition, change)).param("action", replacement ? "RESCHEDULE_HOLD_EXPIRED" : "EXPIRED").update();
    }

    private Account authorizePatient(Actor actor, Appointment appointment, boolean lock) {
        Account account = requireAccount(actor, lock);
        if (!appointment.patientId().equals(account.id())) {
            if (!appointment.requesterId().equals(account.id())) throw missing();
            requireDelegation(appointment.patientId(), account.id(), lock);
        }
        return account;
    }

    private void requireDelegation(UUID patient, UUID caregiver, boolean lock) {
        var query = db.sql("""
            SELECT d.patient_id FROM booking_delegation d JOIN booking_account a ON a.id = d.patient_id
            WHERE d.patient_id = :patient AND d.caregiver_id = :caregiver AND d.scope = 'APPOINTMENT_REQUEST'
              AND d.revoked_at IS NULL AND d.expires_at > clock_timestamp() AND a.consent_version = :consent
              AND a.suspended_at IS NULL
            """ + (lock ? " FOR SHARE OF d, a" : ""));
        query.param("patient", patient).param("caregiver", caregiver).param("consent", CONSENT_VERSION)
            .query(UUID.class).optional().orElseThrow(BookingService::missing);
    }

    private void requireProvider(Actor actor, UUID tenant) {
        requireMfa(actor);
        db.sql("""
            SELECT tenant_id FROM booking_provider_membership WHERE subject = :subject AND tenant_id = :tenant
              AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at > clock_timestamp()) FOR SHARE
            """).param("subject", actor.subject()).param("tenant", tenant).query(UUID.class).optional()
            .orElseThrow(BookingService::missing);
    }

    private static void requireMfa(Actor actor) {
        if (!actor.mfa()) throw new ResponseStatusException(FORBIDDEN, "Provider access requires MFA");
    }

    private Account requireAccount(Actor actor, boolean lock) {
        Account account = lookupAccount(actor.subject(), lock);
        if (account.id() == null) throw new ResponseStatusException(FORBIDDEN, "Set up your booking account");
        return account;
    }

    private Account lookupAccount(String subject, boolean lock) {
        return db.sql("SELECT * FROM booking_account WHERE subject = :subject" + (lock ? " FOR SHARE" : ""))
            .param("subject", subject).query((rs, row) -> {
                if (rs.getTimestamp("suspended_at") != null) {
                    throw new ResponseStatusException(FORBIDDEN, "Booking account unavailable");
                }
                return new Account(id(rs, "id"), rs.getString("consent_version"), instant(rs, "consent_at"), CONSENT_VERSION);
            }).optional()
            .orElseGet(() -> new Account(null, null, null, CONSENT_VERSION));
    }

    private static void requireConsent(Account account) {
        if (!CONSENT_VERSION.equals(account.consentVersion())) {
            throw new ResponseStatusException(FORBIDDEN, "Current booking consent is required");
        }
    }

    private Target target(UUID id) {
        boolean live = liveActive();
        boolean booking = pilot.status().booking();
        return db.sql("""
            SELECT d.offering_id, d.facility_id, d.service_name, d.facility_name, d.booking_mode,
                   f.tenant_id, p.version, p.terms
            FROM %s d JOIN facility f ON f.id = d.facility_id
            LEFT JOIN LATERAL (
                SELECT version, terms FROM booking_policy WHERE facility_id = f.id AND published_at <= statement_timestamp()
                ORDER BY version DESC LIMIT 1
            ) p ON true
            WHERE d.offering_id = :id
            """.formatted(pilot.directoryView())).param("id", id).query((rs, row) -> {
                String mode = rs.getString("booking_mode");
                Integer policy = rs.getObject("version", Integer.class);
                boolean requestable = policy != null && booking
                    && ("REQUEST".equals(mode) || (live && "LIVE".equals(mode)));
                return new Target(new Offer(id, id(rs, "facility_id"), rs.getString("service_name"),
                    rs.getString("facility_name"), mode, requestable, policy, rs.getString("terms")), id(rs, "tenant_id"));
            }).optional().orElseThrow(BookingService::missing);
    }

    private void requireLive(Target target) {
        if (!"LIVE".equals(target.offer().mode()) || !target.offer().requestable()) {
            throw conflict("Live scheduling is unavailable");
        }
    }

    private boolean liveActive() {
        return !pilot.enforced() && liveEnabled && db.sql("SELECT enabled FROM operations_effective_feature_flag WHERE code = 'LIVE_BOOKING'")
            .query(Boolean.class).optional().orElse(false);
    }

    private void ensureActive(Appointment a) {
        if (pilot.enforced() && !pilot.lockForChange().booking()) throw conflict("Pilot booking is currently unavailable");
        Target target = target(a.offeringId());
        if (!target.offer().requestable() || !a.tenantId().equals(target.tenant())
            || !a.facilityId().equals(target.offer().facilityId())) throw conflict("The offering is no longer available for booking");
    }

    private Slot availableSlot(UUID offering, UUID id) {
        Slot slot = lockSlot(offering, id);
        long occupied = db.sql("""
            SELECT count(*) FROM appointment WHERE (slot_id = :id AND (status = 'CONFIRMED'
                OR (status = 'PENDING' AND hold_until > clock_timestamp())))
                OR (replacement_slot_id = :id AND replacement_until > clock_timestamp())
            """).param("id", id).query(Long.class).single();
        if (occupied >= slot.capacity()) throw conflict("This slot is full");
        return slot;
    }

    private Slot lockSlot(UUID offering, UUID id) {
        if (id == null) throw bad("Select a published slot");
        return db.sql("SELECT * FROM booking_slot WHERE id = :id AND offering_id = :offering FOR UPDATE")
            .param("id", id).param("offering", offering).query(BookingService::slot).optional().orElseThrow(BookingService::missing);
    }

    private Appointment get(UUID id, boolean lock) {
        return db.sql("SELECT * FROM appointment WHERE id = :id" + (lock ? " FOR UPDATE" : "")).param("id", id)
            .query(BookingService::appointment).optional().orElseThrow(BookingService::missing);
    }

    private Appointment save(Appointment a, Actor actor, String action, Status status, Instant preferred,
                             Instant alternative, UUID slot, Instant hold, UUID replacement, Instant replacementUntil) {
        db.sql("""
            UPDATE appointment SET status = :status, preferred_start = :preferred, alternative_start = :alternative,
                slot_id = :slot, hold_until = :hold, replacement_slot_id = :replacement,
                replacement_until = :replacementUntil, version = version + 1 WHERE id = :id
            """).param("status", status.name()).param("preferred", time(preferred)).param("alternative", time(alternative))
            .param("slot", slot).param("hold", time(hold)).param("replacement", replacement)
            .param("replacementUntil", time(replacementUntil)).param("id", a.id()).update();
        event(a.id(), actor, action, status);
        return get(a.id(), false);
    }

    private void event(UUID id, Actor actor, String action, Status status) {
        db.sql("INSERT INTO appointment_event(appointment_id, actor_subject, action, status) VALUES (:id,:actor,:action,:status)")
            .param("id", id).param("actor", actor.subject()).param("action", action).param("status", status.name()).update();
    }

    private void audit(Actor actor, String action, UUID reference, String outcome) {
        db.sql("""
            INSERT INTO audit_event(id, actor_reference, action, resource_type, resource_reference, outcome, correlation_id)
            VALUES (:id, :actor, :action, 'BOOKING', :reference, :outcome, :correlation)
            """).param("id", UUID.randomUUID()).param("actor", actor.subject()).param("action", action)
            .param("reference", reference.toString()).param("outcome", outcome)
            .param("correlation", UUID.randomUUID()).update();
    }

    private static Appointment appointment(ResultSet rs, int row) throws SQLException {
        return new Appointment(id(rs, "id"), id(rs, "patient_id"), id(rs, "requester_id"), id(rs, "offering_id"),
            id(rs, "facility_id"), id(rs, "tenant_id"), rs.getString("facility_name"), rs.getString("service_name"),
            rs.getInt("policy_version"), Status.valueOf(rs.getString("status")), instant(rs, "preferred_start"),
            instant(rs, "alternative_start"), instant(rs, "expires_at"), id(rs, "slot_id"), instant(rs, "hold_until"),
            id(rs, "replacement_slot_id"), instant(rs, "replacement_until"), rs.getLong("version"), instant(rs, "created_at"));
    }

    private static Slot slot(ResultSet rs, int row) throws SQLException {
        return new Slot(id(rs, "id"), id(rs, "offering_id"), instant(rs, "starts_at"), instant(rs, "ends_at"), rs.getInt("capacity"));
    }

    private Instant now() {
        return db.sql("SELECT clock_timestamp()").query(Timestamp.class).single().toInstant();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp time = rs.getTimestamp(column);
        return time == null ? null : time.toInstant();
    }

    private static Timestamp time(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static UUID id(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    private static Instant earlier(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static Instant future(Instant value, Instant now) {
        if (value == null || !value.isAfter(now) || value.isAfter(now.plus(Duration.ofDays(365)))) {
            throw bad("Choose a future time within one year");
        }
        return value.truncatedTo(ChronoUnit.MICROS);
    }

    private static String fingerprint(Object... values) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(java.util.Arrays.toString(values).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void requireVersion(Appointment a, Command command) {
        if (command.action() == null || command.version() == null) throw bad("Action and version are required");
        if (a.version() != command.version()) throw conflict("The appointment changed. Reload before retrying");
    }

    private static void pending(Appointment a, Instant now) {
        if (a.status() != Status.PENDING || !a.expiresAt().isAfter(now) || !a.preferredStart().isAfter(now)) {
            throw conflict("This appointment is no longer pending");
        }
    }

    private static void reschedulable(Appointment a, Instant now) {
        if (a.status() != Status.CONFIRMED || !a.preferredStart().isAfter(now)) {
            throw conflict("Only a future confirmed appointment can be rescheduled");
        }
    }

    private static void cancellable(Appointment a, Instant now) {
        if (a.status() == Status.PENDING) pending(a, now);
        else reschedulable(a, now);
    }

    private static ResponseStatusException missing() { return new ResponseStatusException(NOT_FOUND, "Booking resource unavailable"); }
    private static ResponseStatusException bad(String reason) { return new ResponseStatusException(BAD_REQUEST, reason); }
    private static ResponseStatusException conflict(String reason) { return new ResponseStatusException(CONFLICT, reason); }

    private record Target(Offer offer, UUID tenant) {}
}

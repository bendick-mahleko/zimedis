package zw.co.zimedis.core.booking;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/booking")
class BookingController {
    private final BookingService booking;

    BookingController(BookingService booking) {
        this.booking = booking;
    }

    @GetMapping("/account")
    Account account(@AuthenticationPrincipal Jwt jwt) {
        return booking.account(actor(jwt));
    }

    @PostMapping("/account")
    Account register(@AuthenticationPrincipal Jwt jwt) {
        return booking.register(actor(jwt));
    }

    @PostMapping("/consent")
    Account consent(@AuthenticationPrincipal Jwt jwt, @RequestBody Consent body) {
        return booking.consent(actor(jwt), body);
    }

    @GetMapping("/delegations")
    List<Delegation> delegations(@AuthenticationPrincipal Jwt jwt) {
        return booking.delegations(actor(jwt));
    }

    @PostMapping("/delegations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void grant(@AuthenticationPrincipal Jwt jwt, @RequestBody Grant body) {
        booking.grant(actor(jwt), body);
    }

    @PostMapping("/delegations/{caregiverId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID caregiverId) {
        booking.revoke(actor(jwt), caregiverId);
    }

    @GetMapping("/offerings/{id}")
    Offer offer(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        actor(jwt);
        return booking.offer(id);
    }

    @GetMapping("/offerings/{id}/slots")
    List<Slot> slots(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        actor(jwt);
        return booking.slots(id);
    }

    @PostMapping("/offerings/{id}/slots")
    Slot createSlot(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody NewSlot body) {
        return booking.createSlot(actor(jwt), id, body);
    }

    @PostMapping("/appointments")
    Appointment request(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") UUID key,
                        @RequestBody Request body) {
        return booking.request(actor(jwt), key, body);
    }

    @GetMapping("/appointments")
    Page appointments(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) UUID after) {
        return booking.appointments(actor(jwt), after, false);
    }

    @GetMapping("/provider/appointments")
    Page providerQueue(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) UUID after) {
        return booking.appointments(actor(jwt), after, true);
    }

    @GetMapping("/appointments/{id}")
    Detail detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                  @RequestParam(defaultValue = "false") boolean provider) {
        return booking.detail(actor(jwt), id, provider);
    }

    @PostMapping("/appointments/{id}/patient-action")
    Appointment patientAction(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody Command body) {
        return booking.patientAction(actor(jwt), id, body);
    }

    @PostMapping("/appointments/{id}/provider-action")
    Appointment providerAction(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody Command body) {
        return booking.providerAction(actor(jwt), id, body);
    }

    private static Actor actor(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null || jwt.getSubject().isBlank()
            || jwt.getAudience() == null || !jwt.getAudience().contains("zimedis-booking")
            || !Boolean.TRUE.equals(jwt.getClaims().get("email_verified"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Verified booking identity required");
        }
        return new Actor(jwt.getSubject(), "2".equals(jwt.getClaimAsString("acr")));
    }

    record Actor(String subject, boolean mfa) {}
    record Account(UUID id, String consentVersion, Instant consentAt, String requiredConsentVersion) {}
    record Consent(String version, Boolean accepted) {}
    record Grant(UUID caregiverId, Instant expiresAt) {}
    record Delegation(UUID patientId, UUID caregiverId, Instant expiresAt, Instant revokedAt) {}
    record Offer(UUID id, UUID facilityId, String serviceName, String facilityName, String mode, boolean requestable,
                 Integer policyVersion, String terms) {}
    record Slot(UUID id, UUID offeringId, Instant startsAt, Instant endsAt, int capacity) {}
    record NewSlot(Instant startsAt, Instant endsAt, int capacity) {}
    record Request(UUID offeringId, UUID patientId, Instant preferredStart, UUID slotId, Integer policyVersion) {}
    record Command(String action, Long version, Instant start, UUID slotId) {}
    enum Status { PENDING, CONFIRMED, DECLINED, EXPIRED, CANCELLED, COMPLETED, NO_SHOW }
    record Appointment(UUID id, UUID patientId, @JsonIgnore UUID requesterId, UUID offeringId, UUID facilityId,
                       @JsonIgnore UUID tenantId, String facilityName, String serviceName, int policyVersion,
                       Status status, Instant preferredStart, Instant alternativeStart,
                       Instant expiresAt, UUID slotId, Instant holdUntil, UUID replacementSlotId,
                       Instant replacementUntil, long version, Instant createdAt) {}
    record Event(String action, Status status, Instant occurredAt) {}
    record Detail(Appointment appointment, List<Event> history, String terms, String serviceName, String facilityName) {}
    record Page(List<Appointment> appointments, UUID next) {}
}

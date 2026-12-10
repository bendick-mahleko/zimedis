package zw.co.zimedis.core.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.internet.InternetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/notifications")
@Transactional
class NotificationController {
    private final JdbcClient db;
    private final DeliveryTransport transport;
    private final ObjectMapper json;
    private final String secret;

    NotificationController(JdbcClient db, DeliveryTransport transport, ObjectMapper json,
                           @Value("${zimedis.notifications.sms-receipt-secret:}") String secret) {
        this.db = db;
        this.transport = transport;
        this.json = json;
        this.secret = secret;
        if (!secret.isBlank() && secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("The SMS receipt signing secret must be at least 32 bytes");
        }
    }

    @GetMapping("/preferences")
    public List<Preference> preferences(@AuthenticationPrincipal Jwt jwt) {
        var identity = VerifiedIdentity.from(jwt);
        Account account = account(identity);
        var opted = db.sql("SELECT channel FROM notification_preference WHERE account_id = :id AND opted_in_at IS NOT NULL")
            .param("id", account.id()).query(String.class).list();
        return List.of(
            new Preference("EMAIL", opted.contains("EMAIL"), transport.available("EMAIL") && verifiedEmail(identity.email())),
            new Preference("SMS", opted.contains("SMS"), transport.available("SMS") && verifiedPhone(identity.phone())));
    }

    @PostMapping("/preferences")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void preference(@AuthenticationPrincipal Jwt jwt, @RequestBody Change change) {
        VerifiedIdentity identity = VerifiedIdentity.from(jwt);
        Account account = account(identity);
        if (!"EMAIL".equals(change.channel()) && !"SMS".equals(change.channel()) || change.enabled() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose email or SMS and an opt-in value");
        }
        String contact = null;
        if (change.enabled()) {
            if (!account.active() || !transport.available(change.channel())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This notification channel is unavailable");
            }
            contact = "EMAIL".equals(change.channel()) ? identity.email() : identity.phone();
            if ("EMAIL".equals(change.channel()) ? !verifiedEmail(contact) : !verifiedPhone(contact)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A verified contact is required");
            }
        }
        db.sql("""
            INSERT INTO notification_preference(account_id, channel, destination, opted_in_at)
            VALUES (:account, :channel, :destination, CASE WHEN cast(:destination AS text) IS NOT NULL THEN clock_timestamp() END)
            ON CONFLICT (account_id, channel) DO UPDATE SET destination = excluded.destination,
                opted_in_at = CASE WHEN notification_preference.destination = excluded.destination
                    THEN notification_preference.opted_in_at ELSE excluded.opted_in_at END,
                updated_at = clock_timestamp()
            """).param("account", account.id()).param("channel", change.channel()).param("destination", contact).update();
        db.sql("""
            INSERT INTO audit_event(id, actor_reference, action, resource_type, resource_reference, outcome, correlation_id)
            VALUES (gen_random_uuid(), :actor, 'NOTIFICATION_PREFERENCE', 'BOOKING_ACCOUNT', :id, :outcome, gen_random_uuid())
            """).param("actor", identity.subject()).param("id", account.id().toString())
            .param("outcome", change.channel() + (change.enabled() ? ":OPT_IN" : ":OPT_OUT")).update();
    }

    @PostMapping("/sms-receipts")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void receipt(@RequestHeader("X-Zimedis-Timestamp") String timestamp,
                        @RequestHeader("X-Zimedis-Signature") String signature, @RequestBody byte[] body) {
        if (!authentic(timestamp, signature, body)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid receipt signature");
        }
        Receipt event;
        try {
            event = json.readValue(body, Receipt.class);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid receipt");
        }
        if (event == null || !DeliveryTransport.validReference(event.eventId()) || !DeliveryTransport.validReference(event.reference())
            || (!"DELIVERED".equals(event.outcome()) && !"FAILED".equals(event.outcome()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid receipt");
        }
        lockReference(db, event.reference());
        int added = db.sql("""
            INSERT INTO notification_inbox(event_id, provider_reference, outcome) VALUES (:id,:reference,:outcome)
            ON CONFLICT (event_id) DO NOTHING
            """).param("id", event.eventId()).param("reference", event.reference()).param("outcome", event.outcome()).update();
        if (added > 0) db.sql("""
            UPDATE notification_delivery SET status = :outcome,
                failure_code = CASE WHEN :outcome = 'FAILED' THEN 'PROVIDER_DELIVERY_FAILED' END, updated_at = clock_timestamp()
            WHERE channel = 'SMS' AND provider_reference = :reference AND status IN ('ACCEPTED','FAILED')
                AND (failure_code IS DISTINCT FROM 'REVIEW_CLOSED' OR :outcome = 'DELIVERED')
            """).param("reference", event.reference()).param("outcome", event.outcome()).update();
    }

    static void lockReference(JdbcClient db, String reference) {
        db.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(:reference, 0))")
            .param("reference", reference).query(Integer.class).single();
    }

    private Account account(VerifiedIdentity identity) {
        return db.sql("SELECT id, suspended_at, consent_version FROM booking_account WHERE subject = :subject FOR SHARE")
            .param("subject", identity.subject()).query((rs, row) -> new Account(rs.getObject("id", UUID.class),
                rs.getTimestamp("suspended_at") == null && rs.getString("consent_version") != null)).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Booking account required"));
    }

    private boolean authentic(String timestamp, String signature, byte[] body) {
        if (secret.isBlank() || body.length > 4096 || !timestamp.matches("[0-9]{1,12}") || !signature.matches("[0-9a-f]{64}")) return false;
        if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > 300) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature));
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static boolean verifiedEmail(String value) {
        if (value == null || value.length() > 254 || value.codePoints().anyMatch(Character::isISOControl)) return false;
        try {
            var address = new InternetAddress(value, true);
            address.validate();
            return !address.isGroup() && value.equals(address.getAddress());
        } catch (jakarta.mail.internet.AddressException ex) {
            return false;
        }
    }

    private static boolean verifiedPhone(String value) {
        return value != null && value.matches("\\+[1-9][0-9]{7,14}");
    }

    record Preference(String channel, boolean enabled, boolean available) {}
    record Change(String channel, Boolean enabled) {}
    record Receipt(String eventId, String reference, String outcome) {}
    private record Account(UUID id, boolean active) {}
}

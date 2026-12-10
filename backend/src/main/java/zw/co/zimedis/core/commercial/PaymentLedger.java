package zw.co.zimedis.core.commercial;

import static zw.co.zimedis.core.commercial.CommercialAccess.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import zw.co.zimedis.core.security.VerifiedIdentity;

@Service
@Transactional
class PaymentLedger {
    private final CommercialAccess access;
    private final JdbcClient db;

    PaymentLedger(CommercialAccess access) { this.access = access; this.db = access.db; }

    public List<Map<String,Object>> payable(VerifiedIdentity actor) {
        access.require(Capability.PAYMENTS);
        UUID payer = access.patient(actor);
        return db.sql("""
            SELECT a.id AS appointment_id,a.service_name,a.facility_name,p.id AS price_id,p.amount,trim(p.currency) AS currency,p.fee_type
            FROM appointment a JOIN pilot_public_offering live ON live.offering_id=a.offering_id AND live.facility_id=a.facility_id
            JOIN public_discovery_price p ON p.offering_id=a.offering_id
            JOIN booking_account patient ON patient.id=a.patient_id
            WHERE a.status='CONFIRMED' AND p.price_kind='FIXED' AND p.amount>0 AND p.currency IN ('USD','ZWG')
                AND p.verified_at<=statement_timestamp() AND p.verified_at>statement_timestamp()-interval '1 month'
                AND (a.patient_id=:payer OR (a.requester_id=:payer AND patient.suspended_at IS NULL AND patient.consent_at IS NOT NULL
                    AND EXISTS (SELECT 1 FROM booking_delegation d WHERE d.patient_id=a.patient_id AND d.caregiver_id=:payer
                        AND d.scope='APPOINTMENT_REQUEST' AND d.revoked_at IS NULL AND d.expires_at>statement_timestamp())))
            ORDER BY a.created_at DESC,p.fee_type,p.currency LIMIT 100
            """).param("payer", payer).query().listOfRows();
    }

    public Intent prepare(VerifiedIdentity actor, UUID appointment, UUID price) {
        access.require(Capability.PAYMENTS);
        if (appointment==null || price==null) throw bad("Select an appointment and price");
        UUID payer = access.patient(actor);
        var booking = db.sql("SELECT patient_id,requester_id,offering_id,facility_id,status FROM appointment WHERE id=:id FOR UPDATE")
            .param("id", appointment).query((rs,row) -> new Booking(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),
                rs.getObject(3,UUID.class),rs.getObject(4,UUID.class),rs.getString(5))).optional().orElseThrow(CommercialAccess::missing);
        if (!payer.equals(booking.patient())) {
            if (!payer.equals(booking.requester())) throw missing();
            db.sql("""
                SELECT d.patient_id FROM booking_delegation d JOIN booking_account a ON a.id=d.patient_id
                WHERE d.patient_id=:patient AND d.caregiver_id=:payer AND d.scope='APPOINTMENT_REQUEST'
                    AND d.revoked_at IS NULL AND d.expires_at>clock_timestamp() AND a.suspended_at IS NULL AND a.consent_at IS NOT NULL
                FOR SHARE OF d,a
                """).param("patient", booking.patient()).param("payer", payer).query(UUID.class).optional().orElseThrow(CommercialAccess::missing);
        }
        if (!booking.status().equals("CONFIRMED") || !access.offering(booking.offering()).facility().equals(booking.facility())) {
            throw conflict("Only a confirmed eligible appointment can be paid");
        }
        var existing = db.sql("SELECT * FROM commercial_payment WHERE appointment_id=:appt AND status NOT IN ('REFUNDED','EXPIRED') FOR UPDATE")
            .param("appt", appointment).query((rs,row) -> intent(rs)).optional();
        if (existing.isPresent()) {
            Intent current = existing.get();
            if (!payer.equals(current.payer()) || !price.equals(current.price())
                || !List.of("CREATED","CHECKOUT").contains(current.status())) throw conflict("This appointment already has a payment");
            return current;
        }
        UUID id = UUID.randomUUID();
        int created = db.sql("""
            INSERT INTO commercial_payment(id,appointment_id,payer_id,price_id,amount,currency,status)
            SELECT :id,:appt,:payer,id,amount,currency,'CREATED' FROM public_discovery_price
            WHERE id=:price AND offering_id=:offering AND price_kind='FIXED' AND amount>0 AND currency IN ('USD','ZWG')
                AND verified_at<=statement_timestamp() AND verified_at>statement_timestamp()-interval '1 month'
            """).param("id", id).param("appt", appointment).param("payer", payer).param("price", price)
            .param("offering", booking.offering()).update();
        if (created!=1) throw conflict("The fixed price is no longer available");
        return byId(id, false);
    }

    public Receipt installCheckout(UUID id, PaymentGateway.Checkout checkout) {
        var intent = byId(id, true);
        if (intent.status().equals("CREATED")) {
            db.sql("""
                UPDATE commercial_payment SET status='CHECKOUT',provider_reference=:reference,checkout_url=:url,updated_at=clock_timestamp()
                WHERE id=:id
                """).param("id", id).param("reference", checkout.reference()).param("url", checkout.url()).update();
        } else if (!checkout.reference().equals(intent.reference())) {
            throw conflict("Payment integration returned inconsistent checkout references");
        }
        return receipt(byId(id, false));
    }

    public List<Map<String,Object>> receipts(VerifiedIdentity actor) {
        return db.sql("""
            SELECT id,amount,trim(currency) AS currency,status,created_at,updated_at FROM commercial_payment
            WHERE payer_id=:payer ORDER BY created_at DESC LIMIT 100
            """).param("payer", access.payer(actor)).query().listOfRows();
    }

    public List<Map<String,Object>> reconciliation(VerifiedIdentity actor) {
        access.finance(actor);
        return db.sql("""
            SELECT id,amount,trim(currency) AS currency,status,provider_reference,settlement_reference,refund_reference,updated_at
            FROM commercial_payment ORDER BY updated_at DESC LIMIT 100
            """).query().listOfRows();
    }

    public void requestRefund(VerifiedIdentity actor, UUID id) {
        UUID payer = access.payer(actor);
        if (db.sql("""
            UPDATE commercial_payment SET status='REFUND_REQUESTED',updated_at=clock_timestamp()
            WHERE id=:id AND payer_id=:payer AND status='PAID'
            """).param("id", id).param("payer", payer).update()!=1) throw missing();
        access.audit(actor, "PAYMENT_REFUND_REQUESTED", id, "FULL_REFUND_REQUEST");
    }

    public Intent approveRefund(VerifiedIdentity actor, UUID id, String evidence) {
        access.finance(actor);
        var intent = byId(id, true);
        if (!List.of("REFUND_REQUESTED","REFUND_PENDING").contains(intent.status())) throw conflict("A payer-requested refund is required");
        if (intent.status().equals("REFUND_REQUESTED")) {
            db.sql("UPDATE commercial_payment SET status='REFUND_PENDING',updated_at=clock_timestamp() WHERE id=:id")
                .param("id", id).update();
            access.audit(actor, "PAYMENT_REFUND_APPROVED", id, label(evidence,240));
        }
        return byId(id, false);
    }

    public void receive(Event event) {
        if (event==null || event.paymentId()==null || event.outcome()==null) throw bad("Invalid payment event");
        String eventId = SignedCommercialEvent.reference(event.eventId());
        String providerRef = SignedCommercialEvent.reference(event.reference());
        var intent = byId(event.paymentId(), true);
        if (!providerRef.equals(intent.reference()) || amount(event.amount()).compareTo(intent.amount())!=0
            || !currency(event.currency()).equals(intent.currency())) throw conflict("Payment receipt does not match the ledger");
        int added = db.sql("INSERT INTO commercial_payment_inbox(event_id,payment_id,outcome) VALUES (:event,:id,:outcome) ON CONFLICT DO NOTHING")
            .param("event", eventId).param("id", intent.id()).param("outcome", event.outcome()).update();
        if (added==0) {
            if (!db.sql("SELECT EXISTS(SELECT 1 FROM commercial_payment_inbox WHERE event_id=:event AND payment_id=:id AND outcome=:outcome)")
                .param("event",eventId).param("id",intent.id()).param("outcome",event.outcome()).query(Boolean.class).single()) {
                throw conflict("Integration event reference was reused");
            }
            return;
        }
        String next = switch(event.outcome()) {
            case "SETTLED" -> "PAID";
            case "EXPIRED" -> "EXPIRED";
            case "REFUNDED" -> "REFUNDED";
            default -> throw bad("Unknown payment outcome");
        };
        boolean paid = next.equals("PAID");
        boolean refunded = next.equals("REFUNDED");
        String settlement = paid || refunded ? SignedCommercialEvent.reference(event.reconciliationReference()) : null;
        if ((refunded && !intent.status().equals("REFUND_PENDING")) || (!refunded && !intent.status().equals("CHECKOUT"))) {
            throw conflict("Receipt does not match the current payment state");
        }
        db.sql("""
            UPDATE commercial_payment SET status=:next,checkout_url=NULL,updated_at=clock_timestamp(),
                settlement_reference=CASE WHEN :paid THEN :settlement ELSE settlement_reference END,
                refund_reference=CASE WHEN :refunded THEN :settlement ELSE refund_reference END WHERE id=:id
            """).param("next",next).param("paid",paid).param("refunded",refunded).param("settlement",settlement).param("id",intent.id()).update();
    }

    public Receipt receipt(Intent intent) {
        return new Receipt(intent.id(), intent.amount(), intent.currency(), intent.status(),
            intent.status().equals("CHECKOUT") ? intent.url() : null);
    }

    private Intent byId(UUID id, boolean lock) {
        return db.sql("SELECT * FROM commercial_payment WHERE id=:id" + (lock ? " FOR UPDATE" : "")).param("id",id)
            .query((rs,row) -> intent(rs)).optional().orElseThrow(CommercialAccess::missing);
    }

    private static Intent intent(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Intent(rs.getObject("id",UUID.class),rs.getObject("payer_id",UUID.class),rs.getObject("price_id",UUID.class),
            rs.getBigDecimal("amount"),rs.getString("currency").strip(),rs.getString("status"),
            rs.getString("provider_reference"),rs.getString("checkout_url"));
    }

    record Event(String eventId, UUID paymentId, String reference, String outcome, BigDecimal amount, String currency,
                 String reconciliationReference) {}
    record Intent(UUID id, UUID payer, UUID price, BigDecimal amount, String currency, String status, String reference, String url) {}
    record Receipt(UUID id, BigDecimal amount, String currency, String status, String checkoutUrl) {}
    private record Booking(UUID patient, UUID requester, UUID offering, UUID facility, String status) {}
}

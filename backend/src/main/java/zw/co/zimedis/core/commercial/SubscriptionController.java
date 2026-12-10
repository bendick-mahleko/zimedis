package zw.co.zimedis.core.commercial;

import static zw.co.zimedis.core.commercial.CommercialAccess.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/commercial")
@Transactional
class SubscriptionController {
    private final CommercialAccess access;

    SubscriptionController(CommercialAccess access) { this.access = access; }

    @GetMapping("/subscriptions/plans")
    public List<Map<String,Object>> plans() {
        if (!access.active(Capability.SUBSCRIPTIONS)) return List.of();
        return access.db.sql("""
            SELECT p.code, p.name, b.version, b.amount, trim(b.currency) AS currency
            FROM commercial_billing_plan b JOIN operations_plan p ON p.code=b.code WHERE p.active ORDER BY p.name
            """).query().listOfRows();
    }

    @GetMapping("/subscriptions/tenants")
    public List<Map<String,Object>> tenants(@AuthenticationPrincipal Jwt jwt) {
        var actor = VerifiedIdentity.privileged(jwt);
        return access.db.sql("""
            SELECT m.tenant_id, min(f.name) AS label FROM booking_provider_membership m
            JOIN facility f ON f.tenant_id=m.tenant_id
            WHERE m.subject=:actor AND m.revoked_at IS NULL AND (m.expires_at IS NULL OR m.expires_at>statement_timestamp())
            GROUP BY m.tenant_id ORDER BY label LIMIT 100
            """).param("actor", actor.subject()).query().listOfRows();
    }

    @GetMapping("/subscriptions/{tenant}")
    public Billing billing(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tenant) {
        access.provider(VerifiedIdentity.from(jwt), tenant);
        var current = access.db.sql("""
            SELECT i.plan_code FROM commercial_entitlement e JOIN commercial_invoice i ON i.id=e.invoice_id
            WHERE e.tenant_id=:tenant AND e.cancelled_at IS NULL AND e.ends_at>statement_timestamp()
            """).param("tenant", tenant).query(String.class).optional().orElse("FREE");
        var invoices = access.db.sql("""
            SELECT id,plan_code,plan_version,amount,trim(currency) AS currency,status,created_at,settled_at
            FROM commercial_invoice WHERE tenant_id=:tenant ORDER BY created_at DESC,id LIMIT 50
            """).param("tenant", tenant).query().listOfRows();
        return new Billing(current, invoices);
    }

    @PostMapping("/operations/plans/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void configurePlan(@AuthenticationPrincipal Jwt jwt, @PathVariable String code, @RequestBody Plan body) {
        var actor = VerifiedIdentity.from(jwt);
        access.finance(actor);
        String cur = currency(body.currency());
        BigDecimal price = amount(body.amount());
        if (access.db.sql("UPDATE operations_plan SET active=true WHERE code=:code AND code<>'FREE'")
            .param("code", code).update() != 1) throw missing();
        access.db.sql("""
            INSERT INTO commercial_billing_plan(code,version,currency,amount) VALUES (:code,1,:currency,:amount)
            ON CONFLICT (code) DO UPDATE SET version=commercial_billing_plan.version+1,currency=excluded.currency,
                amount=excluded.amount,updated_at=clock_timestamp()
            """).param("code", code).param("currency", cur).param("amount", price).update();
        access.audit(actor, "BILLING_PLAN_CONFIGURED", code, label(body.evidence(),240));
    }

    @PostMapping("/subscriptions/{tenant}/invoice")
    public InvoiceReference requestInvoice(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tenant, @RequestBody Selection body) {
        var actor = VerifiedIdentity.from(jwt);
        access.provider(actor, tenant);
        access.require(Capability.SUBSCRIPTIONS);
        String plan = label(body.planCode(),40);
        if (body.planVersion() == null) throw bad("Select the current plan version");
        var existing = access.db.sql("""
            SELECT id,plan_code,plan_version FROM commercial_invoice WHERE tenant_id=:tenant AND status='OPEN' FOR UPDATE
            """).param("tenant", tenant).query((rs, row) -> new OpenInvoice(rs.getObject(1,UUID.class), rs.getString(2), rs.getInt(3))).optional();
        if (existing.isPresent()) {
            if (existing.get().plan().equals(plan) && body.planVersion().equals(existing.get().version())) {
                return new InvoiceReference(existing.get().id());
            }
            throw conflict("Resolve the current open invoice before changing plans");
        }
        UUID id = UUID.randomUUID();
        int created = access.db.sql("""
            INSERT INTO commercial_invoice(id,tenant_id,plan_code,plan_version,amount,currency,status)
            SELECT :id,:tenant,b.code,b.version,b.amount,b.currency,'OPEN'
            FROM commercial_billing_plan b JOIN operations_plan p ON p.code=b.code
            WHERE b.code=:plan AND b.version=:version AND p.active AND EXISTS (
                SELECT 1 FROM pilot_public_offering d JOIN facility f ON f.id=d.facility_id WHERE f.tenant_id=:tenant)
            ON CONFLICT DO NOTHING
            """).param("id", id).param("tenant", tenant).param("plan", plan).param("version", body.planVersion()).update();
        if (created != 1) throw conflict("Plan or pilot provider approval changed");
        access.audit(actor, "MANUAL_INVOICE_OPENED", id, "OPEN");
        return new InvoiceReference(id);
    }

    @GetMapping("/operations/invoices")
    public List<Map<String,Object>> invoices(@AuthenticationPrincipal Jwt jwt) {
        access.finance(VerifiedIdentity.from(jwt));
        return access.db.sql("""
            SELECT id,tenant_id,plan_code,plan_version,amount,trim(currency) AS currency,status,created_at
            FROM commercial_invoice ORDER BY CASE status WHEN 'OPEN' THEN 0 ELSE 1 END,created_at DESC LIMIT 100
            """).query().listOfRows();
    }

    @PostMapping("/operations/invoices/{id}/settle")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void settle(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody Settlement body) {
        var actor = VerifiedIdentity.from(jwt);
        access.finance(actor);
        access.require(Capability.SUBSCRIPTIONS);
        String reference = SignedCommercialEvent.reference(body.reference());
        UUID tenant = access.db.sql("""
            UPDATE commercial_invoice SET status='PAID',settled_at=clock_timestamp(),settlement_reference=:reference
            WHERE id=:id AND status='OPEN' AND amount=:amount AND currency=:currency
                AND NOT EXISTS (SELECT 1 FROM commercial_invoice WHERE settlement_reference=:reference)
            RETURNING tenant_id
            """).param("id", id).param("reference", reference).param("amount", amount(body.amount()))
            .param("currency", currency(body.currency())).query(UUID.class).optional()
            .orElseThrow(() -> conflict("Invoice is closed or the settlement does not match"));
        access.db.sql("""
            INSERT INTO commercial_entitlement(tenant_id,invoice_id,ends_at) VALUES (:tenant,:id,clock_timestamp()+interval '1 month')
            ON CONFLICT (tenant_id) DO UPDATE SET invoice_id=excluded.invoice_id,
                ends_at=CASE WHEN commercial_entitlement.cancelled_at IS NULL
                    AND (SELECT plan_code FROM commercial_invoice WHERE id=commercial_entitlement.invoice_id)=
                        (SELECT plan_code FROM commercial_invoice WHERE id=excluded.invoice_id)
                    THEN greatest(clock_timestamp(),commercial_entitlement.ends_at)+interval '1 month'
                    ELSE excluded.ends_at END,cancelled_at=NULL
            """).param("tenant", tenant).param("id", id).update();
        access.audit(actor, "MANUAL_INVOICE_SETTLED", id, reference);
    }

    @PostMapping("/subscriptions/{tenant}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tenant) {
        var actor = VerifiedIdentity.from(jwt);
        access.provider(actor, tenant);
        access.db.sql("UPDATE commercial_invoice SET status='VOID' WHERE tenant_id=:tenant AND status='OPEN'")
            .param("tenant", tenant).update();
        access.db.sql("UPDATE commercial_entitlement SET cancelled_at=clock_timestamp() WHERE tenant_id=:tenant AND cancelled_at IS NULL")
            .param("tenant", tenant).update();
        access.audit(actor, "SUBSCRIPTION_CANCELLED", tenant, "FREE_LISTING_RETAINED");
    }

    record Plan(String currency, BigDecimal amount, String evidence) {}
    record Selection(String planCode, Integer planVersion) {}
    record OpenInvoice(UUID id, String plan, int version) {}
    record InvoiceReference(UUID id) {}
    record Settlement(String reference, BigDecimal amount, String currency) {}
    record Billing(String entitlement, List<Map<String,Object>> invoices) {}
}

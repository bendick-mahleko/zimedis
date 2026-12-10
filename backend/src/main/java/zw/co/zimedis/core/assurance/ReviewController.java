package zw.co.zimedis.core.assurance;

import static zw.co.zimedis.core.assurance.AssuranceAccess.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/assurance/operations")
@Transactional
class ReviewController {
    private static final Set<String> TOPICS = Set.of("TELEMEDICINE","EHR","PRESCRIPTIONS","CLAIMS","PHARMACY","TRANSPORT","USSD","VOICE","SADC");
    private final AssuranceAccess access;
    private final ObjectMapper json;

    ReviewController(AssuranceAccess access,ObjectMapper json) {
        this.access = access;
        this.json = json;
    }

    @GetMapping("/commercial-reviews")
    List<Map<String,Object>> commercialReviews(@AuthenticationPrincipal Jwt jwt) {
        access.finance(jwt);
        return access.db.sql("""
            SELECT id,start_on,end_on,metrics,ledger_reference,finding_reference,recorded_at
            FROM assurance_commercial_review ORDER BY recorded_at DESC,id LIMIT 60
            """).query((rs,row) -> {
                Map<String,Object> result = new java.util.LinkedHashMap<>();
                result.put("id",rs.getObject("id",UUID.class));
                result.put("startOn",rs.getObject("start_on",LocalDate.class));
                result.put("endOn",rs.getObject("end_on",LocalDate.class));
                try { result.put("metrics",json.readTree(rs.getString("metrics"))); }
                catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException(ex); }
                result.put("ledgerReference",rs.getString("ledger_reference"));
                result.put("findingReference",rs.getString("finding_reference"));
                return result;
            }).list();
    }

    @GetMapping("/commercial-preview")
    List<Map<String,Object>> commercialPreview(@AuthenticationPrincipal Jwt jwt,@RequestParam LocalDate from,@RequestParam LocalDate to) {
        access.finance(jwt);
        return metrics(from,to);
    }

    @PostMapping("/commercial-reviews")
    Reference recordCommercialReview(@AuthenticationPrincipal Jwt jwt,@RequestBody CommercialReview body) {
        String actor = access.finance(jwt);
        String ledger = reference(body.ledgerReference());
        String finding = reference(body.findingReference());
        String snapshot = json.valueToTree(metrics(body.from(),body.to())).toString();
        UUID id = access.db.sql("""
            INSERT INTO assurance_commercial_review(start_on,end_on,metrics,ledger_reference,finding_reference,recorded_by)
            VALUES(:from,:to,cast(:metrics AS jsonb),:ledger,:finding,:actor) RETURNING id
            """).param("from",body.from()).param("to",body.to()).param("metrics",snapshot)
            .param("ledger",ledger).param("finding",finding).param("actor",actor).query(UUID.class).single();
        access.audit(actor,"COMMERCIAL_REVIEW_RECORDED","ASSURANCE_COMMERCIAL",id,ledger);
        return new Reference(id);
    }

    private List<Map<String,Object>> metrics(LocalDate from,LocalDate to) {
        if (from==null || to==null || to.isBefore(from) || from.plusDays(91).isBefore(to) || !to.isBefore(access.today())) {
            throw bad("Choose up to 92 completed Zimbabwe calendar days");
        }
        return access.db.sql("""
            WITH period AS (
                SELECT cast(:from AS date)::timestamp AT TIME ZONE 'Africa/Harare' AS starts_at,
                    (cast(:to AS date)+1)::timestamp AT TIME ZONE 'Africa/Harare' AS ends_at
            ), invoices AS (
                SELECT currency,count(*) AS invoice_count,sum(amount) AS invoice_total
                FROM commercial_invoice i CROSS JOIN period t WHERE i.status='PAID'
                    AND i.settled_at>=t.starts_at AND i.settled_at<t.ends_at GROUP BY currency
            ), payments AS (
                SELECT p.currency,count(*) FILTER(WHERE e.outcome='SETTLED') AS payment_count,
                    sum(p.amount) FILTER(WHERE e.outcome='SETTLED') AS payment_total,
                    count(*) FILTER(WHERE e.outcome='REFUNDED') AS refund_count,
                    sum(p.amount) FILTER(WHERE e.outcome='REFUNDED') AS refund_total
                FROM commercial_payment_inbox e JOIN commercial_payment p ON p.id=e.payment_id CROSS JOIN period t
                WHERE e.received_at>=t.starts_at AND e.received_at<t.ends_at AND e.outcome IN ('SETTLED','REFUNDED') GROUP BY p.currency
            )
            SELECT c.currency,coalesce(i.invoice_count,0) AS paid_invoices,coalesce(i.invoice_total,0) AS subscription_settlements,
                coalesce(p.payment_count,0) AS settled_payments,coalesce(p.payment_total,0) AS gross_payments,
                coalesce(p.refund_count,0) AS refunded_payments,coalesce(p.refund_total,0) AS refunds
            FROM (VALUES ('USD'),('ZWG')) AS c(currency) LEFT JOIN invoices i ON trim(i.currency)=c.currency
            LEFT JOIN payments p ON trim(p.currency)=c.currency ORDER BY c.currency
            """).param("from",from).param("to",to).query().listOfRows();
    }

    @GetMapping("/roadmap")
    List<Map<String,Object>> roadmap(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt);
        return access.db.sql("""
            SELECT * FROM assurance_roadmap_review ORDER BY CASE WHEN state='PROPOSED' THEN 0 ELSE 1 END,updated_at DESC,id LIMIT 75
            """).query().listOfRows();
    }

    @PostMapping("/roadmap")
    Reference propose(@AuthenticationPrincipal Jwt jwt,@RequestBody Proposal body) {
        String actor = access.operator(jwt);
        if (body.topic()==null || !TOPICS.contains(body.topic())) throw bad("Choose a later roadmap topic");
        UUID id = access.db.sql("""
            INSERT INTO assurance_roadmap_review(topic,discovery_reference,risk_reference,proposed_by)
            VALUES(:topic,:discovery,:risk,:actor) RETURNING id
            """).param("topic",body.topic()).param("discovery",reference(body.discoveryReference()))
            .param("risk",reference(body.riskReference())).param("actor",actor).query(UUID.class).single();
        access.audit(actor,"ROADMAP_PROPOSED","ASSURANCE_ROADMAP",id,body.topic());
        return new Reference(id);
    }

    @PostMapping("/roadmap/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void roadmapDecision(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody RoadmapDecision body) {
        String actor = access.authority(jwt);
        String state = label(body.state(),12);
        if (!Set.of("PLAN","DEFERRED").contains(state)) throw bad("Choose PLAN or DEFERRED");
        String evidence = reference(body.evidence());
        changed(access.db.sql("""
            UPDATE assurance_roadmap_review SET state=:state,decision_reference=:ref,decided_by=:actor,updated_at=clock_timestamp()
            WHERE id=:id AND state='PROPOSED' AND proposed_by<>:actor
            """).param("state",state).param("ref",evidence).param("actor",actor).param("id",id).update());
        access.audit(actor,"ROADMAP_REVIEWED","ASSURANCE_ROADMAP",id,state + ":" + evidence);
    }

    record CommercialReview(LocalDate from,LocalDate to,String ledgerReference,String findingReference) {}
    record Proposal(String topic,String discoveryReference,String riskReference) {}
    record RoadmapDecision(String state,String evidence) {}
}

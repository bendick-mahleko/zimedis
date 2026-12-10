package zw.co.zimedis.core.national;

import static zw.co.zimedis.core.national.NationalAccess.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/national/operations")
@Transactional
class NationalController {
    private final NationalAccess access;
    private final NationalCoverage coverage;

    NationalController(NationalAccess access,NationalCoverage coverage) {
        this.access = access;
        this.coverage = coverage;
    }

    @GetMapping("/provinces")
    List<Map<String,Object>> provinces(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt,false);
        return access.db.sql("""
            SELECT r.code,r.name,r.state,r.province_id,r.minimum_listings,r.minimum_districts,r.verification_owner,r.support_owner,
                r.readiness_reference,r.partner_reference,r.capacity_id,r.recovery_id,c.listings,c.districts,
                n.province_id IS NOT NULL AS public, (SELECT ready FROM national_scale_gate) AS scale_ready
            FROM national_province_rollout r LEFT JOIN national_province_coverage c ON c.province_id=r.province_id
            LEFT JOIN national_public_province n ON n.province_id=r.province_id ORDER BY r.name
            """).query().listOfRows();
    }

    @PostMapping("/provinces/{code}/configure")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void configure(@AuthenticationPrincipal Jwt jwt,@PathVariable String code,@RequestBody Preparation body) {
        String actor = access.authority(jwt);
        var area = lock(code);
        UUID province = body.provinceId()==null ? area.province() : body.provinceId();
        if (province==null || !access.db.sql("""
            SELECT EXISTS(SELECT 1 FROM province p JOIN data_source s ON s.id=p.source_id
                WHERE p.id=:id AND lower(btrim(p.name))=lower(:name) AND p.verified_at
                    BETWEEN statement_timestamp()-interval '1 year' AND statement_timestamp() AND s.approved_at<=statement_timestamp())
            """).param("id",province).param("name",area.name()).query(Boolean.class).single()) throw conflict("Current verified province geography is required");
        if (area.province()!=null && !area.province().equals(province)) throw conflict("Review existing geography before changing the province link");
        String reference = label(body.readinessReference(),240);
        access.db.sql("""
            UPDATE national_province_rollout SET province_id=:province,state='PLANNING',minimum_listings=:listings,
                minimum_districts=:districts,verification_owner=:verification,support_owner=:support,
                readiness_reference=:readiness,partner_reference=:partner,capacity_id=NULL,recovery_id=NULL,updated_at=clock_timestamp()
            WHERE code=:code
            """).param("code",code).param("province",province).param("listings",range(body.minimumListings(),1,1000000))
            .param("districts",range(body.minimumDistricts(),1,1000)).param("verification",label(body.verificationOwner(),120))
            .param("support",label(body.supportOwner(),120)).param("readiness",reference)
            .param("partner",label(body.partnerReference(),240)).update();
        access.audit(actor,"NATIONAL_PROVINCE_CONFIGURED",code,reference);
    }

    @PostMapping("/provinces/{code}/decision")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decide(@AuthenticationPrincipal Jwt jwt,@PathVariable String code,@RequestBody Decision body) {
        String action = label(body.action(),15);
        String actor = action.equals("PAUSE") ? access.staff(jwt,true) : access.authority(jwt);
        var area = lock(code);
        String evidence = label(body.evidence(),240);
        switch(action) {
            case "ENROLL" -> {
                if (!List.of("PLANNING","PAUSED").contains(area.state())) throw conflict("The province is already enrolling or public");
                requireScale();
                if (!access.db.sql("""
                    SELECT EXISTS(SELECT 1 FROM national_province_rollout r JOIN national_verified_province n ON n.id=r.province_id
                        WHERE r.code=:code AND r.readiness_reference IS NOT NULL AND r.partner_reference IS NOT NULL
                        AND r.minimum_listings IS NOT NULL AND r.minimum_districts IS NOT NULL
                        AND r.verification_owner IS NOT NULL AND r.support_owner IS NOT NULL)
                    """).param("code",code).query(Boolean.class).single()) throw conflict("Record verified geography, staffing and partner readiness");
                changeState(code,"ENROLLING");
            }
            case "OPEN" -> {
                if (!List.of("ENROLLING","OPEN").contains(area.state())) throw conflict("Start provider enrolment before opening");
                requireScale();
                if (body.capacityId()==null || body.recoveryId()==null) throw bad("Choose capacity and recovery evidence");
                int updated = access.db.sql("""
                    UPDATE national_province_rollout r SET state='OPEN',capacity_id=c.id,recovery_id=e.id,updated_at=clock_timestamp()
                    FROM national_accepted_capacity c JOIN national_accepted_recovery e USING(environment)
                    WHERE r.code=:code AND c.id=:capacity AND e.id=:recovery
                    """).param("code",code).param("capacity",body.capacityId()).param("recovery",body.recoveryId()).update();
                if (updated==1) coverage.refresh(area.province());
                if (updated!=1 || !access.db.sql("SELECT EXISTS(SELECT 1 FROM national_public_province WHERE province_id=:id)")
                    .param("id",area.province()).query(Boolean.class).single()) {
                    throw conflict("The province needs current verified coverage, capacity, uptime and recovery evidence");
                }
            }
            case "PAUSE" -> {
                if (!List.of("ENROLLING","OPEN").contains(area.state())) throw conflict("Only an enrolling or open area can be paused");
                changeState(code,"PAUSED");
            }
            default -> throw bad("Unknown rollout decision");
        }
        access.audit(actor,"NATIONAL_PROVINCE_" + action,code,evidence);
    }

    @GetMapping("/evidence")
    Evidence evidence(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt,false);
        var capacity = access.db.sql("""
            SELECT e.*,a.id IS NOT NULL AS accepted FROM national_capacity_evidence e
            LEFT JOIN national_accepted_capacity a ON a.id=e.id ORDER BY e.measured_at DESC LIMIT 50
            """).query().listOfRows();
        var recovery = access.db.sql("""
            SELECT e.*,a.id IS NOT NULL AS accepted FROM national_recovery_evidence e
            LEFT JOIN national_accepted_recovery a ON a.id=e.id ORDER BY e.exercised_at DESC LIMIT 50
            """).query().listOfRows();
        return new Evidence(capacity,recovery);
    }

    @PostMapping("/evidence/capacity")
    Reference capacity(@AuthenticationPrincipal Jwt jwt,@RequestBody Capacity body) {
        String actor = access.authority(jwt);
        UUID id = UUID.randomUUID();
        String evidence = label(body.evidence(),240);
        if (body.searchRps()==null || body.searchRps().signum()<=0 || body.searchRps().scale()>2
            || body.searchRps().compareTo(new BigDecimal("1000000"))>0) throw bad("Enter successful search requests per second");
        access.db.sql("""
            INSERT INTO national_capacity_evidence(id,environment,measured_at,duration_seconds,concurrent_users,search_rps,
                search_p95_ms,error_basis_points,practitioners,facilities,accounts,appointments,daily_notifications,uptime_minutes,
                unavailable_seconds,evidence,recorded_by)
            VALUES(:id,:environment,:measured,:duration,:users,:rps,:p95,:errors,:practitioners,:facilities,:accounts,:appointments,
                :notifications,:uptime,:unavailable,:evidence,:actor)
            """).param("id",id).param("environment",reference(body.environment())).param("measured",past(body.measuredAt()))
            .param("duration",range(body.durationSeconds(),1,86400)).param("users",range(body.concurrentUsers(),1,1000000))
            .param("rps",body.searchRps()).param("p95",range(body.searchP95Ms(),1,120000))
            .param("errors",range(body.errorBasisPoints(),0,10000)).param("practitioners",range(body.practitioners(),0,100000000))
            .param("facilities",range(body.facilities(),0,100000000)).param("accounts",range(body.accounts(),0,100000000))
            .param("appointments",range(body.appointments(),0,100000000)).param("notifications",range(body.dailyNotifications(),0,100000000))
            .param("uptime",range(body.uptimeMinutes(),1,44640)).param("unavailable",range(body.unavailableSeconds(),0,body.uptimeMinutes()*60))
            .param("evidence",evidence).param("actor",actor).update();
        access.audit(actor,"NATIONAL_CAPACITY_RECORDED",id,evidence);
        return new Reference(id);
    }

    @PostMapping("/evidence/recovery")
    Reference recovery(@AuthenticationPrincipal Jwt jwt,@RequestBody Recovery body) {
        String actor = access.authority(jwt);
        UUID id = UUID.randomUUID();
        String evidence = label(body.evidence(),240);
        if (body.failoverVerified()==null || body.restoreVerified()==null) throw bad("Record both recovery outcomes");
        access.db.sql("""
            INSERT INTO national_recovery_evidence(id,environment,exercised_at,rpo_seconds,rto_seconds,failover_verified,
                restore_verified,evidence,recorded_by)
            VALUES(:id,:environment,:exercised,:rpo,:rto,:failover,:restore,:evidence,:actor)
            """).param("id",id).param("environment",reference(body.environment())).param("exercised",past(body.exercisedAt()))
            .param("rpo",range(body.rpoSeconds(),0,604800)).param("rto",range(body.rtoSeconds(),1,604800))
            .param("failover",body.failoverVerified()).param("restore",body.restoreVerified())
            .param("evidence",evidence).param("actor",actor).update();
        access.audit(actor,"NATIONAL_RECOVERY_RECORDED",id,evidence);
        return new Reference(id);
    }

    private Area lock(String code) {
        return access.db.sql("SELECT name,state,province_id FROM national_province_rollout WHERE code=:code FOR UPDATE")
            .param("code",code).query((rs,row) -> new Area(rs.getString(1),rs.getString(2),rs.getObject(3,UUID.class)))
            .optional().orElseThrow(NationalAccess::missing);
    }

    private void requireScale() {
        if (!access.db.sql("SELECT ready FROM national_scale_gate").query(Boolean.class).single()) {
            throw conflict("An open pilot and a current signed scale decision are required");
        }
    }

    private void changeState(String code,String state) {
        access.db.sql("UPDATE national_province_rollout SET state=:state,updated_at=clock_timestamp() WHERE code=:code")
            .param("state",state).param("code",code).update();
    }

    record Preparation(UUID provinceId,Integer minimumListings,Integer minimumDistricts,String verificationOwner,
        String supportOwner,String readinessReference,String partnerReference) {}
    record Decision(String action,UUID capacityId,UUID recoveryId,String evidence) {}
    record Capacity(String environment,OffsetDateTime measuredAt,Integer durationSeconds,Integer concurrentUsers,BigDecimal searchRps,
        Integer searchP95Ms,Integer errorBasisPoints,Integer practitioners,Integer facilities,Integer accounts,Integer appointments,
        Integer dailyNotifications,Integer uptimeMinutes,Integer unavailableSeconds,String evidence) {}
    record Recovery(String environment,OffsetDateTime exercisedAt,Integer rpoSeconds,Integer rtoSeconds,Boolean failoverVerified,
        Boolean restoreVerified,String evidence) {}
    record Evidence(List<Map<String,Object>> capacity,List<Map<String,Object>> recovery) {}
    private record Area(String name,String state,UUID province) {}
}

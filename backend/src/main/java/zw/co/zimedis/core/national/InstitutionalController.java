package zw.co.zimedis.core.national;

import static zw.co.zimedis.core.national.NationalAccess.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.acquisition.ImportReview;

@RestController
@RequestMapping("/api/v1/national")
@Transactional
class InstitutionalController {
    private static final int PAYLOAD_LIMIT = 128 * 1024;
    private final NationalAccess access;
    private final ObjectMapper json;

    InstitutionalController(NationalAccess access,ObjectMapper json) {
        this.access = access;
        this.json = json;
    }

    @GetMapping("/operations/sources")
    List<Map<String,Object>> sources(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt,false);
        return access.db.sql("SELECT * FROM national_source_health ORDER BY rollout_code,name LIMIT 250").query().listOfRows();
    }

    @PostMapping("/operations/sources/{source}/configure")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void configure(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID source,@RequestBody Registration body) {
        String actor = access.authority(jwt);
        access.requireSource(source);
        String evidence = label(body.agreementReference(),240);
        var now = OffsetDateTime.now();
        if (body.tenantId()==null || body.expiresAt()==null || !body.expiresAt().isAfter(now)
            || body.expiresAt().isAfter(now.plusYears(1)) || body.contractVersion()==null
            || !InstitutionalDirectoryAdapter.CONTRACTS.contains(body.contractVersion())) throw bad("Choose an authorised contract and expiry");
        String partner = label(body.partnerSubject(),160);
        int changed = access.db.sql("""
            INSERT INTO national_source_contract(source_id,rollout_code,tenant_id,partner_subject,contract_version,
                agreement_reference,expires_at,max_age_hours)
            SELECT :id,n.code,:tenant,:subject,:version,:evidence,:expiry,:hours FROM national_verified_province n WHERE n.code=:code
            ON CONFLICT(source_id) DO UPDATE SET partner_subject=excluded.partner_subject,agreement_reference=excluded.agreement_reference,
                expires_at=excluded.expires_at,max_age_hours=excluded.max_age_hours,revoked_at=NULL
            WHERE national_source_contract.rollout_code=excluded.rollout_code AND national_source_contract.tenant_id=excluded.tenant_id
                AND national_source_contract.contract_version=excluded.contract_version
            """).param("id",source).param("code",reference(body.rolloutCode())).param("tenant",body.tenantId())
            .param("subject",partner).param("version",body.contractVersion()).param("evidence",evidence)
            .param("expiry",body.expiresAt()).param("hours",range(body.maxAgeHours(),1,2160)).update();
        if (changed!=1) throw conflict("Current verified geography and an unchanged contract scope are required");
        access.audit(actor,"NATIONAL_SOURCE_CONFIGURED",source,evidence);
    }

    @PostMapping("/operations/sources/{source}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID source,@RequestBody Evidence body) {
        String actor = access.authority(jwt);
        if (access.db.sql("UPDATE national_source_contract SET revoked_at=clock_timestamp() WHERE source_id=:id AND revoked_at IS NULL")
            .param("id",source).update()!=1) throw missing();
        access.audit(actor,"NATIONAL_SOURCE_REVOKED",source,label(body.evidence(),240));
    }

    @PostMapping("/sources/{source}/batches/{reference}")
    Reference receive(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID source,@PathVariable String reference,
        @RequestHeader("Zimedis-Contract") String version,HttpServletRequest request) {
        if (jwt==null || jwt.getAudience()==null || !jwt.getAudience().contains("zimedis-institutional") || jwt.getSubject()==null) throw forbidden();
        var contract = contract(source);
        if (!jwt.getSubject().equals(contract.partner())) throw forbidden();
        return stage(source,reference,version,request,contract,jwt.getSubject());
    }

    @PostMapping("/operations/sources/{source}/batches/{reference}")
    Reference manual(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID source,@PathVariable String reference,
        @RequestHeader("Zimedis-Contract") String version,HttpServletRequest request) {
        String actor = access.staff(jwt,true);
        return stage(source,reference,version,request,contract(source),actor);
    }

    private Reference stage(UUID source,String external,String version,HttpServletRequest request,Contract contract,String actor) {
        if (!contract.version().equals(version)) throw conflict("The contract version differs from the approved version");
        String reference = reference(external);
        List<InstitutionalDirectoryAdapter.Entry> rows;
        try {
            if (request.getContentLengthLong()>PAYLOAD_LIMIT) throw tooLarge();
            byte[] raw = request.getInputStream().readNBytes(PAYLOAD_LIMIT+1);
            if (raw.length>PAYLOAD_LIMIT) throw tooLarge();
            rows = InstitutionalDirectoryAdapter.forVersion(version).decode(json.reader()
                .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(raw));
        } catch (IOException ex) {
            throw bad("A valid directory document is required");
        }
        if (rows.stream().anyMatch(row -> !row.province().equalsIgnoreCase(contract.provinceName()))) {
            throw conflict("The document contains locations outside the contracted province");
        }
        rows = rows.stream().sorted(Comparator.comparing(InstitutionalDirectoryAdapter.Entry::externalId)).toList();
        String hash = fingerprint(rows);
        var existing = access.db.sql("""
            SELECT b.id,b.source_hash FROM national_source_batch n JOIN import_batch b ON b.id=n.batch_id
            WHERE n.source_id=:source AND n.external_reference=:reference
            """).param("source",source).param("reference",reference).query((rs,row) -> new Replay(rs.getObject(1,UUID.class),rs.getString(2)))
            .optional();
        if (existing.isPresent()) {
            if (!hash.equals(existing.get().hash())) throw conflict("The batch reference was used for different directory data");
            return new Reference(existing.get().id());
        }
        UUID id = UUID.randomUUID();
        access.db.sql("""
            INSERT INTO import_batch(id,source_id,mapping_version,fetched_at,source_hash,status,created_by)
            VALUES(:id,:source,:version,clock_timestamp(),:hash,'REVIEW',:actor)
            """).param("id",id).param("source",source).param("version",version).param("hash",hash).param("actor",actor).update();
        access.db.sql("""
            INSERT INTO national_source_batch(batch_id,source_id,external_reference,contract_version,tenant_id,rollout_code)
            VALUES(:id,:source,:reference,:version,:tenant,:code)
            """).param("id",id).param("source",source).param("reference",reference).param("version",version)
            .param("tenant",contract.tenant()).param("code",contract.code()).update();
        for (int i=0;i<rows.size();i++) {
            String projection = json.valueToTree(rows.get(i)).toString();
            access.db.sql("""
                INSERT INTO staging_record(id,batch_id,row_number,raw_payload,normalized_payload,status)
                VALUES(gen_random_uuid(),:batch,:number,cast(:row AS jsonb),cast(:row AS jsonb),'PENDING')
                """).param("batch",id).param("number",i+1).param("row",projection).update();
        }
        access.audit(actor,"NATIONAL_DIRECTORY_STAGED",id,version);
        return new Reference(id);
    }

    @GetMapping("/operations/batches")
    List<Map<String,Object>> batches(@AuthenticationPrincipal Jwt jwt) {
        access.staff(jwt,false);
        return access.db.sql("""
            SELECT b.id,b.fetched_at,b.status,n.source_id,n.external_reference,n.rollout_code,n.contract_version
            FROM national_source_batch n JOIN import_batch b ON b.id=n.batch_id
            ORDER BY CASE WHEN b.status='REVIEW' THEN 0 ELSE 1 END,b.fetched_at DESC,b.id LIMIT 150
            """).query().listOfRows();
    }

    @GetMapping("/operations/batches/{batch}")
    List<Map<String,Object>> rows(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID batch) {
        access.staff(jwt,false);
        return access.db.sql("""
            SELECT r.id,r.status,r.normalized_payload->>'externalId' AS external_id,r.normalized_payload->>'name' AS name,
                r.normalized_payload->>'locality' AS locality,v.locality_id,v.existing_facility_id,v.evidence
            FROM national_source_batch n JOIN staging_record r ON r.batch_id=n.batch_id
            LEFT JOIN national_source_row_review v ON v.staging_id=r.id WHERE n.batch_id=:id ORDER BY r.row_number
            """).param("id",batch).query().listOfRows();
    }

    @PostMapping("/operations/batches/{batch}/rows/{row}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID batch,@PathVariable UUID row,@RequestBody Review body) {
        String actor = access.staff(jwt,true);
        var input = underReview(batch,actor);
        String evidence = label(body.evidence(),240);
        if (body.accepted()==null) throw bad("Choose whether the directory row is accepted");
        String type = null;
        String ownership = null;
        if (body.accepted()) {
            requireLocality(row,input,body.localityId());
            if (body.existingFacilityId()!=null) requireFacility(body.existingFacilityId(),input.tenant(),body.localityId());
            else {
                type = label(body.facilityType(),60);
                ownership = label(body.ownership(),60);
            }
        }
        if (access.db.sql("""
            UPDATE staging_record SET status=:status,reviewer=:actor,reviewed_at=clock_timestamp()
            WHERE id=:id AND batch_id=:batch
            """).param("status",body.accepted() ? "APPROVED" : "REJECTED").param("actor",actor).param("id",row).param("batch",batch)
            .update()!=1) throw missing();
        access.db.sql("""
            INSERT INTO national_source_row_review(staging_id,locality_id,existing_facility_id,facility_type,ownership,evidence)
            VALUES(:id,:locality,:facility,:type,:ownership,:evidence)
            ON CONFLICT(staging_id) DO UPDATE SET locality_id=excluded.locality_id,existing_facility_id=excluded.existing_facility_id,
                facility_type=excluded.facility_type,ownership=excluded.ownership,evidence=excluded.evidence
            """).param("id",row).param("locality",body.accepted() ? body.localityId() : null)
            .param("facility",body.accepted() ? body.existingFacilityId() : null).param("type",type)
            .param("ownership",ownership).param("evidence",evidence).update();
        access.audit(actor,"NATIONAL_DIRECTORY_ROW_REVIEWED",row,evidence);
    }

    @PostMapping("/operations/batches/{batch}/reconcile")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reconcile(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID batch,@RequestBody Evidence body) {
        String actor = access.staff(jwt,true);
        var input = underReview(batch,actor);
        String evidence = label(body.evidence(),240);
        var states = access.db.sql("SELECT status FROM staging_record WHERE batch_id=:id ORDER BY row_number")
            .param("id",batch).query((rs,row) -> ImportReview.RecordStatus.valueOf(rs.getString(1))).list();
        String status = "REJECTED";
        if (!states.stream().allMatch(s -> s==ImportReview.RecordStatus.REJECTED)) {
            try {
                var approved = ImportReview.approve(true,ImportReview.BatchStatus.REVIEW,states);
                status = ImportReview.publish(true,approved).name();
            } catch (IllegalStateException ex) { throw conflict("Review every directory row first"); }
            var approvedRows = access.db.sql("""
                SELECT s.id,s.normalized_payload->>'externalId',s.normalized_payload->>'name',
                    r.locality_id,r.existing_facility_id,r.facility_type,r.ownership
                FROM staging_record s JOIN national_source_row_review r ON r.staging_id=s.id
                WHERE s.batch_id=:batch AND s.status='APPROVED' ORDER BY s.row_number
                """).param("batch",batch).query((rs,row) -> new Candidate(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                    rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getString(6),rs.getString(7))).list();
            for (var candidate : approvedRows) reconcileRow(input,candidate);
        }
        access.db.sql("UPDATE import_batch SET status=:status WHERE id=:batch").param("status",status).param("batch",batch).update();
        access.audit(actor,"NATIONAL_DIRECTORY_RECONCILED",batch,evidence);
    }

    private void reconcileRow(Batch batch,Candidate candidate) {
        requireLocality(candidate.id(),batch,candidate.locality());
        UUID mapped = access.db.sql("SELECT facility_id FROM national_facility_source_record WHERE source_id=:source AND external_id=:id")
            .param("source",batch.source()).param("id",candidate.externalId()).query(UUID.class).optional().orElse(null);
        if (mapped!=null) {
            if (candidate.facility()!=null && !mapped.equals(candidate.facility())) throw conflict("Reconcile the existing source mapping first");
            requireFacility(mapped,batch.tenant(),candidate.locality());
            if (!access.db.sql("SELECT EXISTS(SELECT 1 FROM facility WHERE id=:id AND lower(btrim(name))=lower(:name))")
                .param("id",mapped).param("name",candidate.name()).query(Boolean.class).single()) throw conflict("Review the existing facility name before accepting a feed change");
            return;
        }
        UUID facility = candidate.facility();
        if (facility==null) {
            if (access.db.sql("""
                SELECT EXISTS(SELECT 1 FROM facility WHERE locality_id=:locality AND tenant_id=:tenant AND lower(btrim(name))=lower(:name))
                """).param("locality",candidate.locality()).param("tenant",batch.tenant()).param("name",candidate.name())
                .query(Boolean.class).single()) throw conflict("Link the matching facility before creating a new draft");
            facility = UUID.randomUUID();
            access.db.sql("""
                INSERT INTO facility(id,tenant_id,name,facility_type,ownership,locality_id,status,source_id)
                VALUES(:id,:tenant,:name,:type,:ownership,:locality,'DRAFT',:source)
                """).param("id",facility).param("tenant",batch.tenant()).param("name",candidate.name())
                .param("type",candidate.type()).param("ownership",candidate.ownership()).param("locality",candidate.locality())
                .param("source",batch.source()).update();
        } else requireFacility(facility,batch.tenant(),candidate.locality());
        int linked = access.db.sql("""
            INSERT INTO national_facility_source_record(source_id,external_id,facility_id) VALUES(:source,:external,:facility)
            ON CONFLICT DO NOTHING
            """).param("source",batch.source()).param("external",candidate.externalId()).param("facility",facility).update();
        if (linked!=1) throw conflict("The facility already has a source mapping");
    }

    private Contract contract(UUID source) {
        return access.db.sql("""
            SELECT c.partner_subject,c.contract_version,c.tenant_id,c.rollout_code,p.id,r.name FROM national_source_contract c
            JOIN data_source s ON s.id=c.source_id AND s.approved_at<=statement_timestamp()
            JOIN national_verified_province p ON p.code=c.rollout_code JOIN national_province_rollout r ON r.code=p.code
            WHERE c.source_id=:id AND c.revoked_at IS NULL AND c.expires_at>statement_timestamp() FOR UPDATE OF c
            """).param("id",source).query((rs,row) -> new Contract(rs.getString(1),rs.getString(2),rs.getObject(3,UUID.class),
                rs.getString(4),rs.getObject(5,UUID.class),rs.getString(6))).optional().orElseThrow(NationalAccess::missing);
    }

    private Batch underReview(UUID id,String actor) {
        var batch = access.db.sql("""
            SELECT n.source_id,n.tenant_id FROM national_source_batch n JOIN import_batch b ON b.id=n.batch_id
            WHERE b.id=:id AND b.status='REVIEW' AND b.created_by<>:actor FOR UPDATE OF b
            """).param("id",id).param("actor",actor).query((rs,row) -> new Batch(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),null))
            .optional().orElseThrow(() -> conflict("A different operator must review the staged batch"));
        var contract = contract(batch.source());
        return new Batch(batch.source(),batch.tenant(),contract.province());
    }

    private void requireLocality(UUID row,Batch batch,UUID locality) {
        if (!access.db.sql("""
            SELECT EXISTS(SELECT 1 FROM locality l JOIN data_source s ON s.id=l.source_id AND s.approved_at<=statement_timestamp()
                JOIN staging_record r ON lower(btrim(l.name))=lower(r.normalized_payload->>'locality')
                WHERE l.id=:locality AND l.province_id=:province AND r.id=:row)
            """).param("locality",locality).param("province",batch.province()).param("row",row).query(Boolean.class).single()) {
            throw conflict("The row requires a matching verified locality in the contracted province");
        }
    }

    private void requireFacility(UUID id,UUID tenant,UUID locality) {
        access.db.sql("""
            SELECT id FROM facility WHERE id=:id AND tenant_id=:tenant AND locality_id=:locality AND status IN ('DRAFT','ACTIVE') FOR SHARE
            """).param("id",id).param("tenant",tenant).param("locality",locality).query(UUID.class).optional().orElseThrow(NationalAccess::missing);
    }

    private String fingerprint(List<InstitutionalDirectoryAdapter.Entry> rows) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(rows))); }
        catch (java.security.NoSuchAlgorithmException | IOException ex) { throw new IllegalStateException(ex); }
    }

    private static org.springframework.web.server.ResponseStatusException tooLarge() {
        return new org.springframework.web.server.ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Directory document exceeds its limit");
    }

    record Registration(String rolloutCode,UUID tenantId,String partnerSubject,String contractVersion,String agreementReference,
        OffsetDateTime expiresAt,Integer maxAgeHours) {}
    record Review(Boolean accepted,UUID localityId,UUID existingFacilityId,String facilityType,String ownership,String evidence) {}
    record Evidence(String evidence) {}
    private record Replay(UUID id,String hash) {}
    private record Batch(UUID source,UUID tenant,UUID province) {}
    private record Contract(String partner,String version,UUID tenant,String code,UUID province,String provinceName) {}
    private record Candidate(UUID id,String externalId,String name,UUID locality,UUID facility,String type,String ownership) {}
}

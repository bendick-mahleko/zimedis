package zw.co.zimedis.core.national;

import static zw.co.zimedis.core.national.NationalAccess.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/national/operations/facilities")
@Transactional
class NationalFacilityController {
    private final NationalAccess access;

    NationalFacilityController(NationalAccess access) {
        this.access = access;
    }

    @GetMapping
    List<Map<String,Object>> facilities(@AuthenticationPrincipal Jwt jwt,@RequestParam String province,
        @RequestParam(required=false) UUID after) {
        access.staff(jwt,false);
        return access.db.sql("""
            SELECT f.id,f.name,f.status,l.name AS locality,s.source_id,s.external_id
            FROM national_facility_source_record s JOIN facility f ON f.id=s.facility_id JOIN locality l ON l.id=f.locality_id
            JOIN national_province_rollout r ON r.province_id=l.province_id WHERE r.code=:code
                AND (cast(:after AS uuid) IS NULL OR f.id>:after) ORDER BY f.id LIMIT 50
            """).param("code",reference(province)).param("after",after).query().listOfRows();
    }

    @PostMapping("/{id}/offerings")
    Reference offering(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Offering body) {
        String actor = access.authority(jwt);
        String evidence = label(body.evidence(),240);
        boolean requestable = "REQUEST".equals(body.bookingMode());
        if (body.serviceId()==null || !requestable && !"CONTACT_ONLY".equals(body.bookingMode())) throw bad("Select a supported service and booking mode");
        var facility = access.db.sql("""
            SELECT f.name,f.ownership,f.source_id,l.name,n.name,l.id,registration.decided_at
            FROM facility f JOIN data_source ds ON ds.id=f.source_id AND ds.approved_at<=statement_timestamp()
            JOIN national_facility_source_record mapped ON mapped.facility_id=f.id
            JOIN locality l ON l.id=f.locality_id JOIN national_verified_province v ON v.id=l.province_id
            JOIN national_province_rollout n ON n.province_id=v.id AND n.state IN ('ENROLLING','OPEN')
            JOIN data_source ls ON ls.id=l.source_id AND ls.approved_at<=statement_timestamp()
            JOIN LATERAL (
                SELECT decided_at,decision FROM directory_verification WHERE facility_id=f.id AND dimension='REGISTRATION'
                    AND decided_at<=statement_timestamp() ORDER BY decided_at DESC,id DESC LIMIT 1
            ) registration ON registration.decision='APPROVED' AND registration.decided_at>statement_timestamp()-interval '1 month'
            WHERE f.id=:id AND f.status IN ('DRAFT','ACTIVE') FOR UPDATE OF f
            """).param("id",id).query((rs,row) -> new Facility(rs.getString(1),rs.getString(2),rs.getObject(3,UUID.class),
                rs.getString(4),rs.getString(5),rs.getObject(6,UUID.class),rs.getObject(7,OffsetDateTime.class))).optional()
            .orElseThrow(() -> conflict("A current registration and enrolling province are required"));
        String service = access.db.sql("""
            SELECT t.name FROM catalogue_term t JOIN catalogue_version v ON v.id=t.version_id AND v.status='APPROVED'
            JOIN data_source s ON s.id=v.source_id AND s.approved_at<=statement_timestamp()
            WHERE t.id=:id AND t.kind IN ('SERVICE','PROCEDURE')
            """).param("id",body.serviceId()).query(String.class).optional().orElseThrow(NationalAccess::missing);
        String address = body.publicAddress()==null || body.publicAddress().isBlank() ? null : label(body.publicAddress(),240);
        String contact = body.publicContact()==null || body.publicContact().isBlank() ? null : label(body.publicContact(),160);
        if (!requestable && contact==null) throw bad("Enter a reviewed public contact for a contact-only listing");
        if (requestable && !access.db.sql("SELECT EXISTS(SELECT 1 FROM booking_policy WHERE facility_id=:id AND published_at<=statement_timestamp())")
            .param("id",id).query(Boolean.class).single()) {
            access.db.sql("""
                INSERT INTO booking_policy(facility_id,version,terms)
                SELECT :id,coalesce(max(version),0)+1,:terms FROM booking_policy WHERE facility_id=:id
                """).param("id",id).param("terms",label(body.bookingTerms(),4000)).update();
        }
        access.db.sql("UPDATE facility SET status='ACTIVE',verified_at=:verified,version=version+1 WHERE id=:id AND status='DRAFT'")
            .param("id",id).param("verified",facility.verified()).update();
        UUID offering = access.db.sql("SELECT offering_id FROM national_directory_offering WHERE facility_id=:id AND service_id=:service")
            .param("id",id).param("service",body.serviceId()).query(UUID.class).optional().orElse(null);
        if (offering==null) {
            offering = UUID.randomUUID();
            access.db.sql("""
                INSERT INTO service_offering(id,service_id,facility_id,booking_mode,active) VALUES(:id,:service,:facility,:mode,true)
                """).param("id",offering).param("service",body.serviceId()).param("facility",id).param("mode",body.bookingMode()).update();
            access.db.sql("INSERT INTO national_directory_offering(facility_id,service_id,offering_id) VALUES(:facility,:service,:id)")
                .param("facility",id).param("service",body.serviceId()).param("id",offering).update();
        } else {
            access.db.sql("UPDATE service_offering SET booking_mode=:mode,active=true WHERE id=:id")
                .param("mode",body.bookingMode()).param("id",offering).update();
        }
        int published = access.db.sql("""
            INSERT INTO public_directory_release(offering_id,source_id,reviewed_by,published_at,facility_name,service_name,
                province_name,locality_name,ownership,address,public_contact,registration_checked_at,districts)
            SELECT :id,:source,:actor,clock_timestamp(),:facility,:service,:province,:locality,:ownership,:address,:contact,:verified,
                ARRAY(SELECT d.name FROM locality_district ld JOIN district d ON d.id=ld.district_id
                    JOIN data_source ds ON ds.id=d.source_id AND ds.approved_at<=statement_timestamp()
                    WHERE ld.locality_id=:loc ORDER BY d.name)
            ON CONFLICT(offering_id) DO UPDATE SET reviewed_by=excluded.reviewed_by,published_at=excluded.published_at,
                facility_name=excluded.facility_name,service_name=excluded.service_name,province_name=excluded.province_name,
                locality_name=excluded.locality_name,ownership=excluded.ownership,address=excluded.address,
                public_contact=excluded.public_contact,registration_checked_at=excluded.registration_checked_at,districts=excluded.districts
            WHERE public_directory_release.withdrawn_at IS NULL
            """).param("id",offering).param("source",facility.source()).param("actor",actor).param("facility",facility.name())
            .param("service",service).param("province",facility.province()).param("locality",facility.locality())
            .param("ownership",facility.ownership()).param("address",address).param("contact",contact)
            .param("verified",facility.verified()).param("loc",facility.localityId()).update();
        if (published!=1) throw conflict("A withdrawn directory release requires an explicit reinstatement review");
        access.audit(actor,"NATIONAL_OFFERING_PREPARED",offering,evidence);
        return new Reference(offering);
    }

    record Offering(UUID serviceId,String bookingMode,String bookingTerms,String publicAddress,String publicContact,String evidence) {}
    private record Facility(String name,String ownership,UUID source,String locality,String province,UUID localityId,OffsetDateTime verified) {}
}

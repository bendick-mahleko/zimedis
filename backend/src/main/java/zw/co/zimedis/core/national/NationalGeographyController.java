package zw.co.zimedis.core.national;

import static zw.co.zimedis.core.national.NationalAccess.*;

import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/national/operations/provinces/{code}/geography")
@Transactional
class NationalGeographyController {
    private final NationalAccess access;

    NationalGeographyController(NationalAccess access) {
        this.access = access;
    }

    @PostMapping("/province")
    Reference province(@AuthenticationPrincipal Jwt jwt,@PathVariable String code,@RequestBody SourceEvidence body) {
        String actor = access.authority(jwt);
        access.requireSource(body.sourceId());
        var area = lock(code);
        String evidence = label(body.evidence(),240);
        UUID id = access.db.sql("SELECT id FROM province WHERE lower(btrim(name))=lower(:name) FOR UPDATE")
            .param("name",area.name()).query(UUID.class).optional().orElse(null);
        if (id==null) {
            id = UUID.randomUUID();
            access.db.sql("INSERT INTO province(id,code,name,source_id,verified_at) VALUES(:id,:code,:name,:source,clock_timestamp())")
                .param("id",id).param("code","NAT-" + code).param("name",area.name()).param("source",body.sourceId()).update();
        } else {
            access.db.sql("UPDATE province SET source_id=:source,verified_at=clock_timestamp() WHERE id=:id")
                .param("source",body.sourceId()).param("id",id).update();
        }
        access.db.sql("UPDATE national_province_rollout SET province_id=:id,updated_at=clock_timestamp() WHERE code=:code")
            .param("id",id).param("code",code).update();
        access.audit(actor,"NATIONAL_GEOGRAPHY_PROVINCE",id,evidence);
        return new Reference(id);
    }

    @PostMapping("/district")
    Reference district(@AuthenticationPrincipal Jwt jwt,@PathVariable String code,@RequestBody District body) {
        String actor = access.authority(jwt);
        access.requireSource(body.sourceId());
        UUID province = linked(code);
        String evidence = label(body.evidence(),240);
        String districtCode = reference(body.code());
        String districtName = label(body.name(),120);
        if (!"ADMINISTRATIVE".equals(body.type()) && !"HEALTH".equals(body.type())) throw bad("Select a district type");
        UUID id = access.db.sql("""
            INSERT INTO district(id,province_id,code,name,district_type,source_id)
            VALUES(gen_random_uuid(),:province,:code,:name,:type,:source)
            ON CONFLICT(province_id,code,district_type) DO UPDATE SET source_id=excluded.source_id
                WHERE district.name=excluded.name
            RETURNING id
            """).param("province",province).param("code",districtCode).param("name",districtName)
            .param("type",body.type()).param("source",body.sourceId()).query(UUID.class).optional()
            .orElseThrow(() -> conflict("A different district name uses this code"));
        access.audit(actor,"NATIONAL_GEOGRAPHY_DISTRICT",id,evidence);
        return new Reference(id);
    }

    @PostMapping("/locality")
    Reference locality(@AuthenticationPrincipal Jwt jwt,@PathVariable String code,@RequestBody Locality body) {
        String actor = access.authority(jwt);
        access.requireSource(body.sourceId());
        UUID province = linked(code);
        String evidence = label(body.evidence(),240);
        String name = label(body.name(),120);
        if (body.districtId()==null || (body.latitude()==null)!=(body.longitude()==null)
            || body.latitude()!=null && (!Double.isFinite(body.latitude()) || !Double.isFinite(body.longitude())
                || Math.abs(body.latitude())>90 || Math.abs(body.longitude())>180)) throw bad("Choose a district and valid coordinates");
        access.db.sql("""
            SELECT d.id FROM district d JOIN data_source s ON s.id=d.source_id
            WHERE d.id=:id AND d.province_id=:province AND s.approved_at<=statement_timestamp() FOR SHARE OF d
            """).param("id",body.districtId()).param("province",province).query(UUID.class).optional()
            .orElseThrow(() -> conflict("The district must belong to this verified province"));
        UUID id = body.existingLocalityId();
        if (id==null) {
            id = access.db.sql("""
                SELECT l.id FROM locality l JOIN locality_district d ON d.locality_id=l.id
                WHERE l.province_id=:province AND d.district_id=:district AND lower(btrim(l.name))=lower(:name)
                ORDER BY l.id LIMIT 1
                """).param("province",province).param("district",body.districtId()).param("name",name).query(UUID.class).optional().orElse(null);
        }
        if (id==null) {
            id = UUID.randomUUID();
            access.db.sql("""
                INSERT INTO locality(id,province_id,name,location,source_id)
                VALUES(:id,:province,:name,ST_SetSRID(ST_MakePoint(:lon,:lat),4326)::geography,:source)
                """).param("id",id).param("province",province).param("name",name)
                .param("lon",body.longitude(),java.sql.Types.DOUBLE).param("lat",body.latitude(),java.sql.Types.DOUBLE)
                .param("source",body.sourceId()).update();
        } else {
            int current = access.db.sql("""
                UPDATE locality SET source_id=:source,location=coalesce(ST_SetSRID(ST_MakePoint(:lon,:lat),4326)::geography,location)
                WHERE id=:id AND province_id=:province AND lower(btrim(name))=lower(:name)
                """).param("source",body.sourceId()).param("lon",body.longitude(),java.sql.Types.DOUBLE)
                .param("lat",body.latitude(),java.sql.Types.DOUBLE).param("id",id).param("province",province).param("name",name).update();
            if (current!=1) throw conflict("The locality must belong to this province");
        }
        access.db.sql("INSERT INTO locality_district(locality_id,district_id) VALUES(:id,:district) ON CONFLICT DO NOTHING")
            .param("id",id).param("district",body.districtId()).update();
        access.audit(actor,"NATIONAL_GEOGRAPHY_LOCALITY",id,evidence);
        return new Reference(id);
    }

    private UUID linked(String code) {
        UUID province = lock(code).province();
        if (province==null || !access.db.sql("SELECT EXISTS(SELECT 1 FROM national_verified_province WHERE id=:id)")
            .param("id",province).query(Boolean.class).single()) throw conflict("Verify the province first");
        return province;
    }

    private Area lock(String code) {
        return access.db.sql("SELECT name,province_id FROM national_province_rollout WHERE code=:code FOR UPDATE")
            .param("code",code).query((rs,row) -> new Area(rs.getString(1),rs.getObject(2,UUID.class))).optional().orElseThrow(NationalAccess::missing);
    }

    record SourceEvidence(UUID sourceId,String evidence) {}
    record District(UUID sourceId,String code,String name,String type,String evidence) {}
    record Locality(UUID sourceId,UUID districtId,UUID existingLocalityId,String name,Double latitude,Double longitude,String evidence) {}
    private record Area(String name,UUID province) {}
}

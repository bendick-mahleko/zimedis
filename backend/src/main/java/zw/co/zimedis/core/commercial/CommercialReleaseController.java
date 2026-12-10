package zw.co.zimedis.core.commercial;

import static zw.co.zimedis.core.commercial.CommercialAccess.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
class CommercialReleaseController {
    private final CommercialAccess access;

    CommercialReleaseController(CommercialAccess access) {
        this.access = access;
    }

    @GetMapping("/status")
    public Map<String, Boolean> status() {
        boolean ready = access.pilotReady();
        return access.db.sql("SELECT capability,enabled FROM commercial_release ORDER BY capability")
            .query((rs, row) -> Map.entry(rs.getString(1), ready && rs.getBoolean(2))).list()
            .stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }

    @GetMapping("/operations/releases")
    public List<Map<String,Object>> releases(@AuthenticationPrincipal Jwt jwt) {
        access.operator(VerifiedIdentity.from(jwt));
        return access.db.sql("SELECT capability,enabled,agreement_evidence,privacy_evidence,acceptance_evidence,operations_evidence FROM commercial_release ORDER BY capability")
            .query().listOfRows();
    }

    @PostMapping("/operations/releases/{capability}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void release(@AuthenticationPrincipal Jwt jwt, @PathVariable Capability capability, @RequestBody Decision body) {
        var actor = VerifiedIdentity.from(jwt);
        access.operator(actor);
        if (body.enabled() == null) throw bad("Choose whether the workstream is enabled");
        if (body.enabled()) {
            access.releaseAuthority(actor);
            if (!access.pilotReady()) throw conflict("Commercial opening requires an open pilot and a current signed scale decision");
            access.db.sql("""
                UPDATE commercial_release SET enabled=true,agreement_evidence=:agreement,privacy_evidence=:privacy,
                    acceptance_evidence=:acceptance,operations_evidence=:operations,approved_by=:actor,updated_at=clock_timestamp()
                WHERE capability=:cap
                """).param("agreement", label(body.agreementEvidence(), 240)).param("privacy", label(body.privacyEvidence(), 240))
                .param("acceptance", label(body.acceptanceEvidence(), 240)).param("operations", label(body.operationsEvidence(), 240))
                .param("actor", actor.subject()).param("cap", capability.name()).update();
        } else {
            access.db.sql("UPDATE commercial_release SET enabled=false,updated_at=clock_timestamp() WHERE capability=:cap")
                .param("cap", capability.name()).update();
        }
        access.audit(actor, "COMMERCIAL_RELEASE", capability, (body.enabled() ? "ENABLED:" : "DISABLED:") + label(body.decisionReference(), 240));
    }

    record Decision(Boolean enabled, String agreementEvidence, String privacyEvidence, String acceptanceEvidence,
                    String operationsEvidence, String decisionReference) {}
}

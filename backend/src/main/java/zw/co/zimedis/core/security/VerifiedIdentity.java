package zw.co.zimedis.core.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

public record VerifiedIdentity(String subject, boolean mfa, String email, String phone) {
    public static VerifiedIdentity from(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null || jwt.getSubject().isBlank() || jwt.getAudience() == null
            || !jwt.getAudience().contains("zimedis-booking") || !Boolean.TRUE.equals(jwt.getClaims().get("email_verified"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Verified booking identity required");
        }
        String phone = Boolean.TRUE.equals(jwt.getClaims().get("phone_number_verified"))
            ? jwt.getClaimAsString("phone_number") : null;
        return new VerifiedIdentity(jwt.getSubject(), "2".equals(jwt.getClaimAsString("acr")),
            jwt.getClaimAsString("email"), phone);
    }

    public static VerifiedIdentity privileged(Jwt jwt) {
        VerifiedIdentity identity = from(jwt);
        if (!identity.mfa()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Multi-factor sign-in required");
        return identity;
    }
}

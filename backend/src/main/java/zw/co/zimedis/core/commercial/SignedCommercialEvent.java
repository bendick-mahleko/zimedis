package zw.co.zimedis.core.commercial;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class SignedCommercialEvent {
    private SignedCommercialEvent() {}

    static byte[] read(String secret, String timestamp, String signature, HttpServletRequest request, int maximum) {
        if (secret.getBytes(StandardCharsets.UTF_8).length < 32 || timestamp == null || signature == null
            || !timestamp.matches("[0-9]{1,12}") || !signature.matches("[0-9a-f]{64}")
            || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > 300) throw denied();
        if (request.getContentLengthLong()>maximum) throw tooLarge();
        try {
            byte[] body = request.getInputStream().readNBytes(maximum+1);
            if (body.length>maximum) throw tooLarge();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            if (!MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature))) throw denied();
            return body;
        } catch (IOException ex) {
            throw CommercialAccess.bad("Unable to read integration receipt");
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String reference(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._:-]{1,120}")) throw CommercialAccess.bad("Invalid integration reference");
        return value;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid integration receipt");
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Integration receipt exceeds its size limit");
    }
}

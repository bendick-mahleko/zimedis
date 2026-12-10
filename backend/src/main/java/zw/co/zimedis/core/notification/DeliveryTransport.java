package zw.co.zimedis.core.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.internet.InternetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
class DeliveryTransport {
    private final ObjectProvider<JavaMailSender> email;
    private final ObjectMapper json;
    private final boolean emailEnabled;
    private final String sender;
    private final URI smsUrl;
    private final String smsToken;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    DeliveryTransport(ObjectProvider<JavaMailSender> email, ObjectMapper json,
                      @Value("${zimedis.notifications.email-enabled:false}") boolean emailEnabled,
                      @Value("${zimedis.notifications.email-from:}") String sender,
                      @Value("${zimedis.notifications.sms-url:}") String smsUrl,
                      @Value("${zimedis.notifications.sms-token:}") String smsToken) {
        this.email = email;
        this.json = json;
        this.emailEnabled = emailEnabled;
        this.sender = sender;
        this.smsUrl = smsUrl.isBlank() ? null : URI.create(smsUrl);
        this.smsToken = smsToken;
        if (this.smsUrl != null && (!"https".equals(this.smsUrl.getScheme()) || this.smsUrl.getHost() == null
            || this.smsUrl.getUserInfo() != null || smsToken.isBlank())) {
            throw new IllegalArgumentException("The SMS adapter requires a configured HTTPS endpoint and service token");
        }
    }

    boolean available(String channel) {
        return "SMS".equals(channel) ? smsUrl != null : emailEnabled && !sender.isBlank() && email.getIfAvailable() != null;
    }

    Result send(String channel, UUID id, String destination, String body) {
        if (!available(channel)) return new Result("QUEUED", null, "CHANNEL_UNAVAILABLE");
        return "EMAIL".equals(channel) ? sendEmail(id, destination, body) : sendSms(id, destination, body);
    }

    private Result sendEmail(UUID id, String destination, String body) {
        try {
            var client = email.getObject();
            var message = client.createMimeMessage();
            var builder = new MimeMessageHelper(message, "UTF-8");
            builder.setFrom(new InternetAddress(sender, true));
            builder.setTo(new InternetAddress(destination, true));
            builder.setSubject("ZIMEDIS booking");
            builder.setText(body);
            message.setHeader("Message-ID", "<" + id + "@zimedis>");
            client.send(message);
            return new Result("ACCEPTED", null, null);
        } catch (MailAuthenticationException ex) {
            return new Result("QUEUED", null, "SMTP_AUTHENTICATION");
        } catch (Exception ex) {
            // SMTP cannot guarantee idempotency after an ambiguous connection failure.
            return new Result("REVIEW", null, "SMTP_OUTCOME_UNKNOWN");
        }
    }

    private Result sendSms(UUID id, String destination, String body) {
        try {
            var request = HttpRequest.newBuilder(smsUrl).timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + smsToken)
                .header("Idempotency-Key", id.toString())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("to", destination, "text", body))))
                .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300 && response.body().length() <= 4096) {
                var message = json.readTree(response.body());
                String reference = message == null ? "" : message.path("reference").asText();
                return validReference(reference) ? new Result("ACCEPTED", reference, null)
                    : new Result("REVIEW", null, "SMS_REFERENCE_MISSING");
            }
            if (status == 429 || status >= 500) return new Result("QUEUED", null, "SMS_TEMPORARY");
            return new Result("REVIEW", null, "SMS_REJECTED");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Result("QUEUED", null, "SMS_INTERRUPTED");
        } catch (Exception ex) {
            return new Result("QUEUED", null, "SMS_UNAVAILABLE");
        }
    }

    static boolean validReference(String value) {
        return value != null && value.matches("[A-Za-z0-9._:-]{1,120}");
    }

    record Result(String status, String reference, String failure) {}
}

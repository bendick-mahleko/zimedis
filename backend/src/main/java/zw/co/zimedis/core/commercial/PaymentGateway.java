package zw.co.zimedis.core.commercial;

import static zw.co.zimedis.core.commercial.CommercialAccess.unavailable;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class PaymentGateway {
    private final ObjectMapper json;
    private final URI endpoint;
    private final URI checkoutOrigin;
    private final String token;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    PaymentGateway(ObjectMapper json, @Value("${zimedis.commercial.psp-url:}") String endpoint,
                   @Value("${zimedis.commercial.checkout-origin:}") String checkoutOrigin,
                   @Value("${zimedis.commercial.psp-token:}") String token) {
        this.json = json;
        this.endpoint = endpoint.isBlank() ? null : https(endpoint);
        this.checkoutOrigin = checkoutOrigin.isBlank() ? null : https(checkoutOrigin);
        this.token = token;
    }

    Checkout checkout(UUID id, BigDecimal amount, String currency) {
        var result = request("checkouts", "checkout:" + id, Map.of("paymentId", id, "amount", amount.toPlainString(), "currency", currency));
        try {
            String reference = SignedCommercialEvent.reference(result.path("reference").asText());
            URI url = https(result.path("checkoutUrl").asText());
            if (!sameOrigin(url, checkoutOrigin)) throw new IllegalArgumentException("Unapproved checkout origin");
            return new Checkout(reference, url.toString());
        } catch (RuntimeException ex) {
            throw unavailable("Hosted checkout is temporarily unavailable. Contact the provider about payment options");
        }
    }

    void refund(UUID id, String reference, BigDecimal amount, String currency) {
        request("refunds", "refund:" + id, Map.of("paymentId", id, "reference", reference, "amount", amount.toPlainString(), "currency", currency));
    }

    private com.fasterxml.jackson.databind.JsonNode request(String route, String key, Map<String,?> fields) {
        if (endpoint == null || checkoutOrigin == null || token.isBlank()) throw unavailable("The payment integration is not configured");
        try {
            String base = endpoint.toString().replaceAll("/+$", "");
            var request = HttpRequest.newBuilder(URI.create(base + "/" + route)).timeout(Duration.ofSeconds(4))
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                .header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(fields))).build();
            var response = client.send(request,HttpResponse.BodyHandlers.ofString());
            if (response.statusCode()/100 == 2 && response.body().length()<=4096) {
                return response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            // External details may contain vendor credentials or payment metadata.
        }
        throw unavailable("Payment service unavailable. Retry the same request or contact the provider");
    }

    private static URI https(String value) {
        URI uri = URI.create(value);
        if (!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null) {
            throw new IllegalArgumentException("An approved HTTPS address is required");
        }
        return uri;
    }

    private static boolean sameOrigin(URI left, URI right) {
        return right != null && left.getHost().equalsIgnoreCase(right.getHost())
            && (left.getPort()==-1 ? 443 : left.getPort()) == (right.getPort()==-1 ? 443 : right.getPort());
    }

    record Checkout(String reference, String url) {}
}

package zw.co.zimedis.core.commercial;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import zw.co.zimedis.core.security.VerifiedIdentity;

@RestController
@RequestMapping("/api/v1/commercial")
class PaymentController {
    private final PaymentLedger ledger;
    private final PaymentGateway gateway;
    private final ObjectMapper json;
    private final String secret;

    PaymentController(PaymentLedger ledger, PaymentGateway gateway, ObjectMapper json,
                      @Value("${zimedis.commercial.psp-receipt-secret:}") String secret) {
        this.ledger=ledger;
        this.gateway=gateway;
        this.json=json;
        this.secret=secret;
    }

    @GetMapping("/payments/quotes")
    List<Map<String,Object>> quotes(@AuthenticationPrincipal Jwt jwt) { return ledger.payable(VerifiedIdentity.from(jwt)); }

    @GetMapping("/payments")
    List<Map<String,Object>> receipts(@AuthenticationPrincipal Jwt jwt) { return ledger.receipts(VerifiedIdentity.from(jwt)); }

    @PostMapping("/payments")
    PaymentLedger.Receipt checkout(@AuthenticationPrincipal Jwt jwt,@RequestBody Quote quote) {
        var intent=ledger.prepare(VerifiedIdentity.from(jwt),quote.appointmentId(),quote.priceId());
        return intent.status().equals("CHECKOUT") ? ledger.receipt(intent)
            : ledger.installCheckout(intent.id(),gateway.checkout(intent.id(),intent.amount(),intent.currency()));
    }

    @PostMapping("/payments/{id}/refund")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void refund(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) { ledger.requestRefund(VerifiedIdentity.from(jwt),id); }

    @GetMapping("/operations/payments")
    List<Map<String,Object>> reconciliation(@AuthenticationPrincipal Jwt jwt) { return ledger.reconciliation(VerifiedIdentity.from(jwt)); }

    @PostMapping("/operations/payments/{id}/refund")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void financeRefund(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Evidence body) {
        var intent=ledger.approveRefund(VerifiedIdentity.from(jwt),id,body.evidence());
        gateway.refund(intent.id(),intent.reference(),intent.amount(),intent.currency());
    }

    @PostMapping("/payment-receipt")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void receipt(@RequestHeader("X-Zimedis-Timestamp") String timestamp,@RequestHeader("X-Zimedis-Signature") String signature,
                 HttpServletRequest request) {
        byte[] body = SignedCommercialEvent.read(secret,timestamp,signature,request,4096);
        PaymentLedger.Event event;
        try { event=json.readValue(body,PaymentLedger.Event.class); }
        catch (Exception ex) { throw CommercialAccess.bad("Invalid payment event"); }
        ledger.receive(event);
    }

    record Quote(UUID appointmentId, UUID priceId) {}
    record Evidence(String evidence) {}
}

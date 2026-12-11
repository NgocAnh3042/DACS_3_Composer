package com.example.backend.finance;

import com.example.backend.auth.FirebasePrincipal;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API OTP nhận hàng và ảnh bằng chứng giao hàng (/api/deliveries/{orderId}/otp|proof). */
@RestController
@RequestMapping("/api/deliveries/{orderId:\\d+}")
public class DeliveryOtpController {
    private final DeliveryOtpService service;

    public DeliveryOtpController(DeliveryOtpService service) {
        this.service = service;
    }

    @PostMapping("/otp")
    public ResponseEntity<Map<String, Object>> issueOtp(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long orderId) {
        return ResponseEntity.ok(service.issueDeliveryOtp(p, orderId));
    }

    @PostMapping("/proof")
    public ResponseEntity<Map<String, Object>> attachProof(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long orderId,
            @RequestBody(required = false) Map<String, Object> body) {
        String proofUrl = body != null && body.get("proofImageUrl") != null ? String.valueOf(body.get("proofImageUrl")) : "";
        return ResponseEntity.ok(service.attachDeliveryProof(p, orderId, proofUrl));
    }
}

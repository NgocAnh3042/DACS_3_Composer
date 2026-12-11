package com.example.backend.finance;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API yêu cầu hoàn tiền (/api/refund-requests). */
@RestController
@RequestMapping("/api/refund-requests")
public class RefundController {
    private final RefundService service;

    public RefundController(RefundService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiEnvelope<List<Map<String, Object>>>> list(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long orderId) {
        return ResponseEntity.ok(ApiEnvelope.of(service.listRefundRequests(p, status, orderId)));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createManualRefundRequest(p, body));
    }

    @PatchMapping("/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> process(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.processRefundRequest(p, id, body));
    }
}

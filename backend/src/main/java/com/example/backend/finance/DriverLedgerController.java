package com.example.backend.finance;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API sổ đối soát & thu hộ COD shipper (/api/drivers/me/ledger, /api/drivers/ledger, /api/drivers/reconcile). */
@RestController
@RequestMapping("/api/drivers")
public class DriverLedgerController {
    private final DriverLedgerService service;

    public DriverLedgerController(DriverLedgerService service) {
        this.service = service;
    }

    @GetMapping("/me/ledger")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> myLedger(@AuthenticationPrincipal FirebasePrincipal p) {
        return ResponseEntity.ok(ApiEnvelope.of(service.getDriverLedgerReport(p, null)));
    }

    @GetMapping("/ledger")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> adminLedger(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam(required = false) Long driverId) {
        return ResponseEntity.ok(ApiEnvelope.of(service.getDriverLedgerReport(p, driverId)));
    }

    @PostMapping("/reconcile")
    public ResponseEntity<Map<String, Object>> reconcile(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestHeader(value = "Idempotency-Key", required = false) String headerIdemKey,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.recordAdminReconciliation(p, body, headerIdemKey));
    }
}

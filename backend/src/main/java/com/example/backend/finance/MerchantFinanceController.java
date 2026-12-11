package com.example.backend.finance;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.StoreCapabilityService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API tài chính & đối soát phía chủ quán (/api/stores/mine/finance, /settlements, /settlement-inquiries). */
@RestController
@RequestMapping("/api/stores/mine")
public class MerchantFinanceController {
    private final MerchantSettlementService service;
    private final StoreCapabilityService capabilityService;

    public MerchantFinanceController(MerchantSettlementService service, StoreCapabilityService capabilityService) {
        this.service = service;
        this.capabilityService = capabilityService;
    }

    @GetMapping("/finance")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> finance(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(service.getStoreFinanceOverview(p, storeId, from, to)));
    }

    @GetMapping("/settlements")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> settlements(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(service.listSettlements(p, storeId, status, limit, offset, storeId)));
    }

    @PostMapping("/settlement-inquiries")
    public ResponseEntity<Map<String, Object>> createInquiry(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createSettlementInquiry(p, storeId, body));
    }
}

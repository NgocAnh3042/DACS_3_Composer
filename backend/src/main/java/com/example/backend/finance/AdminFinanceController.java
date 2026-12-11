package com.example.backend.finance;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API quản trị tài chính nền tảng, chính sách phí, thỏa thuận hoa hồng và đối soát nhà hàng (/api/admin/* + /api/orders/{id}/finance). */
@RestController
@RequestMapping("/api")
public class AdminFinanceController {
    private final AdminFinanceService adminService;
    private final FinancialEngineService financialEngine;
    private final MerchantSettlementService settlementService;

    public AdminFinanceController(
            AdminFinanceService adminService,
            FinancialEngineService financialEngine,
            MerchantSettlementService settlementService) {
        this.adminService = adminService;
        this.financialEngine = financialEngine;
        this.settlementService = settlementService;
    }

    @GetMapping("/admin/finance/summary")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> summary(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam Map<String, String> query) {
        return ResponseEntity.ok(ApiEnvelope.of(adminService.getSummary(p, query)));
    }

    @GetMapping("/admin/finance/daily")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> daily(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam Map<String, String> query) {
        return ResponseEntity.ok(ApiEnvelope.of(adminService.getDailySeries(p, query)));
    }

    @GetMapping("/admin/finance/export-csv")
    public ResponseEntity<?> exportCsv(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam Map<String, String> query) {
        Map<String, Object> csvData = adminService.exportCsv(p, query);
        if ("raw".equalsIgnoreCase(query.getOrDefault("format", ""))) {
            String filename = String.valueOf(csvData.get("filename"));
            String csv = String.valueOf(csvData.get("csv"));
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                    .body(csv.getBytes(StandardCharsets.UTF_8));
        }
        return ResponseEntity.ok(ApiEnvelope.of(csvData));
    }

    @GetMapping({"/admin/finance/orders/{id:\\d+}", "/orders/{id:\\d+}/finance"})
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> orderFinance(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id) {
        return ResponseEntity.ok(ApiEnvelope.of(adminService.getOrderFinancialDetail(p, id)));
    }

    @PatchMapping("/admin/finance/orders/{id:\\d+}/payment-cost")
    public ResponseEntity<Map<String, Object>> patchPaymentCost(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        long costVnd = -1L;
        if (body != null && body.get("paymentProcessingCostVnd") != null) {
            costVnd = FinanceHelpers.asLong(body.get("paymentProcessingCostVnd"));
        } else if (body != null && body.get("costVnd") != null) {
            costVnd = FinanceHelpers.asLong(body.get("costVnd"));
        }
        String reason = body != null && body.get("reason") != null ? String.valueOf(body.get("reason")) : "";
        String refCode = body != null && body.get("referenceCode") != null ? String.valueOf(body.get("referenceCode")) : null;
        return ResponseEntity.ok(financialEngine.updateOrderPaymentProcessingCost(p, id, costVnd, reason, refCode));
    }

    @PostMapping("/admin/finance/orders/{id:\\d+}/payment-cost")
    public ResponseEntity<Map<String, Object>> postPaymentCost(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return patchPaymentCost(p, id, body);
    }

    @GetMapping("/admin/fee-policies")
    public ResponseEntity<ApiEnvelope<List<Map<String, Object>>>> listFeePolicies(@AuthenticationPrincipal FirebasePrincipal p) {
        return ResponseEntity.ok(ApiEnvelope.of(adminService.listFeePolicies(p)));
    }

    @PostMapping("/admin/fee-policies")
    public ResponseEntity<Map<String, Object>> createFeePolicy(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(adminService.createFeePolicy(p, body));
    }

    @PostMapping("/admin/fee-policies/{id:\\d+}/activate")
    public ResponseEntity<Map<String, Object>> activateFeePolicy(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(adminService.activateFeePolicy(p, id, body));
    }

    @GetMapping("/admin/stores/{id:\\d+}/commission-agreements")
    public ResponseEntity<ApiEnvelope<List<Map<String, Object>>>> listStoreAgreements(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id) {
        return ResponseEntity.ok(ApiEnvelope.of(adminService.listStoreAgreements(p, id)));
    }

    @PostMapping("/admin/stores/{id:\\d+}/commission-agreements")
    public ResponseEntity<Map<String, Object>> createStoreAgreement(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(adminService.createStoreAgreement(p, id, body));
    }

    @PostMapping("/admin/commission-agreements/{id:\\d+}/confirm")
    public ResponseEntity<Map<String, Object>> confirmStoreAgreement(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(adminService.confirmStoreAgreement(p, id, body));
    }

    @GetMapping("/admin/merchant-settlements")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> listMerchantSettlements(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return ResponseEntity.ok(ApiEnvelope.of(settlementService.listSettlements(p, storeId, status, limit, offset, null)));
    }

    @PostMapping("/admin/merchant-settlements")
    public ResponseEntity<Map<String, Object>> createOrClosePeriod(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(settlementService.createOrCloseSettlementPeriod(p, body));
    }

    @PostMapping("/admin/merchant-settlements/{id:\\d+}/payouts")
    public ResponseEntity<Map<String, Object>> recordOrReversePayout(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestHeader(value = "Idempotency-Key", required = false) String headerIdemKey,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(settlementService.recordOrReverseMerchantPayout(p, id, body, headerIdemKey));
    }
}

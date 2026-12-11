package com.example.backend.sellerops;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.MerchantVoucherRequest;
import com.example.backend.sellerops.SellerOpsDtos.MerchantVoucherView;
import com.example.backend.sellerops.SellerOpsDtos.PauseStoreRequest;
import com.example.backend.sellerops.SellerOpsDtos.StoreScheduleRequest;
import com.example.backend.sellerops.SellerOpsDtos.StoreStaffView;
import com.example.backend.sellerops.SellerOpsDtos.UpsertStaffRequest;
import com.example.backend.sellerops.SellerOpsDtos.WeeklyHourView;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API quản lý giờ mở cửa, tạm nghỉ nhận đơn, nhân sự và voucher riêng của quán (/api/stores/mine/*). */
@RestController
@RequestMapping("/api/stores/mine")
public class StoreOpsController {
    private final StoreOpsService storeOpsService;
    private final StoreCapabilityService capabilityService;

    public StoreOpsController(StoreOpsService storeOpsService, StoreCapabilityService capabilityService) {
        this.storeOpsService = storeOpsService;
        this.capabilityService = capabilityService;
    }

    @GetMapping("/hours")
    public ResponseEntity<ApiEnvelope<List<WeeklyHourView>>> hours(@AuthenticationPrincipal FirebasePrincipal p) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(storeOpsService.getStoreWeeklySchedule(storeId)));
    }

    @PutMapping("/hours")
    public ResponseEntity<ApiEnvelope<List<WeeklyHourView>>> putHours(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) StoreScheduleRequest req) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(storeOpsService.saveStoreSchedule(p, storeId, req)));
    }

    @PatchMapping("/hours")
    public ResponseEntity<ApiEnvelope<List<WeeklyHourView>>> patchHours(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) StoreScheduleRequest req) {
        return putHours(p, req);
    }

    @PostMapping("/hours")
    public ResponseEntity<ApiEnvelope<List<WeeklyHourView>>> postHours(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) StoreScheduleRequest req) {
        return putHours(p, req);
    }

    @PostMapping("/pause")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> pause(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) PauseStoreRequest req) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(storeOpsService.pauseStore(p, storeId, req)));
    }

    @GetMapping("/staff")
    public ResponseEntity<ApiEnvelope<List<StoreStaffView>>> listStaff(@AuthenticationPrincipal FirebasePrincipal p) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(storeOpsService.listStoreStaff(p, storeId)));
    }

    @PostMapping("/staff")
    public ResponseEntity<ApiEnvelope<List<StoreStaffView>>> upsertStaff(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) UpsertStaffRequest req) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(storeOpsService.upsertStoreStaff(p, storeId, req)));
    }

    @DeleteMapping("/staff/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> removeStaff(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id) {
        long storeId = capabilityService.requireActorStoreId(p);
        storeOpsService.removeStoreStaff(p, storeId, id);
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @GetMapping("/vouchers")
    public ResponseEntity<ApiEnvelope<List<MerchantVoucherView>>> listVouchers(@AuthenticationPrincipal FirebasePrincipal p) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(storeOpsService.listMerchantVouchers(p, storeId)));
    }

    @PostMapping("/vouchers")
    public ResponseEntity<Map<String, Object>> createVoucher(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) MerchantVoucherRequest req) {
        long storeId = capabilityService.requireActorStoreId(p);
        MerchantVoucherView created = storeOpsService.createMerchantVoucher(p, storeId, req);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", created.id());
        body.put("data", created);
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PatchMapping("/vouchers/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> patchVoucher(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) MerchantVoucherRequest req) {
        long storeId = capabilityService.requireActorStoreId(p);
        MerchantVoucherView updated = storeOpsService.updateMerchantVoucher(p, storeId, id, req);
        return ResponseEntity.ok(Map.of("ok", true, "data", updated));
    }

    @PutMapping("/vouchers/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> putVoucher(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) MerchantVoucherRequest req) {
        return patchVoucher(p, id, req);
    }

    @DeleteMapping("/vouchers/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> deleteVoucher(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id) {
        long storeId = capabilityService.requireActorStoreId(p);
        storeOpsService.deleteMerchantVoucher(p, storeId, id);
        return ResponseEntity.ok(Map.of("ok", true, "deletedId", Long.toString(id)));
    }
}

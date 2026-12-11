package com.example.backend.sellerops;

import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.BulkDishRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API thao tác hàng loạt và nhân bản món ăn (/api/dishes/bulk, /api/dishes/{id}/duplicate). */
@RestController
@RequestMapping("/api/dishes")
public class DishOpsController {
    private final DishOpsService service;

    public DishOpsController(DishOpsService service) {
        this.service = service;
    }

    @PostMapping("/bulk")
    public ResponseEntity<Map<String, Object>> bulk(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) BulkDishRequest req) {
        int count = service.bulkUpdate(p, req);
        return ResponseEntity.ok(Map.of("ok", true, "updatedCount", count));
    }

    @PostMapping("/{id:\\d+}/duplicate")
    public ResponseEntity<Map<String, Object>> duplicate(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.duplicateDish(p, id));
    }
}

package com.example.backend.sellerops;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.PlatformCategoryRequest;
import com.example.backend.sellerops.SellerOpsDtos.PlatformCategoryView;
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

/** API quản lý danh mục nền tảng (/api/platform-categories). */
@RestController
@RequestMapping("/api/platform-categories")
public class PlatformCategoryController {
    private final PlatformCategoryService service;

    public PlatformCategoryController(PlatformCategoryService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiEnvelope<List<PlatformCategoryView>>> list(@AuthenticationPrincipal FirebasePrincipal p) {
        return ResponseEntity.ok(ApiEnvelope.of(service.list(p)));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) PlatformCategoryRequest req) {
        PlatformCategoryView created = service.create(p, req);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", created.id());
        body.put("data", created);
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PatchMapping("/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> patch(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) PlatformCategoryRequest req) {
        PlatformCategoryView updated = service.update(p, id, req);
        return ResponseEntity.ok(Map.of("ok", true, "data", updated));
    }

    @PutMapping("/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> put(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) PlatformCategoryRequest req) {
        return patch(p, id, req);
    }

    @DeleteMapping("/{id:\\d+}")
    public ResponseEntity<Map<String, Object>> delete(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id) {
        service.delete(p, id);
        return ResponseEntity.ok(Map.of("ok", true, "deletedId", Long.toString(id)));
    }
}

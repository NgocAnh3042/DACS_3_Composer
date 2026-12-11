package com.example.backend.sellerops;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.OptionGroupRequest;
import com.example.backend.sellerops.SellerOpsDtos.OptionGroupView;
import com.example.backend.sellerops.SellerOpsDtos.SaveOptionGroupsRequest;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API quản lý nhóm tùy chọn món ăn (/api/dishes/{id}/option-groups). */
@RestController
@RequestMapping("/api/dishes/{id:\\d+}/option-groups")
public class DishOptionController {
    private final DishOptionService service;

    public DishOptionController(DishOptionService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiEnvelope<List<OptionGroupView>>> list(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestParam(defaultValue = "0") String includeUnavailable) {
        boolean inc = "1".equals(includeUnavailable) || "true".equalsIgnoreCase(includeUnavailable);
        return ResponseEntity.ok(ApiEnvelope.of(service.getDishOptionGroups(p, id, inc)));
    }

    @PutMapping
    public ResponseEntity<ApiEnvelope<List<OptionGroupView>>> put(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) SaveOptionGroupsRequest req) {
        List<OptionGroupRequest> groups = req != null ? req.optionGroups() : List.of();
        return ResponseEntity.ok(ApiEnvelope.of(service.saveDishOptionGroups(p, id, groups)));
    }

    @PostMapping
    public ResponseEntity<ApiEnvelope<List<OptionGroupView>>> post(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) SaveOptionGroupsRequest req) {
        return put(p, id, req);
    }

    @PatchMapping
    public ResponseEntity<ApiEnvelope<List<OptionGroupView>>> patch(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable long id,
            @RequestBody(required = false) SaveOptionGroupsRequest req) {
        return put(p, id, req);
    }
}

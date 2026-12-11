package com.example.backend.review;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.review.FavoriteService.FavoriteStoreItem;
import com.example.backend.review.FavoriteService.FavoriteToggleResponse;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/favorites")
public class FavoriteController {
    private final FavoriteService service;

    public FavoriteController(FavoriteService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiEnvelope<List<FavoriteStoreItem>>> list(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestParam(required = false) String lat,
            @RequestParam(required = false) String lng) {
        return ResponseEntity.ok(ApiEnvelope.of(service.list(principal, lat, lng)));
    }

    @PostMapping
    public ResponseEntity<FavoriteToggleResponse> add(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.add(principal, body));
    }

    @DeleteMapping("/{storeId:\\d+}")
    public ResponseEntity<FavoriteToggleResponse> remove(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long storeId) {
        return ResponseEntity.ok(service.remove(principal, storeId));
    }
}

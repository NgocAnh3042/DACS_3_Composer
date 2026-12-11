package com.example.backend.ai;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API quản lý tùy chọn cá nhân hóa AI (/api/ai/preferences). */
@RestController
@RequestMapping("/api/ai/preferences")
public class AiPreferencesController {
    private final AiPreferencesService service;

    public AiPreferencesController(AiPreferencesService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> get(@AuthenticationPrincipal FirebasePrincipal p) {
        return ResponseEntity.ok(ApiEnvelope.of(service.loadProfile(p)));
    }

    @PutMapping
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> put(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(ApiEnvelope.of(service.updatePreferences(p, body)));
    }

    @PatchMapping
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> patch(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        return put(p, body);
    }

    @PutMapping("/consent")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> consent(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(ApiEnvelope.of(service.updateConsent(p, body)));
    }

    @DeleteMapping("/{field}")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> deleteField(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable String field) {
        return ResponseEntity.ok(ApiEnvelope.of(service.deleteField(p, field)));
    }

    @DeleteMapping
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> clear(@AuthenticationPrincipal FirebasePrincipal p) {
        return ResponseEntity.ok(ApiEnvelope.of(service.clear(p)));
    }
}

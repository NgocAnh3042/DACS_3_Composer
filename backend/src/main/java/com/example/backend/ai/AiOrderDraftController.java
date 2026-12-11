package com.example.backend.ai;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API quản lý giỏ nháp đặt món AI (/api/ai/order-drafts/*). */
@RestController
@RequestMapping("/api/ai/order-drafts")
public class AiOrderDraftController {
    private final AiOrderDraftService service;

    public AiOrderDraftController(AiOrderDraftService service) {
        this.service = service;
    }

    @GetMapping("/active")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> active(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam(required = false) String conversationId) {
        return ResponseEntity.ok(ApiEnvelope.of(service.getActiveEnvelope(p, conversationId)));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> createOrAdd(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        AiOrderDraftService.DraftActionResult res = service.createOrAddDraft(p, body);
        Map<String, Object> payload = new LinkedHashMap<>();
        if (res.error() != null) {
            payload.put("error", res.error());
            payload.put("code", res.code());
        }
        payload.put("data", res.data());
        return ResponseEntity.status(res.status()).body(payload);
    }

    @PatchMapping("/{draftId}")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> patch(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable String draftId,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(ApiEnvelope.of(service.patchDraft(p, draftId, body)));
    }

    @PostMapping("/{draftId}/quote")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> quote(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable String draftId) {
        return ResponseEntity.ok(ApiEnvelope.of(service.quoteDraft(p, draftId)));
    }

    @PostMapping("/{draftId}/confirm")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> confirm(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable String draftId,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.status(201).body(ApiEnvelope.of(service.confirmDraft(p, draftId, body)));
    }

    @DeleteMapping("/{draftId}")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> delete(
            @AuthenticationPrincipal FirebasePrincipal p,
            @PathVariable String draftId) {
        return ResponseEntity.ok(ApiEnvelope.of(service.cancelDraft(p, draftId)));
    }
}

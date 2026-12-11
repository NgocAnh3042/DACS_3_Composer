package com.example.backend.sellerops;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API trợ lý vận hành quán (/api/stores/mine/copilot). */
@RestController
@RequestMapping("/api/stores/mine/copilot")
public class MerchantCopilotController {
    private final MerchantCopilotService copilotService;
    private final StoreCapabilityService capabilityService;

    public MerchantCopilotController(
            MerchantCopilotService copilotService,
            StoreCapabilityService capabilityService) {
        this.copilotService = copilotService;
        this.capabilityService = capabilityService;
    }

    @GetMapping
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> report(@AuthenticationPrincipal FirebasePrincipal p) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(copilotService.getStoreCopilotReport(p, storeId)));
    }

    @PostMapping({"", "/reply-draft"})
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> replyDraft(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        long storeId = capabilityService.requireActorStoreId(p);
        return ResponseEntity.ok(ApiEnvelope.of(copilotService.generateReplyDrafts(p, storeId, body)));
    }
}

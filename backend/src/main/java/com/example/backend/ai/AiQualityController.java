package com.example.backend.ai;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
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

/** API phản hồi chất lượng AI & báo cáo chỉ số (/api/ai/feedback, /api/ai/metrics). */
@RestController
@RequestMapping("/api/ai")
public class AiQualityController {
    private final AiQualityService service;

    public AiQualityController(AiQualityService service) {
        this.service = service;
    }

    @PostMapping("/feedback")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> feedback(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiEnvelope.of(service.submitFeedback(p, body)));
    }

    @GetMapping("/metrics")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> metrics(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestParam(required = false) Integer days) {
        return ResponseEntity.ok(ApiEnvelope.of(service.report(p, days)));
    }
}

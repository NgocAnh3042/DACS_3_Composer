package com.example.backend.ai;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API trợ lý tư vấn món ăn AI & đặt món hội thoại (/api/ai/meal-advisor). */
@RestController
@RequestMapping("/api/ai")
public class MealAdvisorController {
    private final MealAdvisorService service;

    public MealAdvisorController(MealAdvisorService service) {
        this.service = service;
    }

    @PostMapping("/meal-advisor")
    public ResponseEntity<ApiEnvelope<Map<String, Object>>> advise(
            @AuthenticationPrincipal FirebasePrincipal p,
            @RequestBody(required = false) Map<String, Object> body) {
        MealAdvisorService.AdvisorResult res = service.advise(p, body);
        String timing = String.format(Locale.US, "app;dur=%.2f, llm;dur=%.2f", res.totalMs(), res.providerMs());
        return ResponseEntity.ok()
                .header("Server-Timing", timing)
                .body(ApiEnvelope.of(res.data()));
    }
}

package com.example.backend.recommendation;

import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.recommendation.RecommendationDtos.PreferencesDto;
import com.example.backend.recommendation.RecommendationDtos.RecommendationsResponseDto;
import com.example.backend.recommendation.RecommendationDtos.SearchHistoryItemDto;
import com.example.backend.recommendation.RecommendationDtos.SearchRecordResultDto;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class RecommendationController {
    private final SearchHistoryService historyService;
    private final RecommendationService recommendationService;

    public RecommendationController(SearchHistoryService historyService, RecommendationService recommendationService) {
        this.historyService = historyService;
        this.recommendationService = recommendationService;
    }

    public record DataSuccessResponse<T>(boolean success, T data) { }
    public record DeletedCountResponse(boolean success, int deleted) { }
    public record DeletedFlagResponse(boolean success, boolean deleted) { }

    @GetMapping("/search/history")
    public ResponseEntity<DataSuccessResponse<List<SearchHistoryItemDto>>> listHistory(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestParam(required = false) Integer limit) {
        return ResponseEntity.ok(new DataSuccessResponse<>(true, historyService.list(principal, limit)));
    }

    @PostMapping("/search/history")
    public ResponseEntity<DataSuccessResponse<SearchRecordResultDto>> recordHistory(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestBody(required = false) Map<String, Object> body) {
        SearchRecordResultDto result = historyService.record(principal, body);
        if (principal != null && principal.userId() != null) {
            recommendationService.invalidateUserCache(principal.userId());
        }
        return ResponseEntity.status(result.recorded() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(new DataSuccessResponse<>(true, result));
    }

    @DeleteMapping("/search/history")
    public ResponseEntity<DeletedCountResponse> clearHistory(@AuthenticationPrincipal FirebasePrincipal principal) {
        int deleted = historyService.clear(principal);
        if (principal != null && principal.userId() != null) {
            recommendationService.invalidateUserCache(principal.userId());
        }
        return ResponseEntity.ok(new DeletedCountResponse(true, deleted));
    }

    @DeleteMapping("/search/history/{id}")
    public ResponseEntity<DeletedFlagResponse> deleteHistoryItem(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable String id) {
        boolean deleted = historyService.deleteItem(principal, id);
        if (deleted && principal != null && principal.userId() != null) {
            recommendationService.invalidateUserCache(principal.userId());
        }
        return ResponseEntity.ok(new DeletedFlagResponse(true, deleted));
    }

    @GetMapping("/recommendations/personalized")
    public ResponseEntity<RecommendationsResponseDto> personalized(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestParam(required = false) Integer limit) {
        long startedNs = System.nanoTime();
        RecommendationsResponseDto body = recommendationService.recommend(principal, limit);
        double elapsedMs = Math.round(((System.nanoTime() - startedNs) / 1_000_000.0) * 10.0) / 10.0;
        return ResponseEntity.ok()
                .header("Server-Timing", "rec;dur=" + elapsedMs)
                .body(body);
    }

    @GetMapping("/recommendations/preferences")
    public ResponseEntity<DataSuccessResponse<PreferencesDto>> getPreferences(
            @AuthenticationPrincipal FirebasePrincipal principal) {
        return ResponseEntity.ok(new DataSuccessResponse<>(true, historyService.getPreferences(principal)));
    }

    @RequestMapping(value = "/recommendations/preferences", method = {RequestMethod.PATCH, RequestMethod.PUT})
    public ResponseEntity<DataSuccessResponse<PreferencesDto>> updatePreferences(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestBody(required = false) Map<String, Object> body) {
        PreferencesDto updated = historyService.updatePreferences(principal, body);
        if (principal != null && principal.userId() != null) {
            recommendationService.invalidateUserCache(principal.userId());
        }
        return ResponseEntity.ok(new DataSuccessResponse<>(true, updated));
    }
}

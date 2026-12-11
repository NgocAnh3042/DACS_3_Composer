package com.example.backend.review;

import com.example.backend.api.ApiEnvelope;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.review.ReviewDtos.DishReviewsBundleDto;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ReviewController {
    private final ReviewService service;

    public ReviewController(ReviewService service) {
        this.service = service;
    }

    @GetMapping("/dishes/{dishId:\\d+}/reviews")
    public ResponseEntity<ApiEnvelope<DishReviewsBundleDto>> dishReviews(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long dishId) {
        return ResponseEntity.ok(ApiEnvelope.of(service.getDishReviewsAndEligibility(principal, dishId)));
    }

    @PostMapping("/dishes/{dishId:\\d+}/reviews")
    public ResponseEntity<Object> createDishReview(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long dishId,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createDishReview(principal, dishId, body));
    }

    @PatchMapping("/dishes/{dishId:\\d+}/reviews/{reviewId:\\d+}")
    public ResponseEntity<Object> updateDishReview(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long dishId,
            @PathVariable long reviewId,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.updateReview(principal, reviewId, body, true));
    }

    @GetMapping("/reviews")
    public ResponseEntity<ApiEnvelope<List<?>>> listReviews(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestParam(required = false) String dishId,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String driverId,
            @RequestParam(required = false) String restaurantId,
            @RequestParam(required = false) String orderId,
            @RequestParam(required = false) String moderationStatus) {
        return ResponseEntity.ok(ApiEnvelope.of(
                service.listReviews(principal, dishId, scope, driverId, restaurantId, orderId, moderationStatus)));
    }

    @PostMapping("/reviews")
    public ResponseEntity<Object> createReview(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createReview(principal, body));
    }

    @PatchMapping("/reviews/{id:\\d+}")
    public ResponseEntity<Object> updateReview(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(service.updateReview(principal, id, body, false));
    }

    @PostMapping("/reviews/{id:\\d+}/reply")
    public ResponseEntity<Object> replyReview(
            @AuthenticationPrincipal FirebasePrincipal principal,
            @PathVariable long id,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> normalized = new java.util.LinkedHashMap<>();
        if (body != null) {
            normalized.putAll(body);
            if (!normalized.containsKey("sellerReply") && normalized.containsKey("reply")) {
                normalized.put("sellerReply", normalized.get("reply"));
            }
        }
        return ResponseEntity.ok(service.updateReview(principal, id, normalized, false));
    }
}

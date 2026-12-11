package com.example.backend.recommendation;

import java.util.List;

public final class RecommendationDtos {
    private RecommendationDtos() { }

    public record SearchHistoryItemDto(
            String id,
            String query,
            String normalizedQuery,
            String searchedAt) { }

    public record SearchRecordResultDto(
            boolean recorded,
            String reason,
            String id,
            String normalizedQuery) { }

    public record PreferencesDto(
            long userId,
            boolean searchPersonalizationEnabled,
            int retentionDays,
            String updatedAt) { }

    public record RecommendedDishDto(
            String id,
            long foodId,
            String name,
            String foodName,
            double price,
            String imageUrl,
            String category,
            String description,
            boolean available,
            String restaurantId,
            String restaurantName,
            Double score) { }

    public record RecommendationsResponseDto(
            boolean success,
            String type,
            String title,
            List<RecommendedDishDto> data) { }
}

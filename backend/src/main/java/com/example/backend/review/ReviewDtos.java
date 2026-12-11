package com.example.backend.review;

import java.util.List;

public final class ReviewDtos {
    private ReviewDtos() { }

    public record EligibleOrderDto(String orderId, String orderCode, String completedAt) { }

    public record DishReviewItemDto(
            String id,
            String reviewType,
            String orderId,
            String orderCode,
            String dishId,
            String dishName,
            String storeId,
            String customerName,
            String customerAvatar,
            int rating,
            int storeRating,
            String comment,
            List<String> images,
            String sellerReply,
            String sellerRepliedAt,
            String moderationStatus,
            String createdAt) { }

    public record DishReviewsBundleDto(
            String dishId,
            String dishName,
            String storeId,
            double ratingAvg,
            int ratingCount,
            boolean canReview,
            int alreadyReviewedCompletedCount,
            List<EligibleOrderDto> eligibleOrders,
            List<DishReviewItemDto> reviews) { }

    public record ReviewListItemDto(
            String id,
            String reviewType,
            String orderId,
            String orderCode,
            String dishId,
            String dishName,
            String storeId,
            String storeName,
            String customerName,
            String customerAvatar,
            int rating,
            int storeRating,
            Integer driverRating,
            String comment,
            String driverComment,
            List<String> images,
            String sellerReply,
            String sellerRepliedAt,
            String moderationStatus,
            String moderationNote,
            String createdAt) { }

    public record CreateOrderReviewResponse(
            boolean ok,
            String id,
            int dishReviewsCount,
            Double storeRatingAvg,
            Integer storeRatingCount,
            Double driverRatingAvg,
            Integer driverRatingCount) { }

    public record CreateDishReviewResponse(
            boolean ok,
            String id,
            String orderId,
            String dishId,
            double dishRatingAvg,
            int dishRatingCount,
            double storeRatingAvg,
            int storeRatingCount) { }

    public record SellerReplyResponse(boolean ok, String sellerReply) { }

    public record ModerationResponse(boolean ok, String moderationStatus) { }
}

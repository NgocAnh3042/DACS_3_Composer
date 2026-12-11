package com.example.backend.catalog;

public record DishListDto(
        String id,
        String name,
        double price,
        String imageUrl,
        String category,
        String description,
        boolean available,
        String restaurantId,
        // Các trường bổ sung phục vụ hiển thị giá gốc, đánh giá và tên quán trên web
        Double originalPrice,
        Double ratingAvg,
        Integer ratingCount,
        String storeName) { }

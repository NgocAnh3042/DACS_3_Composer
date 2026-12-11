package com.example.backend.catalog;

import java.util.List;

public record DishDetailDto(
        String id,
        String name,
        double price,
        String imageUrl,
        String category,
        String description,
        boolean available,
        String restaurantId,
        String restaurantName,
        String restaurantAddress,
        String restaurantLogo,
        Boolean restaurantOpen,
        Double ratingAvg,
        Integer ratingCount,
        // Danh sách nhóm tùy chọn/topping của món ăn
        List<DishOptionGroupDto> optionGroups) {

    public record DishOptionDto(
            String id,
            String groupId,
            String name,
            double extraPrice,
            boolean available,
            int sortOrder) { }

    public record DishOptionGroupDto(
            String id,
            String name,
            int minSelect,
            int maxSelect,
            boolean required,
            int sortOrder,
            List<DishOptionDto> options) { }
}

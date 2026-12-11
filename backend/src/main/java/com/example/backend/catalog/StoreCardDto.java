package com.example.backend.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record StoreCardDto(
        String id, String name, double rating, String address, String deliveryTime, String distance,
        Double distanceKm, double shippingFee, String description, String coverImage, String avatarUrl,
        String email, String phone, String openTime, String closeTime, Double latitude, Double longitude,
        // Trạng thái mở/đóng cửa bổ sung cho danh sách cửa hàng
        boolean isOpen) { }

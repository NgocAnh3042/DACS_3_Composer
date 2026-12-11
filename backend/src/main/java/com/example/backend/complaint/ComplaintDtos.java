package com.example.backend.complaint;

import java.util.List;

public final class ComplaintDtos {
    private ComplaintDtos() { }

    public record ComplaintLogDto(
            String id,
            String actorName,
            String actorRole,
            String action,
            String fromStatus,
            String toStatus,
            String message,
            List<String> attachments,
            String createdAt) { }

    public record ComplaintDto(
            String id,
            String code,
            String orderId,
            String orderCode,
            String orderStatus,
            String paymentMethod,
            String paymentStatus,
            double orderTotalAmount,
            String customerId,
            String customerName,
            String customerPhone,
            String storeId,
            String storeName,
            String assignedAdminId,
            String assignedAdminName,
            String conversationId,
            String category,
            String categoryLabel,
            String title,
            String description,
            List<String> images,
            String status,
            String resolutionType,
            String resolutionNote,
            int reopenedCount,
            String createdAt,
            String updatedAt,
            List<ComplaintLogDto> logs) { }

    public record CreateComplaintResponse(String id, ComplaintDto data) { }
}

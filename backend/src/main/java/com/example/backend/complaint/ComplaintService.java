package com.example.backend.complaint;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.complaint.ComplaintDtos.ComplaintDto;
import com.example.backend.notification.FcmNotificationEvent;
import com.example.backend.review.StoreOperationalHelper;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ComplaintService {
    private static final int MAX_REOPENS = 2;
    private static final long REOPEN_WINDOW_SECONDS = 7L * 86400L;
    private static final Set<String> ALLOWED_ACTIONS = Set.of("assign", "respond", "resolve", "close", "reopen");
    private static final Set<String> RESOLUTION_TYPES = Set.of("explanation", "voucher_compensation", "refund_requested", "rejected", "other");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ComplaintRepository repo;
    private final ApplicationEventPublisher events;

    public ComplaintService(ComplaintRepository repo, ApplicationEventPublisher events) {
        this.repo = repo;
        this.events = events;
    }

    public record CreateResult(ComplaintDto dto, boolean idempotentReplay) { }

    @Transactional
    public CreateResult create(FirebasePrincipal principal, Map<String, Object> input, String headerIdemKey) {
        if (principal == null || !"customer".equals(principal.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CUSTOMER_ONLY",
                    "Chỉ khách hàng sở hữu đơn hàng được gửi khiếu nại.");
        }
        long customerId = requireUserId(principal);
        Map<String, Object> safeInput = input == null ? Map.of() : input;
        long orderId = parsePositiveLong(safeInput.get("orderId"));
        String category = stringOrEmpty(safeInput.get("category")).toLowerCase(Locale.ROOT);
        if (!ComplaintRepository.isAllowedCategory(category)) {
            category = "other";
        }

        String titleInput = stringOrEmpty(safeInput.get("title"));
        String title = truncate(titleInput.isEmpty() ? ComplaintRepository.categoryLabel(category) : titleInput, 180);
        String description = truncate(stringOrEmpty(
                safeInput.get("description") != null ? safeInput.get("description") : safeInput.get("content")), 3000);
        if (orderId <= 0 || description.length() < 8) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_COMPLAINT_INPUT",
                    "Vui lòng chọn đơn hàng và nhập nội dung chi tiết (tối thiểu 8 ký tự).");
        }

        Object rawImages = safeInput.containsKey("images") ? safeInput.get("images") : safeInput.get("imageUrls");
        List<String> images = StoreOperationalHelper.validateImageUrls(rawImages);
        String idemKey = normalizeIdemKey(safeInput.get("idempotencyKey"), headerIdemKey);

        ComplaintRepository.OrderContext order = repo.findOrderContext(orderId);
        if (order == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
        }
        if (order.customerId() != customerId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ORDER_OWNERSHIP_REQUIRED",
                    "Bạn không thể gửi khiếu nại cho đơn hàng của người khác.");
        }

        if (idemKey != null) {
            Long existingId = repo.findByIdempotencyKey(customerId, idemKey);
            if (existingId != null) {
                return new CreateResult(repo.findComplaintById(existingId), true);
            }
        } else {
            Timestamp cutoff = Timestamp.from(Instant.now().minusSeconds(120));
            Long recentDupId = repo.findRecentDuplicate(customerId, orderId, category, cutoff);
            if (recentDupId != null) {
                return new CreateResult(repo.findComplaintById(recentDupId), true);
            }
        }

        String complaintCode = generateComplaintCode();
        String chatSummary = "[Khiếu nại #" + complaintCode + " — " + title + "] " + description;
        Long convId = repo.ensureSupportConversation(orderId, customerId, chatSummary, images.isEmpty() ? null : images.get(0));

        long complaintId;
        try {
            complaintId = repo.insertComplaint(complaintCode, orderId, customerId, order.storeId(), convId,
                    idemKey, category, title, description, repo.toJson(images));
        } catch (DataIntegrityViolationException exception) {
            if (idemKey != null) {
                Long raceId = repo.findByIdempotencyKey(customerId, idemKey);
                if (raceId != null) {
                    return new CreateResult(repo.findComplaintById(raceId), true);
                }
            }
            throw exception;
        }

        repo.insertLog(complaintId, customerId, "customer", "created", null, "open", description,
                images.isEmpty() ? null : repo.toJson(images));

        List<Long> adminIds = repo.activeAdminIds();
        if (!adminIds.isEmpty()) {
            String notifTitle = "Khiếu nại mới #" + complaintCode;
            String notifBody = "Đơn #" + order.code() + ": " + title;
            for (Long adminId : adminIds) {
                repo.addComplaintNotification(adminId, orderId, notifTitle, notifBody);
            }
            events.publishEvent(new FcmNotificationEvent(adminIds, "complaint", notifTitle, notifBody, orderId));
        }

        return new CreateResult(repo.findComplaintById(complaintId), false);
    }

    public List<ComplaintDto> list(FirebasePrincipal viewer, String statusFilter, String catFilter,
            String assignedTo, String orderIdParam, String q) {
        String role = viewer == null ? "customer" : viewer.databaseRole();
        long viewerId = requireUserId(viewer);
        if ("driver".equals(role)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Tài khoản tài xế không có quyền truy cập hồ sơ khiếu nại khách hàng.");
        }

        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        where.add("1=1");

        if ("customer".equals(role)) {
            where.add("c.customer_id = ?");
            params.add(viewerId);
        } else if ("seller".equals(role)) {
            where.add("EXISTS (SELECT 1 FROM stores sx JOIN merchants mx ON mx.id = sx.merchant_id WHERE sx.id = c.store_id AND mx.owner_user_id = ?)");
            params.add(viewerId);
        }

        String st = statusFilter == null ? "" : statusFilter.trim().toLowerCase(Locale.ROOT);
        if (!st.isEmpty() && !"all".equals(st)) {
            if ("active".equals(st)) {
                where.add("c.status IN ('open', 'in_review', 'responded', 'reopened')");
            } else {
                where.add("c.status = ?");
                params.add(st);
            }
        }

        String cat = catFilter == null ? "" : catFilter.trim().toLowerCase(Locale.ROOT);
        if (!cat.isEmpty() && !"all".equals(cat)) {
            where.add("c.category = ?");
            params.add(cat);
        }

        if ("admin".equals(role) && assignedTo != null && !assignedTo.isBlank()) {
            String assignClean = assignedTo.trim();
            if ("me".equals(assignClean)) {
                where.add("c.assigned_admin_id = ?");
                params.add(viewerId);
            } else if ("unassigned".equals(assignClean)) {
                where.add("c.assigned_admin_id IS NULL");
            } else if (assignClean.matches("\\d+")) {
                where.add("c.assigned_admin_id = ?");
                params.add(Long.parseLong(assignClean));
            }
        }

        long orderId = parsePositiveLong(orderIdParam);
        if (orderId > 0) {
            where.add("c.order_id = ?");
            params.add(orderId);
        }

        String search = q == null ? "" : q.trim();
        if (!search.isEmpty()) {
            where.add("(c.code LIKE ? OR o.code LIKE ? OR c.title LIKE ? OR c.description LIKE ? OR cu.name LIKE ? OR s.name LIKE ?)");
            String like = "%" + search + "%";
            for (int i = 0; i < 6; i++) params.add(like);
        }

        return repo.listComplaints(String.join(" AND ", where), params);
    }

    public ComplaintDto getById(FirebasePrincipal viewer, long complaintId) {
        ComplaintDto dto = repo.findComplaintById(complaintId);
        if (dto == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COMPLAINT_NOT_FOUND", "Không tìm thấy hồ sơ khiếu nại.");
        }
        String role = viewer == null ? "customer" : viewer.databaseRole();
        long viewerId = requireUserId(viewer);
        if ("customer".equals(role) && !Long.toString(viewerId).equals(dto.customerId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Bạn không được xem khiếu nại của tài khoản khác.");
        }
        if ("seller".equals(role)) {
            long storeId = Long.parseLong(dto.storeId());
            if (!repo.sellerOwnsStore(storeId, viewerId)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                        "Bạn không được xem khiếu nại của cửa hàng khác.");
            }
        }
        if ("driver".equals(role)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Không có quyền xem khiếu nại này.");
        }
        return dto;
    }

    @Transactional
    public ComplaintDto update(FirebasePrincipal actor, long complaintId, Map<String, Object> input) {
        Map<String, Object> safeInput = input == null ? Map.of() : input;
        String action = stringOrEmpty(safeInput.get("action")).toLowerCase(Locale.ROOT);
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_COMPLAINT_ACTION",
                    "Thao tác xử lý khiếu nại không hợp lệ.");
        }

        String role = actor == null ? "customer" : actor.databaseRole();
        long actorId = requireUserId(actor);

        ComplaintRepository.LockedComplaint comp = repo.lockComplaint(complaintId);
        if (comp == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COMPLAINT_NOT_FOUND", "Không tìm thấy khiếu nại.");
        }

        boolean isAdmin = "admin".equals(role);
        boolean isOwnerCustomer = "customer".equals(role) && comp.customerId() == actorId;
        if (!isAdmin && !isOwnerCustomer) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Bạn không có quyền thao tác trên khiếu nại này.");
        }

        String fromStatus = comp.status();
        String toStatus = fromStatus;
        String message = truncate(stringOrEmpty(
                safeInput.get("message") != null ? safeInput.get("message") : safeInput.get("note")), 2000);
        String notifyTitle = null;
        String notifyBody = null;

        switch (action) {
            case "assign" -> {
                if (!isAdmin) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED",
                            "Chỉ quản trị viên được phân công người xử lý khiếu nại.");
                }
                long assigneeId = parsePositiveLong(safeInput.get("assignedAdminId"));
                if (assigneeId <= 0) assigneeId = actorId;
                toStatus = "open".equals(fromStatus) ? "in_review" : fromStatus;
                repo.updateAssign(complaintId, assigneeId, toStatus);
                if (message.isEmpty()) {
                    message = "Đã phân công quản trị viên tiếp nhận xử lý.";
                }
            }
            case "respond" -> {
                if ("closed".equals(fromStatus)) {
                    throw new ApiException(HttpStatus.CONFLICT, "COMPLAINT_CLOSED",
                            "Khiếu nại đã đóng. Hãy mở lại khiếu nại nếu cần bổ sung thông tin.");
                }
                if (message.length() < 2) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "MESSAGE_REQUIRED",
                            "Vui lòng nhập nội dung phản hồi.");
                }
                toStatus = isAdmin ? "responded" : ("responded".equals(fromStatus) ? "in_review" : fromStatus);
                Long assignIfNull = (isAdmin && comp.assignedAdminId() == null) ? actorId : null;
                repo.updateRespond(complaintId, toStatus, assignIfNull);
                if (comp.conversationId() != null) {
                    String prefix = "[" + (isAdmin ? "Phản hồi CSKH" : "Khách hàng") + " #" + comp.code() + "] ";
                    repo.appendSupportMessage(comp.conversationId(), actorId, prefix + message);
                }
                if (isAdmin) {
                    notifyTitle = "Phản hồi khiếu nại #" + comp.code();
                    notifyBody = truncate(message, 180);
                }
            }
            case "resolve" -> {
                if (!isAdmin) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED",
                            "Chỉ quản trị viên được ghi kết quả xử lý khiếu nại.");
                }
                if (message.length() < 5) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "RESOLUTION_NOTE_REQUIRED",
                            "Vui lòng nhập kết quả giải quyết (tối thiểu 5 ký tự).");
                }
                String resType = stringOrEmpty(safeInput.get("resolutionType")).toLowerCase(Locale.ROOT);
                if (resType.isEmpty()) resType = "explanation";
                if (!RESOLUTION_TYPES.contains(resType)) resType = "other";
                boolean closeNow = isTruthy(safeInput.get("closeImmediately"));
                toStatus = closeNow ? "closed" : "resolved";
                repo.updateResolve(complaintId, toStatus, resType, truncate(message, 600), actorId, closeNow);
                if ("refund_requested".equals(resType) && "paid".equals(comp.paymentStatus())) {
                    repo.ensureRefundRequest(comp.orderId(), comp.customerId(), actorId, comp.totalAmount(),
                            "[Từ khiếu nại #" + comp.code() + "] " + message);
                }
                notifyTitle = "Kết quả xử lý khiếu nại #" + comp.code();
                notifyBody = truncate(message, 180);
            }
            case "close" -> {
                if ("closed".equals(fromStatus)) {
                    return getById(actor, complaintId);
                }
                if (!isAdmin && !Set.of("resolved", "responded", "open").contains(fromStatus)) {
                    throw new ApiException(HttpStatus.CONFLICT, "CANNOT_CLOSE_COMPLAINT",
                            "Chưa thể đóng khiếu nại ở trạng thái hiện tại.");
                }
                toStatus = "closed";
                repo.updateClose(complaintId);
                if (message.isEmpty()) {
                    message = isAdmin ? "Quản trị viên đã đóng hồ sơ khiếu nại." : "Khách hàng xác nhận đóng khiếu nại.";
                }
            }
            case "reopen" -> {
                if (!Set.of("resolved", "closed").contains(fromStatus)) {
                    throw new ApiException(HttpStatus.CONFLICT, "COMPLAINT_ALREADY_OPEN",
                            "Khiếu nại vẫn đang mở xử lý.");
                }
                if (message.length() < 5) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "REOPEN_REASON_REQUIRED",
                            "Vui lòng nhập lý do mở lại khiếu nại (tối thiểu 5 ký tự).");
                }
                if (!isAdmin && comp.reopenedCount() >= MAX_REOPENS) {
                    throw new ApiException(HttpStatus.CONFLICT, "REOPEN_LIMIT_REACHED",
                            "Khiếu nại chỉ được mở lại tối đa " + MAX_REOPENS + " lần.");
                }
                Instant refTime = comp.closedAt() != null ? comp.closedAt().toInstant()
                        : (comp.resolvedAt() != null ? comp.resolvedAt().toInstant() : Instant.now());
                if (!isAdmin && Instant.now().getEpochSecond() - refTime.getEpochSecond() > REOPEN_WINDOW_SECONDS) {
                    throw new ApiException(HttpStatus.CONFLICT, "REOPEN_WINDOW_EXPIRED",
                            "Đã quá thời hạn 7 ngày kể từ khi kết thúc khiếu nại.");
                }
                toStatus = "reopened";
                repo.updateReopen(complaintId);
            }
        }

        repo.insertLog(complaintId, actorId, role, action, fromStatus, toStatus, message, null);

        if (notifyTitle != null) {
            repo.addComplaintNotification(comp.customerId(), comp.orderId(), notifyTitle, notifyBody);
            events.publishEvent(new FcmNotificationEvent(List.of(comp.customerId()),
                    "complaint", notifyTitle, notifyBody, comp.orderId()));
        }

        return getById(actor, complaintId);
    }

    private static String generateComplaintCode() {
        byte[] bytes = new byte[3];
        RANDOM.nextBytes(bytes);
        StringBuilder hex = new StringBuilder(6);
        for (byte b : bytes) hex.append(String.format("%02X", b));
        String datePart = ZonedDateTime.now(StoreOperationalHelper.VN_ZONE).format(DateTimeFormatter.ofPattern("yyMMdd"));
        return "KN" + datePart + hex;
    }

    private static String normalizeIdemKey(Object bodyKey, String headerKey) {
        String raw = stringOrEmpty(bodyKey);
        if (raw.isEmpty() && headerKey != null) raw = headerKey.trim();
        return raw.isEmpty() ? null : truncate(raw, 120);
    }

    private static boolean isTruthy(Object raw) {
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Number n) return n.intValue() != 0;
        if (raw instanceof String s) return "true".equalsIgnoreCase(s.trim()) || "1".equals(s.trim());
        return false;
    }

    private static long requireUserId(FirebasePrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ tài khoản");
        }
        return principal.userId();
    }

    private static String stringOrEmpty(Object raw) {
        return raw == null ? "" : raw.toString().trim();
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static long parsePositiveLong(Object raw) {
        if (raw == null) return 0;
        try {
            long val = Long.parseLong(raw.toString().trim());
            return val > 0 ? val : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}

package com.example.backend.complaint;

import com.example.backend.complaint.ComplaintDtos.ComplaintDto;
import com.example.backend.complaint.ComplaintDtos.ComplaintLogDto;
import com.example.backend.review.StoreOperationalHelper;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class ComplaintRepository {
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() { };
    private static final Map<String, String> CATEGORY_LABELS = Map.of(
            "missing_item", "Thiếu món / thiếu phần",
            "wrong_item", "Giao sai món / sai tùy chọn",
            "food_quality", "Chất lượng món ăn / vệ sinh",
            "late_delivery", "Giao hàng trễ giờ",
            "driver_behavior", "Thái độ / quy trình tài xế",
            "payment_issue", "Thanh toán / trừ tiền sai",
            "other", "Vấn đề khác");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ComplaintRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record OrderContext(long id, String code, long customerId, long storeId, String status, String paymentStatus) { }

    public record LockedComplaint(
            long id,
            String code,
            long orderId,
            String orderCode,
            long customerId,
            Long assignedAdminId,
            Long conversationId,
            String status,
            String paymentStatus,
            double totalAmount,
            int reopenedCount,
            Timestamp resolvedAt,
            Timestamp closedAt) { }

    public static String categoryLabel(String category) {
        return CATEGORY_LABELS.getOrDefault(category, "Khiếu nại đơn hàng");
    }

    public static boolean isAllowedCategory(String category) {
        return CATEGORY_LABELS.containsKey(category);
    }

    public OrderContext findOrderContext(long orderId) {
        return jdbc.query(
                "SELECT id, code, customer_id, store_id, status, payment_status FROM orders WHERE id = ? LIMIT 1",
                rs -> rs.next() ? new OrderContext(rs.getLong("id"), nonNull(rs.getString("code")),
                        rs.getLong("customer_id"), rs.getLong("store_id"),
                        nonNull(rs.getString("status")), nonNull(rs.getString("payment_status"))) : null,
                orderId);
    }

    public Long findByIdempotencyKey(long customerId, String idemKey) {
        return jdbc.query(
                "SELECT id FROM complaints WHERE customer_id = ? AND idempotency_key = ? LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null,
                customerId, idemKey);
    }

    public Long findRecentDuplicate(long customerId, long orderId, String category, Timestamp cutoff) {
        return jdbc.query(
                "SELECT id FROM complaints WHERE customer_id = ? AND order_id = ? AND category = ? "
                        + "AND status IN ('open', 'in_review', 'reopened') AND created_at >= ? ORDER BY id DESC LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null,
                customerId, orderId, category, cutoff);
    }

    public Long ensureSupportConversation(long orderId, long customerId, String chatSummary, String firstImageUrl) {
        Long convId = jdbc.query(
                "SELECT id FROM conversations WHERE order_id = ? AND type = 'support' ORDER BY id DESC LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, orderId);
        if (convId == null) {
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO conversations (order_id, type, created_by, status, created_at, updated_at) "
                                + "VALUES (?, 'support', ?, 'open', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                        new String[] { "id" });
                ps.setLong(1, orderId);
                ps.setLong(2, customerId);
                return ps;
            }, kh);
            convId = kh.getKey().longValue();
        }
        ensureParticipant(convId, customerId);
        jdbc.update(
                "INSERT INTO messages (conversation_id, sender_user_id, message_type, content, image_url, is_delivered, created_at) "
                        + "VALUES (?, ?, 'text', ?, ?, TRUE, CURRENT_TIMESTAMP)",
                convId, customerId, chatSummary, firstImageUrl);
        jdbc.update("UPDATE conversations SET updated_at = CURRENT_TIMESTAMP WHERE id = ?", convId);
        return convId;
    }

    public void ensureParticipant(long conversationId, long userId) {
        Integer found = jdbc.query(
                "SELECT 1 FROM conversation_participants WHERE conversation_id = ? AND user_id = ? LIMIT 1",
                rs -> rs.next() ? 1 : null, conversationId, userId);
        if (found == null) {
            jdbc.update("INSERT INTO conversation_participants (conversation_id, user_id, joined_at) VALUES (?, ?, CURRENT_TIMESTAMP)",
                    conversationId, userId);
        }
    }

    public void appendSupportMessage(long conversationId, long senderId, String content) {
        ensureParticipant(conversationId, senderId);
        jdbc.update(
                "INSERT INTO messages (conversation_id, sender_user_id, message_type, content, is_delivered, created_at) "
                        + "VALUES (?, ?, 'text', ?, TRUE, CURRENT_TIMESTAMP)",
                conversationId, senderId, content);
        jdbc.update("UPDATE conversations SET updated_at = CURRENT_TIMESTAMP WHERE id = ?", conversationId);
    }

    public long insertComplaint(String code, long orderId, long customerId, long storeId, Long conversationId,
            String idempotencyKey, String category, String title, String description, String imagesJson) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO complaints (code, order_id, customer_id, store_id, conversation_id, idempotency_key, category, title, description, images_json, status, reopened_count, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'open', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    new String[] { "id" });
            ps.setString(1, code);
            ps.setLong(2, orderId);
            ps.setLong(3, customerId);
            ps.setLong(4, storeId);
            if (conversationId != null) ps.setLong(5, conversationId); else ps.setNull(5, java.sql.Types.BIGINT);
            if (idempotencyKey != null) ps.setString(6, idempotencyKey); else ps.setNull(6, java.sql.Types.VARCHAR);
            ps.setString(7, category);
            ps.setString(8, title);
            ps.setString(9, description);
            ps.setString(10, imagesJson);
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public void insertLog(long complaintId, long actorUserId, String actorRole, String action,
            String fromStatus, String toStatus, String message, String attachmentsJson) {
        jdbc.update(
                "INSERT INTO complaint_logs (complaint_id, actor_user_id, actor_role, action, from_status, to_status, message, attachments_json, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                complaintId, actorUserId, actorRole, action, fromStatus, toStatus, message, attachmentsJson);
    }

    public List<Long> activeAdminIds() {
        return jdbc.query("SELECT id FROM users WHERE role = 'admin' AND status = 'active' AND deleted_at IS NULL LIMIT 20",
                (rs, n) -> rs.getLong(1));
    }

    public void addComplaintNotification(long userId, long orderId, String title, String body) {
        jdbc.update("INSERT INTO notifications(user_id, type, title, body, related_order_id) VALUES (?, 'complaint', ?, ?, ?)",
                userId, title, body, orderId);
    }

    public List<ComplaintDto> listComplaints(String whereClause, List<Object> params) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.*, o.code AS order_code, o.status AS order_status, o.payment_method, o.payment_status, "
                        + "o.total_amount, cu.name AS customer_name, cu.phone AS customer_phone, "
                        + "s.name AS store_name, adm.name AS assigned_admin_name "
                        + "FROM complaints c "
                        + "JOIN orders o ON o.id = c.order_id "
                        + "JOIN users cu ON cu.id = c.customer_id "
                        + "JOIN stores s ON s.id = c.store_id "
                        + "LEFT JOIN users adm ON adm.id = c.assigned_admin_id "
                        + "WHERE " + whereClause + " ORDER BY c.updated_at DESC, c.id DESC LIMIT 200",
                params.toArray());
        if (rows.isEmpty()) return List.of();

        List<Long> ids = rows.stream().map(r -> ((Number) r.get("id")).longValue()).toList();
        Map<Long, List<ComplaintLogDto>> logsMap = loadLogs(ids);
        List<ComplaintDto> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            long cid = ((Number) r.get("id")).longValue();
            out.add(mapDto(r, logsMap.getOrDefault(cid, List.of())));
        }
        return out;
    }

    public ComplaintDto findComplaintById(long complaintId) {
        List<ComplaintDto> list = listComplaints("c.id = ?", List.of(complaintId));
        return list.isEmpty() ? null : list.get(0);
    }

    public boolean sellerOwnsStore(long storeId, long userId) {
        Integer found = jdbc.query(
                "SELECT 1 FROM stores s JOIN merchants m ON m.id = s.merchant_id WHERE s.id = ? AND m.owner_user_id = ? LIMIT 1",
                rs -> rs.next() ? 1 : null, storeId, userId);
        return found != null;
    }

    public LockedComplaint lockComplaint(long complaintId) {
        return jdbc.query(
                "SELECT c.*, o.code AS order_code, o.payment_status, o.total_amount "
                        + "FROM complaints c JOIN orders o ON o.id = c.order_id WHERE c.id = ? FOR UPDATE",
                rs -> rs.next() ? new LockedComplaint(
                        rs.getLong("id"),
                        nonNull(rs.getString("code")),
                        rs.getLong("order_id"),
                        nonNull(rs.getString("order_code")),
                        rs.getLong("customer_id"),
                        rs.getObject("assigned_admin_id") != null ? rs.getLong("assigned_admin_id") : null,
                        rs.getObject("conversation_id") != null ? rs.getLong("conversation_id") : null,
                        nonNull(rs.getString("status")),
                        nonNull(rs.getString("payment_status")),
                        rs.getDouble("total_amount"),
                        rs.getInt("reopened_count"),
                        rs.getTimestamp("resolved_at"),
                        rs.getTimestamp("closed_at")) : null,
                complaintId);
    }

    public void updateAssign(long complaintId, long assigneeId, String toStatus) {
        jdbc.update("UPDATE complaints SET assigned_admin_id = ?, status = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                assigneeId, toStatus, complaintId);
    }

    public void updateRespond(long complaintId, String toStatus, Long assignIfNull) {
        if (assignIfNull != null) {
            jdbc.update("UPDATE complaints SET status = ?, assigned_admin_id = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                    toStatus, assignIfNull, complaintId);
        } else {
            jdbc.update("UPDATE complaints SET status = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                    toStatus, complaintId);
        }
    }

    public void updateResolve(long complaintId, String toStatus, String resType, String resNote, long adminId, boolean closeNow) {
        jdbc.update(
                "UPDATE complaints SET status = ?, resolution_type = ?, resolution_note = ?, "
                        + "assigned_admin_id = COALESCE(assigned_admin_id, ?), "
                        + "resolved_at = CURRENT_TIMESTAMP, closed_at = " + (closeNow ? "CURRENT_TIMESTAMP" : "NULL") + ", "
                        + "updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                toStatus, resType, resNote, adminId, complaintId);
    }

    public void updateClose(long complaintId) {
        jdbc.update("UPDATE complaints SET status = 'closed', closed_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                complaintId);
    }

    public void updateReopen(long complaintId) {
        jdbc.update("UPDATE complaints SET status = 'reopened', reopened_count = reopened_count + 1, closed_at = NULL, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                complaintId);
    }

    public void ensureRefundRequest(long orderId, long customerId, long requestedByUserId, double amount, String reason) {
        Long existing = jdbc.query(
                "SELECT id FROM refund_requests WHERE order_id = ? ORDER BY id DESC LIMIT 1 FOR UPDATE",
                rs -> rs.next() ? rs.getLong(1) : null, orderId);
        if (existing != null) return;

        String cleanReason = reason == null || reason.isBlank()
                ? "Đơn đã thanh toán bị hủy — chờ đối soát hoàn tiền"
                : (reason.length() > 500 ? reason.substring(0, 500) : reason);
        double safeAmount = Math.round(Math.max(0.0, amount) * 100.0) / 100.0;

        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO refund_requests (order_id, payment_id, customer_id, requested_by_user_id, amount, reason, trigger_source, status, created_at, updated_at) "
                            + "VALUES (?, NULL, ?, ?, ?, ?, 'manual_admin', 'pending_review', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    new String[] { "id" });
            ps.setLong(1, orderId);
            ps.setLong(2, customerId);
            ps.setLong(3, requestedByUserId);
            ps.setDouble(4, safeAmount);
            ps.setString(5, cleanReason);
            return ps;
        }, kh);
        long reqId = kh.getKey().longValue();

        jdbc.update(
                "INSERT INTO refund_request_logs (refund_request_id, actor_user_id, from_status, to_status, note, created_at) "
                        + "VALUES (?, ?, NULL, 'pending_review', ?, CURRENT_TIMESTAMP)",
                reqId, requestedByUserId, "[manual_admin] " + cleanReason);
    }

    public String toJson(List<String> items) {
        return json.writeValueAsString(items == null ? List.of() : items);
    }

    private Map<Long, List<ComplaintLogDto>> loadLogs(List<Long> complaintIds) {
        String marks = String.join(",", Collections.nCopies(complaintIds.size(), "?"));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT cl.*, u.name AS actor_name FROM complaint_logs cl "
                        + "LEFT JOIN users u ON u.id = cl.actor_user_id "
                        + "WHERE cl.complaint_id IN (" + marks + ") ORDER BY cl.created_at ASC, cl.id ASC",
                complaintIds.toArray());
        Map<Long, List<ComplaintLogDto>> map = new LinkedHashMap<>();
        for (Map<String, Object> l : rows) {
            long cid = ((Number) l.get("complaint_id")).longValue();
            map.computeIfAbsent(cid, ignored -> new ArrayList<>()).add(new ComplaintLogDto(
                    Long.toString(((Number) l.get("id")).longValue()),
                    strOrDefault(l.get("actor_name"), "Hệ thống"),
                    strOrDefault(l.get("actor_role"), "").toUpperCase(Locale.ROOT),
                    strOrDefault(l.get("action"), "").toUpperCase(Locale.ROOT),
                    l.get("from_status") != null ? l.get("from_status").toString().toUpperCase(Locale.ROOT) : null,
                    strOrDefault(l.get("to_status"), "").toUpperCase(Locale.ROOT),
                    strOrDefault(l.get("message"), ""),
                    parseImages(l.get("attachments_json")),
                    formatRowDate(l.get("created_at"))));
        }
        return map;
    }

    private ComplaintDto mapDto(Map<String, Object> r, List<ComplaintLogDto> logs) {
        String cat = strOrDefault(r.get("category"), "other").toLowerCase(Locale.ROOT);
        long orderId = ((Number) r.get("order_id")).longValue();
        String orderCode = strOrDefault(r.get("order_code"), "FH" + orderId);
        return new ComplaintDto(
                Long.toString(((Number) r.get("id")).longValue()),
                strOrDefault(r.get("code"), ""),
                Long.toString(orderId),
                orderCode.isEmpty() ? ("FH" + orderId) : orderCode,
                strOrDefault(r.get("order_status"), "").toUpperCase(Locale.ROOT),
                strOrDefault(r.get("payment_method"), "").toUpperCase(Locale.ROOT),
                strOrDefault(r.get("payment_status"), "").toUpperCase(Locale.ROOT),
                r.get("total_amount") instanceof Number n ? n.doubleValue() : 0.0,
                Long.toString(((Number) r.get("customer_id")).longValue()),
                strOrDefault(r.get("customer_name"), ""),
                strOrDefault(r.get("customer_phone"), ""),
                Long.toString(((Number) r.get("store_id")).longValue()),
                strOrDefault(r.get("store_name"), ""),
                r.get("assigned_admin_id") instanceof Number n ? Long.toString(n.longValue()) : null,
                r.get("assigned_admin_name") != null ? r.get("assigned_admin_name").toString() : null,
                r.get("conversation_id") instanceof Number n ? Long.toString(n.longValue()) : null,
                cat.toUpperCase(Locale.ROOT),
                categoryLabel(cat),
                strOrDefault(r.get("title"), ""),
                strOrDefault(r.get("description"), ""),
                parseImages(r.get("images_json")),
                strOrDefault(r.get("status"), "").toUpperCase(Locale.ROOT),
                r.get("resolution_type") != null ? r.get("resolution_type").toString().toUpperCase(Locale.ROOT) : null,
                r.get("resolution_note") != null ? r.get("resolution_note").toString() : null,
                r.get("reopened_count") instanceof Number n ? n.intValue() : 0,
                formatRowDate(r.get("created_at")),
                formatRowDate(r.get("updated_at")),
                logs);
    }

    private List<String> parseImages(Object raw) {
        if (raw == null) return List.of();
        String s = raw.toString();
        if (s.isBlank()) return List.of();
        try {
            List<String> parsed = json.readValue(s, STRING_LIST);
            return parsed == null ? List.of() : parsed;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static String formatRowDate(Object raw) {
        if (raw == null) return "";
        if (raw instanceof Timestamp ts) return StoreOperationalHelper.formatTimestamp(ts);
        if (raw instanceof Instant inst) {
            return StoreOperationalHelper.formatTimestamp(Timestamp.from(inst));
        }
        return raw.toString();
    }

    private static String strOrDefault(Object raw, String fallback) {
        return raw == null ? fallback : raw.toString();
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}

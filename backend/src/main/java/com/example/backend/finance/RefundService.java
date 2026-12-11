package com.example.backend.finance;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.notification.FcmNotificationEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Service quản lý yêu cầu hoàn tiền (port PaymentRefundService.php). */
@Service
public class RefundService {
    private final JdbcTemplate jdbc;
    private final FinancialEngineService financialEngine;
    private final ApplicationEventPublisher events;
    private final ObjectMapper objectMapper;

    public RefundService(
            JdbcTemplate jdbc,
            FinancialEngineService financialEngine,
            ApplicationEventPublisher events,
            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.financialEngine = financialEngine;
        this.events = events;
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> listRefundRequests(FirebasePrincipal p, String statusFilter, Long orderIdFilter) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập", "UNAUTHORIZED");
        }
        boolean isAdmin = "admin".equals(p.databaseRole());
        if (!isAdmin && !"customer".equals(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền xem danh sách yêu cầu hoàn tiền.", "FORBIDDEN");
        }

        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        where.add("1=1");
        if (!isAdmin) {
            where.add("rr.customer_id = ?");
            params.add(p.userId());
        }
        if (statusFilter != null && !statusFilter.isBlank() && !"all".equalsIgnoreCase(statusFilter)) {
            where.add("rr.status = ?");
            params.add(statusFilter.trim().toLowerCase(Locale.ROOT));
        }
        if (orderIdFilter != null && orderIdFilter > 0) {
            where.add("rr.order_id = ?");
            params.add(orderIdFilter);
        }

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT rr.*, o.code AS order_code, o.status AS order_status, o.payment_method, o.payment_status,
                       p.gateway_txn_id, p.payment_link_id, u.name AS customer_name, u.phone AS customer_phone,
                       s.name AS store_name, proc.name AS processed_by_name
                FROM refund_requests rr
                JOIN orders o ON o.id = rr.order_id
                LEFT JOIN payments p ON p.id = rr.payment_id
                JOIN users u ON u.id = rr.customer_id
                JOIN stores s ON s.id = o.store_id
                LEFT JOIN users proc ON proc.id = rr.processed_by_user_id
                WHERE \s""" + String.join(" AND ", where) + """
                 ORDER BY CASE rr.status
                     WHEN 'pending_review' THEN 1
                     WHEN 'approved' THEN 2
                     WHEN 'refunded' THEN 3
                     WHEN 'rejected' THEN 4
                     ELSE 5 END, rr.created_at DESC, rr.id DESC
                LIMIT 200
                """, params.toArray());
        if (rows.isEmpty()) {
            return List.of();
        }

        List<Long> reqIds = rows.stream().map(r -> FinanceHelpers.asLong(r.get("id"))).toList();
        String marks = reqIds.stream().map(id -> "?").collect(Collectors.joining(","));
        List<Map<String, Object>> logRows = jdbc.queryForList("""
                SELECT rl.*, u.name AS actor_name
                FROM refund_request_logs rl
                LEFT JOIN users u ON u.id = rl.actor_user_id
                WHERE rl.refund_request_id IN (""" + marks + ") ORDER BY rl.created_at ASC, rl.id ASC",
                reqIds.toArray());

        Map<Long, List<Map<String, Object>>> logsByReq = new LinkedHashMap<>();
        for (Map<String, Object> l : logRows) {
            long rid = FinanceHelpers.asLong(l.get("refund_request_id"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(l.get("id")));
            item.put("actorName", l.get("actor_name") != null ? String.valueOf(l.get("actor_name")) : "Hệ thống");
            item.put("fromStatus", l.get("from_status") != null ? FinanceHelpers.upper(l.get("from_status")) : null);
            item.put("toStatus", FinanceHelpers.upper(l.get("to_status")));
            item.put("note", FinanceHelpers.str(l.get("note")));
            item.put("referenceCode", FinanceHelpers.nullableStr(l.get("reference_code")));
            item.put("createdAt", FinanceHelpers.fmtObjDt(l.get("created_at")));
            logsByReq.computeIfAbsent(rid, k -> new ArrayList<>()).add(item);
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            long rid = FinanceHelpers.asLong(r.get("id"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", Long.toString(rid));
            item.put("orderId", FinanceHelpers.str(r.get("order_id")));
            item.put("orderCode", FinanceHelpers.str(r.get("order_code")));
            item.put("orderStatus", FinanceHelpers.upper(r.get("order_status")));
            item.put("paymentId", FinanceHelpers.nullableStr(r.get("payment_id")));
            item.put("paymentMethod", FinanceHelpers.upper(r.get("payment_method")));
            item.put("paymentStatus", FinanceHelpers.upper(r.get("payment_status")));
            item.put("gatewayTxnId", FinanceHelpers.nullableStr(r.get("gateway_txn_id")));
            item.put("paymentLinkId", FinanceHelpers.nullableStr(r.get("payment_link_id")));
            item.put("customerName", FinanceHelpers.str(r.get("customer_name")));
            item.put("customerPhone", FinanceHelpers.str(r.get("customer_phone")));
            item.put("storeName", FinanceHelpers.str(r.get("store_name")));
            item.put("amount", FinanceHelpers.asDouble(r.get("amount")));
            item.put("reason", FinanceHelpers.str(r.get("reason")));
            item.put("triggerSource", FinanceHelpers.str(r.get("trigger_source")));
            item.put("status", FinanceHelpers.upper(r.get("status")));
            item.put("refundReference", FinanceHelpers.nullableStr(r.get("refund_reference")));
            item.put("resolutionNote", FinanceHelpers.nullableStr(r.get("resolution_note")));
            item.put("processedByName", FinanceHelpers.nullableStr(r.get("processed_by_name")));
            item.put("processedAt", FinanceHelpers.fmtObjDt(r.get("processed_at")));
            item.put("createdAt", FinanceHelpers.fmtObjDt(r.get("created_at")));
            item.put("updatedAt", FinanceHelpers.fmtObjDt(r.get("updated_at")));
            item.put("logs", logsByReq.getOrDefault(rid, List.of()));
            out.add(item);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> createManualRefundRequest(FirebasePrincipal p, Map<String, Object> input) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập", "UNAUTHORIZED");
        }
        long orderId = input != null && input.get("orderId") != null ? FinanceHelpers.asLong(input.get("orderId")) : 0L;
        String reason = input != null && input.get("reason") != null ? String.valueOf(input.get("reason")).trim() : "";
        if (orderId <= 0 || reason.length() < 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng cung cấp mã đơn hàng và lý do yêu cầu hoàn tiền (tối thiểu 5 ký tự).",
                    "INVALID_REFUND_REQUEST");
        }

        List<Map<String, Object>> ordRows = jdbc.queryForList("""
                SELECT o.id, o.customer_id, o.status, o.payment_status, o.total_amount, p.id AS payment_id, p.status AS p_status
                FROM orders o
                LEFT JOIN payments p ON p.order_id = o.id
                WHERE o.id = ?
                ORDER BY p.id DESC
                LIMIT 1
                """, orderId);
        if (ordRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn hàng.", "ORDER_NOT_FOUND");
        }
        Map<String, Object> ord = ordRows.getFirst();
        boolean isAdmin = "admin".equals(p.databaseRole());
        long customerId = FinanceHelpers.asLong(ord.get("customer_id"));
        if (!isAdmin && (!"customer".equals(p.databaseRole()) || customerId != p.userId())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn chỉ có thể tạo yêu cầu hoàn tiền cho đơn hàng của chính mình.", "FORBIDDEN");
        }

        String oPayStatus = FinanceHelpers.str(ord.get("payment_status")).toLowerCase(Locale.ROOT);
        String pStatus = FinanceHelpers.str(ord.get("p_status")).toLowerCase(Locale.ROOT);
        if ("refunded".equals(oPayStatus) || "refunded".equals(pStatus)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Đơn hàng này đã được ghi nhận hoàn tiền trước đó.", "ALREADY_REFUNDED");
        }
        if (!"paid".equals(oPayStatus) && !"paid".equals(pStatus)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Đơn hàng chưa có giao dịch thanh toán thành công để yêu cầu hoàn tiền.", "ORDER_NOT_PAID");
        }

        double totalAmount = FinanceHelpers.asDouble(ord.get("total_amount"));
        double requestedAmount = (input.get("amount") != null && !String.valueOf(input.get("amount")).isBlank())
                ? BigDecimal.valueOf(FinanceHelpers.asDouble(input.get("amount"))).setScale(2, RoundingMode.HALF_UP).doubleValue()
                : totalAmount;

        Map<String, Object> prevInfo = jdbc.queryForMap("""
                SELECT COALESCE(SUM(amount), 0) AS ref_sum, COUNT(*) AS cnt
                FROM refund_requests
                WHERE order_id = ? AND status IN ('pending_review', 'approved', 'refunded')
                """, orderId);
        double prevSum = FinanceHelpers.asDouble(prevInfo.get("ref_sum"));
        long prevCnt = FinanceHelpers.asLong(prevInfo.get("cnt"));
        double maxRemaining = Math.max(0.0, Math.round((totalAmount - prevSum) * 100.0) / 100.0);

        if (requestedAmount <= 0 || requestedAmount > maxRemaining + 0.01) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Số tiền yêu cầu hoàn (" + FinanceHelpers.formatVnd(Math.round(requestedAmount))
                            + ") vượt quá mức tối đa còn lại (" + FinanceHelpers.formatVnd(Math.round(maxRemaining)) + ").",
                    "REFUND_EXCEEDS_PAID_AMOUNT");
        }

        Long paymentId = (prevCnt == 0 && ord.get("payment_id") != null) ? FinanceHelpers.asLong(ord.get("payment_id")) : null;
        String src = isAdmin ? "manual_admin" : "customer_request";
        String safeReason = reason.length() > 500 ? reason.substring(0, 500) : reason;
        Timestamp nowTs = Timestamp.valueOf(FinanceHelpers.nowVn());

        if (paymentId != null) {
            List<Long> existing = jdbc.query(
                    "SELECT id FROM refund_requests WHERE order_id = ? AND payment_id = ? LIMIT 1",
                    (rs, n) -> rs.getLong(1), orderId, paymentId);
            if (!existing.isEmpty()) {
                return Map.of("id", Long.toString(existing.getFirst()), "status", "PENDING_REVIEW", "amount", requestedAmount);
            }
        }

        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO refund_requests
                     (order_id, payment_id, customer_id, requested_by_user_id, amount, reason, trigger_source, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'pending_review', ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, orderId);
            if (paymentId == null) ps.setNull(2, Types.BIGINT); else ps.setLong(2, paymentId);
            ps.setLong(3, customerId);
            ps.setLong(4, p.userId());
            ps.setBigDecimal(5, BigDecimal.valueOf(requestedAmount).setScale(2, RoundingMode.HALF_UP));
            ps.setString(6, safeReason);
            ps.setString(7, src);
            ps.setTimestamp(8, nowTs);
            ps.setTimestamp(9, nowTs);
            return ps;
        }, kh);
        long reqId = kh.getKey().longValue();

        String logNote = "[" + src + "] " + (safeReason.length() > 480 ? safeReason.substring(0, 480) : safeReason);
        jdbc.update("""
                INSERT INTO refund_request_logs(refund_request_id, actor_user_id, from_status, to_status, note, created_at)
                VALUES (?, ?, NULL, 'pending_review', ?, ?)
                """, reqId, p.userId(), logNote, nowTs);

        return Map.of("id", Long.toString(reqId), "status", "PENDING_REVIEW", "amount", requestedAmount);
    }

    @Transactional
    public Map<String, Object> processRefundRequest(FirebasePrincipal p, long refundRequestId, Map<String, Object> input) {
        if (p == null || !"admin".equals(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ quản trị viên được phép duyệt và xác nhận hoàn tiền.", "ADMIN_REQUIRED");
        }
        String targetStatus = input != null && input.get("status") != null
                ? String.valueOf(input.get("status")).trim().toLowerCase(Locale.ROOT) : "";
        if (!Set.of("approved", "refunded", "rejected").contains(targetStatus)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Trạng thái xử lý hoàn tiền không hợp lệ (chỉ nhận APPROVED, REFUNDED hoặc REJECTED).",
                    "INVALID_REFUND_STATUS");
        }
        String note = input != null && input.get("note") != null ? String.valueOf(input.get("note")).trim() : "";
        if (note.length() > 500) note = note.substring(0, 500);
        String reference = input != null && input.get("refundReference") != null
                ? String.valueOf(input.get("refundReference")).trim() : "";
        if (reference.length() > 180) reference = reference.substring(0, 180);

        if (note.length() < 3) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Quản trị viên bắt buộc nhập ghi chú xử lý hoàn tiền.", "NOTE_REQUIRED");
        }
        if ("refunded".equals(targetStatus) && reference.length() < 3) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Chỉ được đánh dấu Hoàn tiền thành công khi nhập Mã giao dịch / Bằng chứng hoàn tiền hợp lệ.",
                    "REFUND_PROOF_REQUIRED");
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);

        List<Map<String, Object>> rRows = jdbc.queryForList(
                "SELECT * FROM refund_requests WHERE id = ? FOR UPDATE", refundRequestId);
        if (rRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND,
                    "Không tìm thấy yêu cầu hoàn tiền.", "REFUND_REQUEST_NOT_FOUND");
        }
        Map<String, Object> req = rRows.getFirst();
        String fromStatus = FinanceHelpers.str(req.get("status")).toLowerCase(Locale.ROOT);
        if (fromStatus.equals(targetStatus)) {
            return Map.of("ok", true, "noop", true, "status", targetStatus.toUpperCase(Locale.ROOT));
        }
        if ("refunded".equals(fromStatus) || "rejected".equals(fromStatus)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Yêu cầu hoàn tiền đã kết thúc ở trạng thái " + fromStatus.toUpperCase(Locale.ROOT) + ", không thể ghi đè.",
                    "REFUND_REQUEST_FINALIZED");
        }

        long orderId = FinanceHelpers.asLong(req.get("order_id"));
        List<Map<String, Object>> ordRows = jdbc.queryForList(
                "SELECT id, code, status, payment_status, store_id, total_amount FROM orders WHERE id = ? FOR UPDATE",
                orderId);
        if (ordRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn hàng liên quan.", "ORDER_NOT_FOUND");
        }
        Map<String, Object> order = ordRows.getFirst();
        String orderCode = FinanceHelpers.str(order.get("code"));
        long storeId = FinanceHelpers.asLong(order.get("store_id"));
        long customerId = FinanceHelpers.asLong(req.get("customer_id"));
        long refundAmountVnd = input.get("amountVnd") != null
                ? FinanceHelpers.asLong(input.get("amountVnd"))
                : FinanceHelpers.asLong(req.get("amount"));

        if ("refunded".equals(targetStatus)) {
            if (!"paid".equalsIgnoreCase(FinanceHelpers.str(order.get("payment_status")))) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Đơn hàng chưa ở trạng thái Đã thanh toán nên không thể xác nhận hoàn tiền.", "ORDER_NOT_PAID");
            }
            Map<String, Object> allocationSummary = financialEngine.recordVerifiedRefundAllocation(
                    refundRequestId, orderId, orderCode, storeId, refundAmountVnd,
                    FinanceHelpers.str(order.get("status")), input, reference, p.userId(), now);

            if ("FULL".equals(allocationSummary.get("refundScope"))) {
                jdbc.update("UPDATE orders SET payment_status = 'refunded', updated_at = ? WHERE id = ?", nowTs, orderId);
                if (req.get("payment_id") != null) {
                    jdbc.update("UPDATE payments SET status = 'refunded', updated_at = ? WHERE id = ?",
                            nowTs, FinanceHelpers.asLong(req.get("payment_id")));
                } else {
                    jdbc.update("UPDATE payments SET status = 'refunded', updated_at = ? WHERE order_id = ? AND status = 'paid'",
                            nowTs, orderId);
                }
            }
            jdbc.update("""
                    INSERT INTO order_status_logs(order_id, status, note, actor_user_id, created_at)
                    VALUES (?, 'refunded', ?, ?, ?)
                    """, orderId,
                    "[Admin hoàn tiền " + FinanceHelpers.formatVnd(refundAmountVnd) + "] Mã tham chiếu: " + reference + " — " + note,
                    p.userId(), nowTs);
        }

        String updatedRef = !reference.isEmpty() ? reference : FinanceHelpers.nullableStr(req.get("refund_reference"));
        jdbc.update("""
                UPDATE refund_requests
                SET amount = ?, status = ?, refund_reference = ?,
                    resolution_note = ?, processed_by_user_id = ?, processed_at = ?, updated_at = ?
                WHERE id = ?
                """, BigDecimal.valueOf(refundAmountVnd).setScale(2, RoundingMode.HALF_UP),
                targetStatus, updatedRef, note, p.userId(), nowTs, nowTs, refundRequestId);

        jdbc.update("""
                INSERT INTO refund_request_logs(refund_request_id, actor_user_id, from_status, to_status, note, reference_code, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, refundRequestId, p.userId(), fromStatus, targetStatus, note, reference.isEmpty() ? null : reference, nowTs);

        String detailsJson = toJsonSafe(Map.of(
                "refundRequestId", refundRequestId,
                "orderId", orderId,
                "from", fromStatus,
                "to", targetStatus,
                "reference", reference));
        jdbc.update("""
                INSERT INTO activity_logs(actor_user_id, store_id, type, title, description, details)
                VALUES (?, ?, 'refund_processing', ?, ?, ?)
                """, p.userId(), storeId,
                "Cập nhật hoàn tiền đơn #" + orderCode + " → " + targetStatus.toUpperCase(Locale.ROOT),
                note, detailsJson);

        if ("refunded".equals(targetStatus)) {
            String title = "Đã hoàn tiền đơn hàng #" + orderCode;
            String body = "Yêu cầu hoàn tiền đơn #" + orderCode + " đã hoàn tất (Mã GD: " + reference + ").";
            jdbc.update("INSERT INTO notifications(user_id, type, title, body, related_order_id) VALUES (?, 'payment', ?, ?, ?)",
                    customerId, title, body, orderId);
            events.publishEvent(new FcmNotificationEvent(List.of(customerId), "payment", title, body, orderId));
        } else if ("rejected".equals(targetStatus)) {
            String title = "Kết quả kiểm tra hoàn tiền đơn #" + orderCode;
            String body = "Yêu cầu hoàn tiền đơn #" + orderCode + " đã được phản hồi: " + note;
            jdbc.update("INSERT INTO notifications(user_id, type, title, body, related_order_id) VALUES (?, 'payment', ?, ?, ?)",
                    customerId, title, body, orderId);
            events.publishEvent(new FcmNotificationEvent(List.of(customerId), "payment", title, body, orderId));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("status", targetStatus.toUpperCase(Locale.ROOT));
        out.put("refundReference", reference.isEmpty() ? null : reference);
        return out;
    }

    private String toJsonSafe(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return String.valueOf(obj);
        }
    }
}

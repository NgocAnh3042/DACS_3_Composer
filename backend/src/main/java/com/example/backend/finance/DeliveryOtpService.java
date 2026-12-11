package com.example.backend.finance;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.notification.FcmNotificationEvent;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Service cấp mã OTP xác nhận giao hàng và đính kèm ảnh bằng chứng giao hàng (POD). */
@Service
public class DeliveryOtpService {
    private static final Logger log = LoggerFactory.getLogger(DeliveryOtpService.class);
    private static final int OTP_TTL_SECONDS = 21600; // 6 giờ
    private static final SecureRandom RNG = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final String otpSecret;

    public DeliveryOtpService(
            JdbcTemplate jdbc,
            ApplicationEventPublisher events,
            @Value("${foodhub.otp.secret:}") String configuredOtpSecret) {
        this.jdbc = jdbc;
        this.events = events;
        this.otpSecret = configuredOtpSecret != null ? configuredOtpSecret.trim() : "";
        if (this.otpSecret.isEmpty()) {
            log.warn("OTP_SECRET is not configured; delivery OTP endpoints will return 503 until OTP_SECRET is set.");
        }
    }

    @Transactional
    public Map<String, Object> issueDeliveryOtp(FirebasePrincipal p, long orderId) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Yêu cầu đăng nhập");
        }
        if (otpSecret.isEmpty()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OTP_SECRET_UNCONFIGURED",
                    "Chức năng OTP giao hàng chưa được cấu hình OTP_SECRET trên máy chủ.");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT o.id, o.code, o.status, o.customer_id, de.driver_id, dr.user_id AS driver_user_id
                FROM orders o
                JOIN deliveries de ON de.order_id = o.id
                LEFT JOIN drivers dr ON dr.id = de.driver_id
                WHERE o.id = ? LIMIT 1
                """, orderId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn hàng.", "ORDER_NOT_FOUND");
        }
        Map<String, Object> ord = rows.getFirst();
        long customerId = FinanceHelpers.asLong(ord.get("customer_id"));
        Long driverUserId = ord.get("driver_user_id") != null ? FinanceHelpers.asLong(ord.get("driver_user_id")) : null;

        boolean isCustomer = customerId == p.userId();
        boolean isAssignedDriver = driverUserId != null && driverUserId.equals(p.userId());
        boolean isAdmin = "admin".equals(p.databaseRole());
        if (!isCustomer && !isAssignedDriver && !isAdmin) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền yêu cầu mã OTP của đơn hàng này.", "FORBIDDEN");
        }
        String status = FinanceHelpers.str(ord.get("status")).toLowerCase(Locale.ROOT);
        if (!"accepted".equals(status) && !"shipping".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Chỉ cấp mã xác nhận OTP khi đơn đang trên đường giao.", "INVALID_OTP_STATE");
        }

        String otp = String.format(Locale.ROOT, "%06d", RNG.nextInt(1_000_000));
        String hash = hmacSha256(orderId + ":" + otp, otpSecret);
        LocalDateTime exp = FinanceHelpers.nowVn().plusSeconds(OTP_TTL_SECONDS);
        String expStr = FinanceHelpers.fmtDt(exp);

        jdbc.update("""
                UPDATE deliveries
                SET otp_hash = ?, otp_expires_at = ?, otp_attempts = 0, otp_verified_at = NULL
                WHERE order_id = ?
                """, hash, Timestamp.valueOf(exp), orderId);

        String code = FinanceHelpers.str(ord.get("code"));
        String title = "Mã xác nhận nhận hàng #" + code;
        String body = "Đưa mã OTP " + otp + " cho tài xế khi bạn đã nhận đủ món (hiệu lực đến "
                + exp.format(FinanceHelpers.HH_MM) + ").";
        jdbc.update("""
                INSERT INTO notifications(user_id, type, title, body, related_order_id)
                VALUES(?, 'delivery_otp', ?, ?, ?)
                """, customerId, title, body, orderId);
        events.publishEvent(new FcmNotificationEvent(List.of(customerId), "delivery_otp", title, body, orderId));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("expiresAt", expStr);
        if (isCustomer) {
            out.put("otp", otp);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> attachDeliveryProof(FirebasePrincipal p, long orderId, String rawProofUrl) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập", "UNAUTHORIZED");
        }
        String proofUrl = rawProofUrl != null ? rawProofUrl.trim() : "";
        if (proofUrl.isEmpty() || !proofUrl.matches("(?i)^https?://.*") || proofUrl.length() > 1024) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng cung cấp URL ảnh bằng chứng giao hàng hợp lệ.", "INVALID_PROOF_IMAGE");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT o.id, o.status, dr.user_id AS driver_user_id
                FROM orders o
                JOIN deliveries de ON de.order_id = o.id
                LEFT JOIN drivers dr ON dr.id = de.driver_id
                WHERE o.id = ? LIMIT 1
                """, orderId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy chuyến giao hàng.", "DELIVERY_NOT_FOUND");
        }
        Map<String, Object> row = rows.getFirst();
        Long driverUserId = row.get("driver_user_id") != null ? FinanceHelpers.asLong(row.get("driver_user_id")) : null;
        boolean isAssignedDriver = "driver".equals(p.databaseRole()) && driverUserId != null && driverUserId.equals(p.userId());
        if (!"admin".equals(p.databaseRole()) && !isAssignedDriver) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ tài xế phụ trách đơn hàng này mới được gửi ảnh giao hàng.", "DRIVER_OWNERSHIP_REQUIRED");
        }
        String status = FinanceHelpers.str(row.get("status")).toLowerCase(Locale.ROOT);
        if (!"shipping".equals(status) && !"completed".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Chỉ có thể đính kèm ảnh khi đơn đang giao hoặc đã giao xong.", "INVALID_ORDER_STATE");
        }
        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp ts = Timestamp.valueOf(now);
        jdbc.update("UPDATE deliveries SET proof_image_url = ?, proof_uploaded_at = ?, updated_at = ? WHERE order_id = ?",
                proofUrl, ts, ts, orderId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("orderId", Long.toString(orderId));
        out.put("proofImageUrl", proofUrl);
        out.put("proofUploadedAt", FinanceHelpers.fmtDt(now));
        return out;
    }

    private static String hmacSha256(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC SHA-256 unavailable", ex);
        }
    }
}

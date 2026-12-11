package com.example.backend.ai;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.finance.FinanceHelpers;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Service thu thập phản hồi AI & tổng hợp chỉ số chất lượng (port AiQualityMonitor.php). */
@Service
public class AiQualityService {
    public static final String PROMPT_VERSION = "2.1.0";
    public static final int MAX_EVENTS = 500;
    public static final int MAX_FEEDBACK_PER_HOUR = 30;

    private static final Set<String> ALLOWED_RATINGS = Set.of("positive", "negative");
    private static final Set<String> ALLOWED_REASONS = Set.of(
            "did_not_understand", "incorrect_information", "too_long",
            "unnatural_response", "did_not_solve", "other");
    private static final Pattern SAFE_ID = Pattern.compile("^[a-zA-Z0-9._-]+$");

    private final JdbcTemplate jdbc;
    private final AiProperties aiProps;
    private final Deque<MetricEvent> events = new ArrayDeque<>(MAX_EVENTS);

    public AiQualityService(JdbcTemplate jdbc, AiProperties aiProps) {
        this.jdbc = jdbc;
        this.aiProps = aiProps;
    }

    public record MetricEvent(
            long epochSeconds,
            double latencyMs,
            double providerMs,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            String source,
            String branch,
            String model,
            boolean retrievalHit,
            String fallbackReason,
            int providerCalls,
            int toolCalls,
            String taskOutcome,
            boolean providerError,
            boolean handoff,
            String promptVersion) { }

    @Transactional
    public Map<String, Object> submitFeedback(FirebasePrincipal p, Map<String, Object> input) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập");
        }
        String convId = input != null && input.get("conversationId") != null
                ? String.valueOf(input.get("conversationId")).trim() : "";
        String msgId = input != null && input.get("messageId") != null
                ? String.valueOf(input.get("messageId")).trim() : "";
        String rating = input != null && input.get("rating") != null
                ? String.valueOf(input.get("rating")).trim() : "";
        String reason = input != null && input.get("reason") != null
                ? String.valueOf(input.get("reason")).trim() : null;

        if (convId.isEmpty() || convId.length() > 64 || !SAFE_ID.matcher(convId).matches()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Mã hội thoại không hợp lệ.");
        }
        if (msgId.isEmpty() || msgId.length() > 64 || !SAFE_ID.matcher(msgId).matches()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Mã tin nhắn không hợp lệ.");
        }
        if (!ALLOWED_RATINGS.contains(rating)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Đánh giá chỉ nhận positive hoặc negative.");
        }
        if (reason != null && !reason.isEmpty()) {
            if (!ALLOWED_REASONS.contains(reason)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Lý do phản hồi không hợp lệ.");
            }
        } else {
            reason = null;
        }
        if ("positive".equals(rating)) {
            reason = null;
        }

        Instant nowInst = Instant.now();
        Timestamp cutoffTs = Timestamp.from(nowInst.minusSeconds(3600));
        Integer hourlyCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ai_feedback WHERE user_id = ? AND created_at >= ?",
                Integer.class, p.userId(), cutoffTs);
        if (hourlyCount != null && hourlyCount >= MAX_FEEDBACK_PER_HOUR) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "Bạn đã gửi quá nhiều phản hồi trong giờ qua. Vui lòng thử lại sau.");
        }

        List<Long> dup = jdbc.query(
                "SELECT id FROM ai_feedback WHERE user_id = ? AND conversation_id = ? AND message_id = ? LIMIT 1",
                (rs, n) -> rs.getLong(1), p.userId(), convId, msgId);
        if (!dup.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "Bạn đã đánh giá tin nhắn này rồi.");
        }

        Timestamp nowTs = Timestamp.from(nowInst);
        final String fReason = reason;
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO ai_feedback(user_id, conversation_id, message_id, rating, reason, prompt_version, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, p.userId());
            ps.setString(2, convId);
            ps.setString(3, msgId);
            ps.setString(4, rating);
            if (fReason == null) ps.setNull(5, Types.VARCHAR); else ps.setString(5, fReason);
            ps.setString(6, PROMPT_VERSION);
            ps.setTimestamp(7, nowTs);
            return ps;
        }, kh);

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("feedbackId", Long.toString(kh.getKey().longValue()));
        record.put("userId", p.userId());
        record.put("conversationId", convId);
        record.put("messageId", msgId);
        record.put("rating", rating);
        record.put("reason", reason);
        record.put("promptVersion", PROMPT_VERSION);
        record.put("createdAt", DateTimeFormatter.ISO_INSTANT.format(nowInst));
        return record;
    }

    public synchronized void recordMetric(MetricEvent ev) {
        if (events.size() >= MAX_EVENTS) {
            events.removeFirst();
        }
        events.addLast(ev);
    }

    public Map<String, Object> report(FirebasePrincipal p, Integer days) {
        if (p == null || !"admin".equals(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ tài khoản quản trị mới được xem báo cáo chất lượng AI.");
        }
        Long sinceEpoch = (days != null && days >= 1)
                ? Instant.now().minusSeconds(Math.min(90, days) * 86400L).getEpochSecond() : null;

        List<MetricEvent> filtered;
        synchronized (this) {
            filtered = events.stream()
                    .filter(e -> sinceEpoch == null || e.epochSeconds() >= sinceEpoch)
                    .toList();
        }

        int count = filtered.size();
        List<Double> latencies = new ArrayList<>(count);
        long totalTokens = 0L;
        int tokenSamples = 0;
        int providerErrors = 0;
        int handoffs = 0;
        int providerCallsTotal = 0;
        int toolCallsTotal = 0;
        int retrievalHits = 0;
        Map<String, Integer> byBranch = new LinkedHashMap<>();
        Map<String, Integer> byFallbackReason = new LinkedHashMap<>();
        Map<String, Integer> byTaskOutcome = new LinkedHashMap<>();

        for (MetricEvent e : filtered) {
            latencies.add(e.latencyMs());
            if (e.totalTokens() > 0) {
                totalTokens += e.totalTokens();
                tokenSamples++;
            }
            if (e.providerError()) providerErrors++;
            if (e.handoff()) handoffs++;
            providerCallsTotal += e.providerCalls();
            toolCallsTotal += e.toolCalls();
            if (e.retrievalHit()) retrievalHits++;
            byBranch.merge(e.branch(), 1, Integer::sum);
            if (e.fallbackReason() != null && !e.fallbackReason().isEmpty()) {
                byFallbackReason.merge(e.fallbackReason(), 1, Integer::sum);
            }
            byTaskOutcome.merge(e.taskOutcome(), 1, Integer::sum);
        }
        Collections.sort(latencies);
        double avgLatency = count > 0
                ? round1(latencies.stream().mapToDouble(Double::doubleValue).sum() / count) : 0.0;

        Map<String, Object> feedbackSummary = feedbackSummary(sinceEpoch);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("promptVersion", PROMPT_VERSION);
        out.put("model", aiProps.getGroqModel());
        out.put("visionModel", null);
        out.put("dynamicFewShotEnabled", false);
        out.put("sampleSize", count);
        out.put("avgLatencyMs", count > 0 ? avgLatency : null);
        out.put("p50LatencyMs", percentile(latencies, 50));
        out.put("p95LatencyMs", percentile(latencies, 95));
        out.put("tokenSampleSize", tokenSamples);
        out.put("avgTokens", tokenSamples > 0 ? round1((double) totalTokens / tokenSamples) : null);
        out.put("totalTokens", totalTokens);
        out.put("providerCallsTotal", providerCallsTotal);
        out.put("toolCallsTotal", toolCallsTotal);
        out.put("retrievalHitRate", count > 0 ? round1((retrievalHits * 100.0) / count) : null);
        out.put("fewShotUsageRate", 0.0);
        out.put("byBranch", byBranch);
        out.put("byFallbackReason", byFallbackReason);
        out.put("byTaskOutcome", byTaskOutcome);
        out.put("providerErrorCount", providerErrors);
        out.put("providerErrorRate", count > 0 ? Math.round((providerErrors * 10000.0) / count) / 100.0 : null);
        out.put("handoffCount", handoffs);
        out.put("feedback", feedbackSummary);
        return out;
    }

    private Map<String, Object> feedbackSummary(Long sinceEpoch) {
        List<Map<String, Object>> rows = sinceEpoch != null
                ? jdbc.queryForList("SELECT rating, reason FROM ai_feedback WHERE created_at >= ?",
                        Timestamp.from(Instant.ofEpochSecond(sinceEpoch)))
                : jdbc.queryForList("SELECT rating, reason FROM ai_feedback");

        int total = rows.size();
        int pos = 0;
        int neg = 0;
        Map<String, Integer> byReason = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String rating = FinanceHelpers.str(r.get("rating"));
            if ("positive".equals(rating)) {
                pos++;
            } else if ("negative".equals(rating)) {
                neg++;
                String reason = FinanceHelpers.str(r.get("reason"));
                if (reason.isEmpty()) reason = "unspecified";
                byReason.merge(reason, 1, Integer::sum);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("positive", pos);
        out.put("negative", neg);
        out.put("positiveRate", total > 0 ? Math.round((pos * 10000.0) / total) / 100.0 : null);
        out.put("negativeRate", total > 0 ? Math.round((neg * 10000.0) / total) / 100.0 : null);
        out.put("byReason", byReason);
        return out;
    }

    private static Double percentile(List<Double> sorted, double p) {
        int n = sorted.size();
        if (n == 0) return null;
        int idx = Math.max(0, Math.min(n - 1, (int) Math.ceil((p / 100.0) * n) - 1));
        return round1(sorted.get(idx));
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}

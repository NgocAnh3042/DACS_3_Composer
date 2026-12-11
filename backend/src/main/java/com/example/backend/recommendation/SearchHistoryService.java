package com.example.backend.recommendation;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.recommendation.RecommendationDtos.PreferencesDto;
import com.example.backend.recommendation.RecommendationDtos.SearchHistoryItemDto;
import com.example.backend.recommendation.RecommendationDtos.SearchRecordResultDto;
import java.text.Normalizer;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SearchHistoryService {
    public static final int DEFAULT_DEDUP_SECONDS = 60;
    public static final int DEFAULT_RETENTION_DAYS = 90;
    public static final int MIN_RETENTION_DAYS = 7;
    public static final int MAX_RETENTION_DAYS = 365;
    public static final int MAX_QUERY_LENGTH = 120;

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^\\p{L}\\p{N}\\s]+");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern SENSITIVE_WORDS = Pattern.compile("\\b(otp|password|mat khau|so the|cvv|cccd|cmnd|token|bearer)\\b");
    private static final Pattern GSK_KEY = Pattern.compile("gsk_[a-zA-Z0-9]{10,}");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}", Pattern.CASE_INSENSITIVE);
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(?:\\+?\\d[ .-]?){9,16}(?!\\d)");

    private final RecommendationRepository repo;

    public SearchHistoryService(RecommendationRepository repo) {
        this.repo = repo;
    }

    public static String normalizeQuery(String query) {
        if (query == null) return "";
        String trimmed = query.trim();
        if (trimmed.isEmpty()) return "";
        String lower = trimmed.toLowerCase(Locale.ROOT).replace('\u0111', 'd').replace('\u0110', 'd');
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String noMarks = COMBINING_MARKS.matcher(decomposed).replaceAll("");
        String clean = NON_ALNUM.matcher(noMarks).replaceAll(" ");
        return MULTI_SPACE.matcher(clean).replaceAll(" ").trim();
    }

    public static boolean isSensitiveQuery(String query) {
        if (query == null) return false;
        String folded = normalizeQuery(query);
        return SENSITIVE_WORDS.matcher(folded).find()
                || GSK_KEY.matcher(query).find()
                || EMAIL_PATTERN.matcher(query).find()
                || PHONE_PATTERN.matcher(query).find();
    }

    public PreferencesDto getPreferences(FirebasePrincipal principal) {
        long userId = requireUserId(principal);
        return getPreferencesForUser(userId);
    }

    public PreferencesDto getPreferencesForUser(long userId) {
        PreferencesDto raw = repo.findPreferences(userId, DEFAULT_RETENTION_DAYS);
        int bounded = Math.max(MIN_RETENTION_DAYS, Math.min(MAX_RETENTION_DAYS, raw.retentionDays()));
        return new PreferencesDto(userId, raw.searchPersonalizationEnabled(), bounded, raw.updatedAt());
    }

    @Transactional
    public PreferencesDto updatePreferences(FirebasePrincipal principal, Map<String, Object> patch) {
        long userId = requireUserId(principal);
        Map<String, Object> safePatch = patch == null ? Map.of() : patch;
        PreferencesDto current = getPreferencesForUser(userId);
        boolean enabled = current.searchPersonalizationEnabled();
        int retentionDays = current.retentionDays();

        if (safePatch.containsKey("searchPersonalizationEnabled")) {
            Object raw = safePatch.get("searchPersonalizationEnabled");
            if (!(raw instanceof Boolean b)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "searchPersonalizationEnabled phải là kiểu boolean.");
            }
            enabled = b;
        }
        if (safePatch.containsKey("retentionDays")) {
            Object raw = safePatch.get("retentionDays");
            if (!(raw instanceof Integer) && !(raw instanceof Long)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "retentionDays phải từ " + MIN_RETENTION_DAYS + " đến " + MAX_RETENTION_DAYS + " ngày.");
            }
            long val = ((Number) raw).longValue();
            if (val < MIN_RETENTION_DAYS || val > MAX_RETENTION_DAYS) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "retentionDays phải từ " + MIN_RETENTION_DAYS + " đến " + MAX_RETENTION_DAYS + " ngày.");
            }
            retentionDays = (int) val;
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        repo.upsertPreferences(userId, enabled, retentionDays, now);
        return new PreferencesDto(userId, enabled, retentionDays, DateTimeFormatter.ISO_INSTANT.format(now));
    }

    @Transactional
    public SearchRecordResultDto record(FirebasePrincipal principal, Map<String, Object> payload) {
        long userId = requireUserId(principal);
        Object rawQuery = payload == null ? null : payload.get("query");
        if (!(rawQuery instanceof String queryStr)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Thiếu trường query hợp lệ.");
        }
        String cleanQuery = MULTI_SPACE.matcher(queryStr).replaceAll(" ").trim();
        if (cleanQuery.length() < 2) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Từ khóa tìm kiếm phải có ít nhất 2 ký tự.");
        }
        if (cleanQuery.length() > MAX_QUERY_LENGTH) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Từ khóa tìm kiếm tối đa " + MAX_QUERY_LENGTH + " ký tự.");
        }
        if (isSensitiveQuery(cleanQuery)) {
            return new SearchRecordResultDto(false, "sensitive_query_skipped", null, null);
        }

        String normalized = normalizeQuery(cleanQuery);
        if (normalized.length() < 2) {
            return new SearchRecordResultDto(false, "empty_normalized_query", null, null);
        }

        PreferencesDto prefs = getPreferencesForUser(userId);
        if (!prefs.searchPersonalizationEnabled()) {
            return new SearchRecordResultDto(false, "personalization_disabled", null, null);
        }

        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(DEFAULT_DEDUP_SECONDS);
        if (repo.existsRecentDuplicateSearch(userId, normalized, cutoff)) {
            return new SearchRecordResultDto(false, "deduplicated", null, normalized);
        }

        long id = repo.insertSearchHistory(userId, cleanQuery, normalized, now);
        return new SearchRecordResultDto(true, "saved", Long.toString(id), normalized);
    }

    public List<SearchHistoryItemDto> list(FirebasePrincipal principal, Integer limitParam) {
        long userId = requireUserId(principal);
        return listRows(userId, limitParam == null ? 30 : limitParam).stream()
                .map(r -> new SearchHistoryItemDto(Long.toString(r.id()), r.query(), r.normalizedQuery(),
                        RecommendationRepository.formatUtc(r.searchedAt())))
                .toList();
    }

    public List<RecommendationRepository.HistoryRow> listRows(long userId, int limitParam) {
        int limit = Math.max(1, Math.min(100, limitParam));
        PreferencesDto prefs = getPreferencesForUser(userId);
        Instant cutoff = Instant.now().minusSeconds((long) prefs.retentionDays() * 86400L);
        return repo.listHistory(userId, cutoff, limit);
    }

    @Transactional
    public int clear(FirebasePrincipal principal) {
        return repo.clearHistory(requireUserId(principal));
    }

    @Transactional
    public boolean deleteItem(FirebasePrincipal principal, String itemId) {
        long userId = requireUserId(principal);
        String clean = itemId == null ? "" : itemId.trim();
        if (!clean.matches("\\d+")) return false;
        try {
            return repo.deleteHistoryItem(userId, Long.parseLong(clean));
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    public static long requireUserId(FirebasePrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ tài khoản");
        }
        return principal.userId();
    }
}

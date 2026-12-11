package com.example.backend.ai;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.finance.FinanceHelpers;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Service quản lý tùy chọn cá nhân hóa AI & consent của người dùng (port UserPersonalization.php). */
@Service
public class AiPreferencesService {
    public static final int SCHEMA_VERSION = 1;
    public static final String CONSENT_VERSION = "1.0";

    private static final Set<String> ALLOWED_PRONOUNS = Set.of("", "anh", "chị", "bạn", "mình");
    private static final Set<String> ALLOWED_STYLES = Set.of("friendly", "professional", "concise", "empathetic", "formal");
    private static final Set<String> ALLOWED_LENGTHS = Set.of("short", "medium", "detailed");
    private static final Set<String> ALLOWED_EMOJIS = Set.of("none", "low", "medium");
    private static final Set<String> ALLOWED_SPICY = Set.of("", "none", "low", "medium", "high");
    private static final Set<String> ALLOWED_LANGUAGES = Set.of("vi");

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public AiPreferencesService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> loadProfile(FirebasePrincipal p) {
        long userId = requireAllowedActor(p);
        return loadForUserId(userId);
    }

    public Map<String, Object> loadForUserId(long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM user_ai_preferences WHERE user_id = ? LIMIT 1", userId);
        if (rows.isEmpty()) {
            return defaultProfile(userId);
        }
        Map<String, Object> r = rows.getFirst();
        Map<String, Object> foodPrefs = parseFoodPrefs(FinanceHelpers.nullableStr(r.get("food_preferences_json")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", userId);
        out.put("personalizationEnabled", FinanceHelpers.asBool(r.get("personalization_enabled")));
        out.put("useFoodPreferences", FinanceHelpers.asBool(r.get("use_food_preferences")));
        out.put("rememberCommunication", FinanceHelpers.asBool(r.get("remember_communication")));
        out.put("consentVersion", FinanceHelpers.str(r.get("consent_version")).isEmpty()
                ? CONSENT_VERSION : FinanceHelpers.str(r.get("consent_version")));
        out.put("consentUpdatedAt", toIsoUtc(r.get("consent_updated_at")));
        out.put("preferredLanguage", FinanceHelpers.str(r.get("preferred_language")).isEmpty()
                ? "vi" : FinanceHelpers.str(r.get("preferred_language")));
        out.put("preferredPronoun", FinanceHelpers.str(r.get("preferred_pronoun")));
        out.put("communicationStyle", FinanceHelpers.str(r.get("communication_style")).isEmpty()
                ? "friendly" : FinanceHelpers.str(r.get("communication_style")));
        out.put("responseLength", FinanceHelpers.str(r.get("response_length")).isEmpty()
                ? "medium" : FinanceHelpers.str(r.get("response_length")));
        out.put("emojiPreference", FinanceHelpers.str(r.get("emoji_preference")).isEmpty()
                ? "low" : FinanceHelpers.str(r.get("emoji_preference")));
        out.put("foodPreferences", foodPrefs);
        out.put("updatedAt", toIsoUtc(r.get("updated_at")));
        out.put("schemaVersion", SCHEMA_VERSION);
        return out;
    }

    @Transactional
    public Map<String, Object> updatePreferences(FirebasePrincipal p, Map<String, Object> patch) {
        long userId = requireAllowedActor(p);
        Map<String, Object> profile = loadForUserId(userId);
        if (patch == null) return profile;

        if (patch.containsKey("preferredLanguage")) {
            Object v = patch.get("preferredLanguage");
            if (!(v instanceof String s) || !ALLOWED_LANGUAGES.contains(s)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Ngôn ngữ ưu tiên chưa được hỗ trợ.");
            }
            profile.put("preferredLanguage", s);
        }
        if (patch.containsKey("preferredPronoun")) {
            Object v = patch.get("preferredPronoun");
            if (!(v instanceof String s) || !ALLOWED_PRONOUNS.contains(s)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Cách xưng hô không hợp lệ.");
            }
            profile.put("preferredPronoun", s);
        }
        if (patch.containsKey("communicationStyle")) {
            Object v = patch.get("communicationStyle");
            if (!(v instanceof String s) || !ALLOWED_STYLES.contains(s)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Phong cách giao tiếp không hợp lệ.");
            }
            profile.put("communicationStyle", s);
        }
        if (patch.containsKey("responseLength")) {
            Object v = patch.get("responseLength");
            if (!(v instanceof String s) || !ALLOWED_LENGTHS.contains(s)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Độ dài phản hồi không hợp lệ.");
            }
            profile.put("responseLength", s);
        }
        if (patch.containsKey("emojiPreference")) {
            Object v = patch.get("emojiPreference");
            if (!(v instanceof String s) || !ALLOWED_EMOJIS.contains(s)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Tùy chọn emoji không hợp lệ.");
            }
            profile.put("emojiPreference", s);
        }
        if (patch.containsKey("foodPreferences")) {
            Object rawFp = patch.get("foodPreferences");
            if (!(rawFp instanceof Map<?, ?> fp)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Sở thích món ăn không hợp lệ.");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> curFp = new LinkedHashMap<>((Map<String, Object>) profile.get("foodPreferences"));
            if (fp.containsKey("spicyLevel")) {
                Object sl = fp.get("spicyLevel");
                if (!(sl instanceof String s) || !ALLOWED_SPICY.contains(s)) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Mức độ ăn cay không hợp lệ.");
                }
                curFp.put("spicyLevel", s);
            }
            if (fp.containsKey("dislikedIngredients")) {
                curFp.put("dislikedIngredients", validateStringList(fp.get("dislikedIngredients"), 10, 40, "Nguyên liệu tránh"));
            }
            if (fp.containsKey("favoriteCategories")) {
                curFp.put("favoriteCategories", validateStringList(fp.get("favoriteCategories"), 6, 40, "Nhóm món yêu thích"));
            }
            profile.put("foodPreferences", curFp);
        }

        return saveProfile(profile);
    }

    @Transactional
    public Map<String, Object> updateConsent(FirebasePrincipal p, Map<String, Object> input) {
        long userId = requireAllowedActor(p);
        if (input == null || !(input.get("personalizationEnabled") instanceof Boolean enabled)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Thiếu trạng thái bật/tắt cá nhân hóa.");
        }
        Map<String, Object> profile = loadForUserId(userId);
        profile.put("personalizationEnabled", enabled);
        if (!enabled) {
            profile.put("useFoodPreferences", false);
            profile.put("rememberCommunication", false);
        } else {
            boolean useFood = input.get("useFoodPreferences") instanceof Boolean b ? b : true;
            boolean remComm = input.get("rememberCommunication") instanceof Boolean b ? b : true;
            profile.put("useFoodPreferences", useFood);
            profile.put("rememberCommunication", remComm);
        }
        profile.put("consentVersion", CONSENT_VERSION);
        profile.put("consentUpdatedAt", DateTimeFormatter.ISO_INSTANT.format(Instant.now()));

        if (!enabled && FinanceHelpers.asBool(input.get("clearSavedOnDisable"))) {
            resetPreferenceFields(profile);
        }
        return saveProfile(profile);
    }

    @Transactional
    public Map<String, Object> deleteField(FirebasePrincipal p, String field) {
        long userId = requireAllowedActor(p);
        Map<String, Object> profile = loadForUserId(userId);
        @SuppressWarnings("unchecked")
        Map<String, Object> fp = new LinkedHashMap<>((Map<String, Object>) profile.get("foodPreferences"));

        switch (field) {
            case "preferredPronoun" -> profile.put("preferredPronoun", "");
            case "communicationStyle" -> profile.put("communicationStyle", "friendly");
            case "responseLength" -> profile.put("responseLength", "medium");
            case "emojiPreference" -> profile.put("emojiPreference", "low");
            case "spicyLevel" -> fp.put("spicyLevel", "");
            case "dislikedIngredients" -> fp.put("dislikedIngredients", List.of());
            case "favoriteCategories" -> fp.put("favoriteCategories", List.of());
            case "foodPreferences" -> {
                fp.put("spicyLevel", "");
                fp.put("dislikedIngredients", List.of());
                fp.put("favoriteCategories", List.of());
            }
            default -> throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Trường tùy chọn không hợp lệ.");
        }
        profile.put("foodPreferences", fp);
        return saveProfile(profile);
    }

    @Transactional
    public Map<String, Object> clear(FirebasePrincipal p) {
        long userId = requireAllowedActor(p);
        Map<String, Object> profile = loadForUserId(userId);
        resetPreferenceFields(profile);
        return saveProfile(profile);
    }

    public Map<String, Object> approvedForPrompt(long userId) {
        Map<String, Object> profile = loadForUserId(userId);
        if (!FinanceHelpers.asBool(profile.get("personalizationEnabled"))) {
            return Map.of();
        }
        Map<String, Object> approved = new LinkedHashMap<>();
        if (FinanceHelpers.asBool(profile.get("rememberCommunication"))) {
            String pronoun = FinanceHelpers.str(profile.get("preferredPronoun"));
            if (!pronoun.isEmpty()) approved.put("preferredPronoun", pronoun);
            approved.put("communicationStyle", profile.get("communicationStyle"));
            approved.put("responseLength", profile.get("responseLength"));
            approved.put("emojiPreference", profile.get("emojiPreference"));
        }
        if (FinanceHelpers.asBool(profile.get("useFoodPreferences"))) {
            @SuppressWarnings("unchecked")
            Map<String, Object> fp = (Map<String, Object>) profile.get("foodPreferences");
            Map<String, Object> food = new LinkedHashMap<>();
            if (fp != null) {
                String spicy = FinanceHelpers.str(fp.get("spicyLevel"));
                if (!spicy.isEmpty()) food.put("spicyLevel", spicy);
                if (fp.get("dislikedIngredients") instanceof List<?> dl && !dl.isEmpty()) {
                    food.put("dislikedIngredients", dl);
                }
                if (fp.get("favoriteCategories") instanceof List<?> fc && !fc.isEmpty()) {
                    food.put("favoriteCategories", fc);
                }
            }
            if (!food.isEmpty()) approved.put("foodPreferences", food);
        }
        return approved;
    }

    private Map<String, Object> saveProfile(Map<String, Object> profile) {
        long userId = FinanceHelpers.asLong(profile.get("userId"));
        Instant nowInst = Instant.now();
        profile.put("updatedAt", DateTimeFormatter.ISO_INSTANT.format(nowInst));
        profile.put("schemaVersion", SCHEMA_VERSION);

        String foodJson = toJsonSafe(profile.get("foodPreferences"));
        Timestamp nowSql = Timestamp.from(nowInst);
        Timestamp consentTs = parseIsoTimestamp(FinanceHelpers.nullableStr(profile.get("consentUpdatedAt")));

        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_ai_preferences WHERE user_id = ?", Integer.class, userId);
        if (exists != null && exists > 0) {
            jdbc.update("""
                    UPDATE user_ai_preferences
                    SET personalization_enabled = ?, use_food_preferences = ?, remember_communication = ?,
                        consent_version = ?, consent_updated_at = ?, preferred_language = ?,
                        preferred_pronoun = ?, communication_style = ?, response_length = ?,
                        emoji_preference = ?, food_preferences_json = ?, schema_version = ?, updated_at = ?
                    WHERE user_id = ?
                    """,
                    FinanceHelpers.asBool(profile.get("personalizationEnabled")),
                    FinanceHelpers.asBool(profile.get("useFoodPreferences")),
                    FinanceHelpers.asBool(profile.get("rememberCommunication")),
                    FinanceHelpers.str(profile.get("consentVersion")),
                    consentTs,
                    FinanceHelpers.str(profile.get("preferredLanguage")),
                    FinanceHelpers.str(profile.get("preferredPronoun")),
                    FinanceHelpers.str(profile.get("communicationStyle")),
                    FinanceHelpers.str(profile.get("responseLength")),
                    FinanceHelpers.str(profile.get("emojiPreference")),
                    foodJson, SCHEMA_VERSION, nowSql, userId);
        } else {
            jdbc.update("""
                    INSERT INTO user_ai_preferences
                     (user_id, personalization_enabled, use_food_preferences, remember_communication,
                      consent_version, consent_updated_at, preferred_language, preferred_pronoun,
                      communication_style, response_length, emoji_preference, food_preferences_json, schema_version, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    userId,
                    FinanceHelpers.asBool(profile.get("personalizationEnabled")),
                    FinanceHelpers.asBool(profile.get("useFoodPreferences")),
                    FinanceHelpers.asBool(profile.get("rememberCommunication")),
                    FinanceHelpers.str(profile.get("consentVersion")),
                    consentTs,
                    FinanceHelpers.str(profile.get("preferredLanguage")),
                    FinanceHelpers.str(profile.get("preferredPronoun")),
                    FinanceHelpers.str(profile.get("communicationStyle")),
                    FinanceHelpers.str(profile.get("responseLength")),
                    FinanceHelpers.str(profile.get("emojiPreference")),
                    foodJson, SCHEMA_VERSION, nowSql);
        }
        return profile;
    }

    private static long requireAllowedActor(FirebasePrincipal p) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập");
        }
        if (!Set.of("customer", "admin", "seller", "driver").contains(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Tài khoản chưa được phép sử dụng tính năng AI.");
        }
        return p.userId();
    }

    private static Map<String, Object> defaultProfile(long userId) {
        Map<String, Object> fp = new LinkedHashMap<>();
        fp.put("spicyLevel", "");
        fp.put("dislikedIngredients", List.of());
        fp.put("favoriteCategories", List.of());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", userId);
        out.put("personalizationEnabled", false);
        out.put("useFoodPreferences", false);
        out.put("rememberCommunication", false);
        out.put("consentVersion", CONSENT_VERSION);
        out.put("consentUpdatedAt", null);
        out.put("preferredLanguage", "vi");
        out.put("preferredPronoun", "");
        out.put("communicationStyle", "friendly");
        out.put("responseLength", "medium");
        out.put("emojiPreference", "low");
        out.put("foodPreferences", fp);
        out.put("updatedAt", null);
        out.put("schemaVersion", SCHEMA_VERSION);
        return out;
    }

    private static void resetPreferenceFields(Map<String, Object> profile) {
        profile.put("preferredLanguage", "vi");
        profile.put("preferredPronoun", "");
        profile.put("communicationStyle", "friendly");
        profile.put("responseLength", "medium");
        profile.put("emojiPreference", "low");
        Map<String, Object> fp = new LinkedHashMap<>();
        fp.put("spicyLevel", "");
        fp.put("dislikedIngredients", List.of());
        fp.put("favoriteCategories", List.of());
        profile.put("foodPreferences", fp);
    }

    private List<String> validateStringList(Object raw, int maxCount, int maxLen, String label) {
        if (!(raw instanceof List<?> list)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, label + " phải là danh sách.");
        }
        if (list.size() > maxCount) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, label + " tối đa " + maxCount + " mục.");
        }
        List<String> clean = new ArrayList<>();
        for (Object item : list) {
            if (item == null) continue;
            String s = String.valueOf(item).trim();
            if (s.isEmpty()) continue;
            if (s.length() > maxLen) s = s.substring(0, maxLen);
            if (!clean.contains(s)) clean.add(s);
        }
        return clean;
    }

    private Map<String, Object> parseFoodPrefs(String json) {
        Map<String, Object> fp = new LinkedHashMap<>();
        fp.put("spicyLevel", "");
        fp.put("dislikedIngredients", List.of());
        fp.put("favoriteCategories", List.of());
        if (json == null || json.isBlank()) return fp;
        try {
            Map<String, Object> decoded = objectMapper.readValue(json, new TypeReference<>() { });
            if (decoded != null) {
                if (decoded.get("spicyLevel") instanceof String s) fp.put("spicyLevel", s);
                if (decoded.get("dislikedIngredients") instanceof List<?> l) fp.put("dislikedIngredients", l);
                if (decoded.get("favoriteCategories") instanceof List<?> l) fp.put("favoriteCategories", l);
            }
        } catch (Exception ignored) { }
        return fp;
    }

    private String toJsonSafe(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static String toIsoUtc(Object val) {
        if (val == null) return null;
        if (val instanceof Timestamp ts) {
            return DateTimeFormatter.ISO_INSTANT.format(ts.toInstant());
        }
        return String.valueOf(val);
    }

    private static Timestamp parseIsoTimestamp(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Timestamp.from(Instant.parse(raw));
        } catch (Exception ex) {
            return FinanceHelpers.parseTimestamp(raw);
        }
    }
}

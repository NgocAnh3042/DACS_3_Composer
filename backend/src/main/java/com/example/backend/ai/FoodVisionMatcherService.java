package com.example.backend.ai;

import com.example.backend.finance.FinanceHelpers;
import java.net.URI;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Service phân tích hình ảnh món ăn & đối chiếu 6 trục tương đồng ẩm thực Việt Nam
 * (port FoodVisionMatcher.php).
 */
@Service
public class FoodVisionMatcherService {
    private static final long DEFAULT_DELIVERY_FEE_VND = 15_000L;
    private static final Pattern PRIVATE_HOST = Pattern.compile(
            "^(127\\.|10\\.|192\\.168\\.|172\\.(1[6-9]|2\\d|3[01])\\.|169\\.254\\.)");

    private record FamilyMeta(List<String> keywords, List<String> related, boolean isDrink, boolean isBroth) { }

    private static final Map<String, FamilyMeta> CULINARY_FAMILIES = buildFamilies();
    private static final Map<String, List<String>> PROTEIN_MAP = Map.of(
            "heo", List.of("heo", "suon", "ba chi", "thit quay", "xa xiu", "gio heo", "chan gio", "cha lua", "nem", "pate"),
            "ga", List.of("ga", "canh ga", "dui ga", "uc ga", "ga xe", "ga nuong", "ga ran", "ga luoc"),
            "bo", List.of("bo", "bo tai", "bo vien", "bo kho", "bo luc lac", "bo ne", "bap bo", "nam bo", "gau bo"),
            "hai_san", List.of("hai san", "tom", "cua", "ghe", "muc", "bach tuoc", "ca", "ca hoi", "ngao", "oc"),
            "trung", List.of("trung", "trung op la", "trung muoi", "trung cut", "trung lon", "cha trung"),
            "chay", List.of("chay", "dau hu", "dau phu", "nam", "rau", "thuan chay")
    );
    private static final Map<String, List<String>> METHOD_MAP = Map.of(
            "nuong", List.of("nuong", "bbq", "quay", "thui"),
            "chien", List.of("chien", "ran", "xoi mo", "gion"),
            "xao", List.of("xao", "sot", "rim", "kho"),
            "nuoc", List.of("nuoc", "pho", "bun", "hu tieu", "canh", "sup", "chao", "lau", "mi cay"),
            "tron", List.of("tron", "cuon", "goi", "salad"),
            "pha_che", List.of("tra", "ca phe", "cafe", "nuoc", "sinh to", "matcha", "latte", "da xay")
    );

    private final JdbcTemplate jdbc;
    private final AiLlmClient llmClient;

    public FoodVisionMatcherService(JdbcTemplate jdbc, AiLlmClient llmClient) {
        this.jdbc = jdbc;
        this.llmClient = llmClient;
    }

    public static boolean isAllowedImageUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        if (url.startsWith("data:image/")) {
            return url.length() <= 2_500_000;
        }
        if (url.length() > 1024 || !url.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return false;
        }
        try {
            String host = URI.create(url).getHost();
            if (host == null || host.isBlank()) return false;
            String lower = host.toLowerCase(Locale.ROOT);
            return !"localhost".equals(lower)
                    && !lower.endsWith(".local")
                    && !PRIVATE_HOST.matcher(lower).find();
        } catch (Exception ex) {
            return false;
        }
    }

    public VisionMatchOutcome analyzeAndMatch(
            String imageUrl,
            String userCaption,
            long budget,
            String budgetScope,
            long dishCeiling) {
        String sysPrompt = String.join("\n",
                "Bạn là chuyên gia AI thị giác ẩm thực Việt Nam & Châu Á cho ứng dụng FoodHub.",
                "Quan sát hình ảnh khách hàng gửi (kèm ghi chú nếu có), nhận diện món ăn/đồ uống, nguyên liệu, cách chế biến và từ khóa tìm kiếm trong thực đơn.",
                "- Nếu KHÔNG phải đồ ăn/đồ uống: đặt \"isFood\": false và mô tả 1 câu ở \"visualSummary\".",
                "- `dishFamily` chọn 1 trong: pho, bun_nuoc, bun_kho, hu_tieu, banh_canh, mi_nuoc, mi_kho, com, chao, banh_mi, xoi, nuong, ga_ran, an_nhanh, lau, hai_san, cuon, an_vat, tra_sua, tra_trai_cay, ca_phe, trang_mieng, other.",
                "- `mainProtein`: heo, ga, bo, hai_san, trung, chay, none.",
                "- `cookingMethod`: nuong, chien, xao, nuoc, tron, pha_che, other.",
                "- `imageQuality`: clear | blurry | partial.",
                "- CHỈ trả về 1 JSON hợp lệ bằng tiếng Việt theo cấu trúc:",
                "{\"isFood\":boolean,\"confidence\":number,\"imageQuality\":\"clear|blurry|partial\",\"dishCount\":number,\"detectedDishes\":[string],\"dishName\":string,\"dishFamily\":string,\"category\":string,\"mainProtein\":string,\"cookingMethod\":string,\"isDrink\":boolean,\"isBroth\":boolean,\"ingredients\":[string],\"flavorProfile\":[string],\"searchKeywords\":[string],\"similarDishes\":[string],\"visualSummary\":string}");

        String captionFolded = fold(userCaption);
        String userText = (!userCaption.isBlank() && !"tim mon an tuong dong voi hinh anh nay".equals(captionFolded))
                ? "Hãy phân tích ảnh món ăn này. Ghi chú thêm của khách: \"" + userCaption + "\". Trả về JSON đúng chuẩn."
                : "Hãy phân tích ảnh món ăn/đồ uống này để tìm món giống và tương đồng nhất trên FoodHub. Trả về JSON đúng chuẩn.";

        AiLlmClient.LlmResult llm = llmClient.analyzeImageJson(sysPrompt, userText, imageUrl, 700);
        Map<String, Object> vision = normalizeVisionResult(llm.json());

        if (!Boolean.TRUE.equals(vision.get("isFood"))) {
            String summary = AiHelpers.str(vision.get("visualSummary"), "").trim();
            String msg = "Mình đã xem ảnh bạn gửi"
                    + (summary.isEmpty() ? "" : " (" + summary + ")")
                    + ", nhưng ảnh này có vẻ chưa phải món ăn hay đồ uống. "
                    + "Bạn hãy gửi ảnh món ăn/thức uống rõ nét hơn hoặc nhắn món bạn đang thèm để mình tìm trên FoodHub nhé!";
            return new VisionMatchOutcome(
                    msg,
                    "Nhận diện hình ảnh (không phải món ăn)",
                    false,
                    List.of(),
                    "vision_ai",
                    "visual_non_food",
                    vision,
                    llm);
        }

        List<Map<String, Object>> catalog = loadCatalogForVisualMatch(dishCeiling);
        if (catalog.isEmpty()) {
            String dishName = AiHelpers.str(vision.get("dishName"), "Món ăn trong ảnh");
            String summary = AiHelpers.str(vision.get("visualSummary"), "");
            String msg = "Mình nhận ra ảnh của bạn là **" + dishName + "**"
                    + (summary.isEmpty() ? "" : " — " + summary)
                    + ". Tiếc là hiện chưa có món nào đang mở bán nằm trong mức ngân sách bạn chọn. Bạn thử nâng ngân sách hoặc bỏ giới hạn giá để mình tìm lại nhé!";
            return new VisionMatchOutcome(
                    msg, dishName, false, List.of(), "vision_ai", "visual_match", vision, llm);
        }

        List<RankedMatch> ranked = rankSimilarDishes(catalog, vision, userCaption, budget <= 55_000L);
        List<Map<String, Object>> recs = new ArrayList<>();
        for (int i = 0; i < Math.min(4, ranked.size()); i++) {
            RankedMatch m = ranked.get(i);
            recs.add(toRecommendationDto(m, budgetScope));
        }

        String reply = composeVietnameseReply(vision, recs);
        String cat = AiHelpers.str(vision.get("category"), "").trim();
        String prefLabel = AiHelpers.str(vision.get("dishName"), "") + (cat.isEmpty() ? "" : " · " + cat);
        return new VisionMatchOutcome(
                reply,
                prefLabel.trim(),
                catalog.size() >= 250,
                recs,
                "vision_ai",
                "visual_match",
                vision,
                llm);
    }

    public Map<String, Object> normalizeVisionResult(Map<String, Object> raw) {
        Map<String, Object> src = raw != null ? raw : Map.of();
        String dishNameRaw = AiHelpers.str(src.get("dishName"), "").trim();
        String categoryRaw = AiHelpers.str(src.get("category"), "").trim();
        String family = AiHelpers.str(src.get("dishFamily"), "other").trim().toLowerCase(Locale.ROOT);
        if (!CULINARY_FAMILIES.containsKey(family) && !"other".equals(family)) {
            family = inferFamilyFromText(dishNameRaw + " " + categoryRaw);
        }
        if ("other".equals(family) && !dishNameRaw.isEmpty()) {
            family = inferFamilyFromText(dishNameRaw + " " + categoryRaw);
        }

        double confidence = Math.max(0.0, Math.min(1.0, AiHelpers.asDouble(src.get("confidence"), 0.85)));
        double roundedConf = Math.round(confidence * 100.0) / 100.0;
        String imageQuality = AiHelpers.str(src.get("imageQuality"), "clear").trim().toLowerCase(Locale.ROOT);
        if (!Set.of("clear", "blurry", "partial").contains(imageQuality)) {
            imageQuality = confidence < 0.55 ? "blurry" : "clear";
        }
        List<String> detectedDishes = cleanStringList(src.get("detectedDishes"), 6);
        int dishCount = Math.max(1, AiHelpers.asInt(src.get("dishCount"), Math.max(1, detectedDishes.size())));
        if (dishCount > 1 && detectedDishes.isEmpty() && !dishNameRaw.isEmpty()) {
            detectedDishes = List.of(dishNameRaw);
        }
        String confidenceLevel = ("blurry".equals(imageQuality) || confidence < 0.55)
                ? "low"
                : (confidence >= 0.80 ? "high" : "medium");

        FamilyMeta famMeta = CULINARY_FAMILIES.get(family);
        boolean isDrink = src.containsKey("isDrink") && src.get("isDrink") != null
                ? AiHelpers.asBool(src.get("isDrink"))
                : (famMeta != null && famMeta.isDrink());
        boolean isBroth = src.containsKey("isBroth") && src.get("isBroth") != null
                ? AiHelpers.asBool(src.get("isBroth"))
                : (famMeta != null && famMeta.isBroth());

        boolean isFood = src.containsKey("isFood") && src.get("isFood") != null
                ? AiHelpers.asBool(src.get("isFood"))
                : !dishNameRaw.isEmpty();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("isFood", isFood);
        out.put("confidence", roundedConf);
        out.put("detectionConfidence", roundedConf);
        out.put("confidenceLevel", confidenceLevel);
        out.put("imageQuality", imageQuality);
        out.put("dishCount", dishCount);
        out.put("detectedDishes", detectedDishes);
        out.put("dishName", truncate(dishNameRaw.isEmpty() ? "Món ăn trong ảnh" : dishNameRaw, 120));
        out.put("dishFamily", family);
        out.put("category", truncate(categoryRaw, 60));
        out.put("mainProtein", AiHelpers.str(src.get("mainProtein"), "none").trim().toLowerCase(Locale.ROOT));
        out.put("cookingMethod", AiHelpers.str(src.get("cookingMethod"), "other").trim().toLowerCase(Locale.ROOT));
        out.put("isDrink", isDrink);
        out.put("isBroth", isBroth);
        out.put("ingredients", cleanStringList(src.get("ingredients"), 8));
        out.put("flavorProfile", cleanStringList(src.get("flavorProfile"), 5));
        out.put("searchKeywords", cleanStringList(src.get("searchKeywords"), 10));
        out.put("similarDishes", cleanStringList(src.get("similarDishes"), 6));
        out.put("visualSummary", truncate(AiHelpers.str(src.get("visualSummary"), "").trim(), 260));
        out.put("safetyDisclaimer", "AI chỉ quan sát bên ngoài ảnh, không thể kiểm chứng thành phần ẩn hoặc chất gây dị ứng — vui lòng xác nhận với quán trước khi đặt.");
        return out;
    }

    private List<Map<String, Object>> loadCatalogForVisualMatch(long ceiling) {
        return jdbc.queryForList("""
                SELECT d.id, d.store_id, d.name, d.description, d.price, d.image_url,
                       COALESCE(mc.name, '') AS category, d.is_available, s.name AS store_name
                FROM dishes d
                JOIN stores s ON s.id = d.store_id
                LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id
                WHERE d.deleted_at IS NULL
                  AND d.is_available = 1
                  AND (d.stock_quantity IS NULL OR d.stock_quantity > 0)
                  AND s.deleted_at IS NULL
                  AND s.status = 'active'
                  AND s.is_open = 1
                  AND d.price <= ?
                ORDER BY d.id ASC
                LIMIT 250
                """, ceiling);
    }

    private List<RankedMatch> rankSimilarDishes(
            List<Map<String, Object>> rows,
            Map<String, Object> vision,
            String userCaption,
            boolean wantCheap) {
        String capFolded = fold(userCaption);
        boolean wantNoSpicy = capFolded.contains("khong cay") || capFolded.contains("khong ot") || capFolded.contains("it cay");
        boolean wantVeg = capFolded.contains("chay") || capFolded.contains("thuan chay");

        String visionName = AiHelpers.str(vision.get("dishName"), "");
        String visionNameFolded = fold(visionName);
        List<String> visionNameTokens = significantTokens(visionNameFolded);
        Set<String> visionKeywords = new LinkedHashSet<>();
        if (!visionNameFolded.isEmpty()) visionKeywords.add(visionNameFolded);
        String visCatFolded = fold(AiHelpers.str(vision.get("category"), ""));
        if (!visCatFolded.isEmpty()) visionKeywords.add(visCatFolded);
        for (String k : asStrList(vision.get("searchKeywords"))) {
            String f = fold(k);
            if (!f.isEmpty()) visionKeywords.add(f);
        }
        for (String k : asStrList(vision.get("similarDishes"))) {
            String f = fold(k);
            if (!f.isEmpty()) visionKeywords.add(f);
        }
        List<String> visionIngredients = asStrList(vision.get("ingredients")).stream().map(FoodVisionMatcherService::fold).toList();
        String visionFamily = AiHelpers.str(vision.get("dishFamily"), "other");
        List<String> relatedFamilies = CULINARY_FAMILIES.containsKey(visionFamily)
                ? CULINARY_FAMILIES.get(visionFamily).related() : List.of();
        boolean visionIsDrink = Boolean.TRUE.equals(vision.get("isDrink"));
        boolean visionIsBroth = Boolean.TRUE.equals(vision.get("isBroth"));
        String visionProtein = AiHelpers.str(vision.get("mainProtein"), "none");
        String visionMethod = AiHelpers.str(vision.get("cookingMethod"), "other");

        List<RankedMatch> scored = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String nameFolded = fold(AiHelpers.str(row.get("name"), ""));
            String catFolded = fold(AiHelpers.str(row.get("category"), ""));
            String descFolded = fold(AiHelpers.str(row.get("description"), ""));
            String fullText = (nameFolded + " " + catFolded + " " + descFolded).trim();

            if (wantNoSpicy && (fullText.contains("cay") || fullText.contains("ot") || fullText.contains("sa te"))
                    && !fullText.contains("khong cay")) {
                continue;
            }
            if (wantVeg && !containsAny(fullText, "chay", "rau", "dau hu", "dau phu", "nam", "salad", "trai cay")) {
                continue;
            }

            String dishFamily = inferFamilyFromText(nameFolded + " " + catFolded);
            FamilyMeta dishMeta = CULINARY_FAMILIES.get(dishFamily);
            boolean dishIsDrink = (dishMeta != null && dishMeta.isDrink())
                    || containsAny(nameFolded + " " + catFolded, "tra sua", "tra dao", "ca phe", "cafe", "nuoc ep", "sinh to", "matcha", "latte");
            if (visionIsDrink != dishIsDrink) {
                continue;
            }

            double score = 0.0;
            List<String> reasons = new ArrayList<>();

            // Trục 1: Tên món & từ khóa (tối đa 42đ)
            double kwScore = 0.0;
            if (!visionNameFolded.isEmpty() && (nameFolded.contains(visionNameFolded) || visionNameFolded.contains(nameFolded))) {
                kwScore += 34.0;
            }
            int tokenHits = 0;
            for (String tok : visionNameTokens) {
                if (nameFolded.contains(tok)) tokenHits++;
            }
            if (!visionNameTokens.isEmpty()) {
                kwScore = Math.max(kwScore, Math.round(((double) tokenHits / visionNameTokens.size()) * 340.0) / 10.0);
            }
            for (String kw : visionKeywords) {
                if (kw.length() < 3) continue;
                if (nameFolded.contains(kw)) {
                    kwScore += 10.0;
                } else if ((catFolded + " " + descFolded).contains(kw)) {
                    kwScore += 4.5;
                }
            }
            score += Math.min(42.0, kwScore);

            // Trục 2: Nhóm ẩm thực (tối đa 24đ)
            if (!"other".equals(visionFamily) && dishFamily.equals(visionFamily)) {
                score += 24.0;
                String visCat = AiHelpers.str(vision.get("category"), "");
                reasons.add("cùng nhóm món " + (visCat.isEmpty() ? "tương đồng" : visCat.toLowerCase(Locale.ROOT)));
            } else if (!"other".equals(visionFamily) && relatedFamilies.contains(dishFamily)) {
                score += 14.0;
                reasons.add("phong cách ẩm thực tương đồng gần");
            }

            // Trục 3: Đạm & nguyên liệu chính (tối đa 16đ)
            double ingScore = 0.0;
            List<String> matchedIngs = new ArrayList<>();
            if (!"none".equals(visionProtein) && PROTEIN_MAP.containsKey(visionProtein)) {
                for (String pKw : PROTEIN_MAP.get(visionProtein)) {
                    if (fullText.contains(pKw)) {
                        ingScore += 10.0;
                        matchedIngs.add(pKw);
                        break;
                    }
                }
            }
            for (String ing : visionIngredients) {
                if (ing.length() < 3) continue;
                if (fullText.contains(ing)) {
                    ingScore += 4.0;
                    matchedIngs.add(ing);
                }
            }
            score += Math.min(16.0, ingScore);
            if (!matchedIngs.isEmpty()) {
                reasons.add("chung nguyên liệu (" + String.join(", ", matchedIngs.stream().distinct().limit(2).toList()) + ")");
            }

            // Trục 4: Cách chế biến & nước/khô (tối đa 12đ)
            double methodScore = 0.0;
            if (!"other".equals(visionMethod) && METHOD_MAP.containsKey(visionMethod)) {
                for (String mKw : METHOD_MAP.get(visionMethod)) {
                    if (fullText.contains(mKw)) {
                        methodScore += 8.0;
                        reasons.add("cùng kiểu chế biến " + vietnameseMethodLabel(visionMethod));
                        break;
                    }
                }
            }
            boolean dishIsBroth = dishMeta != null && dishMeta.isBroth();
            if (!visionIsDrink && visionIsBroth == dishIsBroth && !"other".equals(dishFamily)) {
                methodScore += 4.0;
            }
            score += Math.min(12.0, methodScore);

            // Trục 5: Ngân sách tiết kiệm (tối đa 6đ)
            if (wantCheap) {
                double price = AiHelpers.asDouble(row.get("price"), 0);
                if (price > 0 && price <= 45_000) score += 6.0;
                else if (price <= 65_000) score += 3.0;
            }

            if (score < 12.0) continue;

            int matchPct = (int) Math.max(58, Math.min(99, Math.round(48 + score * 0.54)));
            String tier = matchPct >= 82 ? "exact" : (matchPct >= 68 ? "similar" : "fallback");
            String reason = buildDishReason(tier, matchPct, reasons, visionName);
            scored.add(new RankedMatch(row, score, matchPct, tier, reason));
        }

        scored.sort((a, b) -> {
            int cmp = Double.compare(b.rawScore(), a.rawScore());
            if (cmp != 0) return cmp;
            return Long.compare(FinanceHelpers.asLong(a.row().get("id")), FinanceHelpers.asLong(b.row().get("id")));
        });
        return scored;
    }

    private Map<String, Object> toRecommendationDto(RankedMatch m, String budgetScope) {
        Map<String, Object> d = m.row();
        double price = AiHelpers.asDouble(d.get("price"), 0);
        double estTotal = "total".equals(budgetScope) ? price + DEFAULT_DELIVERY_FEE_VND : price;

        Map<String, Object> dishDto = new LinkedHashMap<>();
        dishDto.put("id", String.valueOf(d.get("id")));
        dishDto.put("name", AiHelpers.str(d.get("name"), ""));
        dishDto.put("price", price);
        dishDto.put("imageUrl", AiHelpers.str(d.get("image_url"), ""));
        dishDto.put("description", AiHelpers.str(d.get("description"), ""));
        dishDto.put("category", AiHelpers.str(d.get("category"), ""));
        dishDto.put("available", AiHelpers.asBool(d.get("is_available")));
        dishDto.put("restaurantId", String.valueOf(d.get("store_id")));

        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("dish", dishDto);
        rec.put("restaurantName", AiHelpers.str(d.get("store_name"), ""));
        rec.put("reason", m.reason());
        rec.put("estimatedTotal", estTotal);
        rec.put("matchScore", m.matchScore());
        rec.put("similarityIndex", m.matchScore());
        rec.put("matchTier", m.matchTier());
        return rec;
    }

    private static String inferFamilyFromText(String text) {
        String folded = fold(text);
        if (folded.isEmpty()) return "other";
        String bestFam = "other";
        int bestScore = 0;
        for (var e : CULINARY_FAMILIES.entrySet()) {
            int sc = 0;
            for (String kw : e.getValue().keywords()) {
                if (folded.contains(kw)) {
                    sc += kw.length() >= 6 ? 4 : 2;
                }
            }
            if (sc > bestScore) {
                bestScore = sc;
                bestFam = e.getKey();
            }
        }
        return bestFam;
    }

    private static String composeVietnameseReply(Map<String, Object> vision, List<Map<String, Object>> recs) {
        String name = AiHelpers.str(vision.get("dishName"), "món ăn trong ảnh");
        String summary = AiHelpers.str(vision.get("visualSummary"), "").trim();
        List<String> flavors = asStrList(vision.get("flavorProfile"));
        String flavorNote = flavors.isEmpty() ? ""
                : " (gợi ý hương vị bề ngoài: " + String.join(", ", flavors.stream().limit(3).toList()) + ")";
        String quality = AiHelpers.str(vision.get("imageQuality"), "clear");
        String confLevel = AiHelpers.str(vision.get("confidenceLevel"), "high");
        int dishCount = AiHelpers.asInt(vision.get("dishCount"), 1);
        List<String> detected = asStrList(vision.get("detectedDishes"));
        String allergyNote = "Lưu ý: AI chỉ nhận diện bề ngoài từ ảnh, không thể kiểm chứng thành phần ẩn hay dị ứng — nếu cần tránh nguyên liệu, mình hãy xác nhận với quán trước khi đặt nhé.";

        String lead;
        if ("blurry".equals(quality) || "low".equals(confLevel)) {
            lead = "Ảnh hơi mờ hoặc thiếu sáng nên mình chưa chắc chắn 100% — tạm đoán gần giống " + name
                    + ". Bạn có thể chụp rõ nét hơn hoặc nhắn tên món để mình tìm chuẩn hơn nhé.";
        } else if (dishCount > 1) {
            String listStr = detected.isEmpty() ? "" : " (" + String.join(", ", detected.stream().limit(4).toList()) + ")";
            lead = "Mình thấy trong ảnh có nhiều món (" + dishCount + " món)" + listStr
                    + ". Tạm thời mình đang đối chiếu theo món nổi bật nhất là " + name
                    + " — nếu bạn muốn tìm món nào khác trong bàn ăn, cứ nhắn tên món đó nhé!";
        } else {
            lead = "Mình nhận diện món trong ảnh gần giống " + name + flavorNote + ".";
        }

        if (recs.isEmpty()) {
            return lead + (summary.isEmpty() ? "" : " " + summary)
                    + " Hiện thực đơn đang mở bán chưa có món tương đồng sát (hoặc vượt ngân sách bạn chọn). Bạn thử nới ngân sách hoặc nhắn thêm món muốn đổi sang nhé!\n"
                    + allergyNote;
        }
        return lead + " Mình gợi ý " + recs.size() + " món tương đồng đang mở bán trên FoodHub:"
                + (!summary.isEmpty() && !"blurry".equals(quality) ? "\n" + summary : "")
                + "\n" + allergyNote;
    }

    private static String buildDishReason(String tier, int pct, List<String> reasons, String detectedName) {
        String prefix = "exact".equals(tier)
                ? "Mức tương đồng thực đơn cao (" + pct + "/100)"
                : "Tương đồng thực đơn (" + pct + "/100)";
        if (!reasons.isEmpty()) {
            List<String> uniq = reasons.stream().distinct().limit(2).toList();
            return prefix + " · " + String.join(", ", uniq) + ".";
        }
        return prefix + " với món " + detectedName + " trong ảnh bạn gửi.";
    }

    private static String vietnameseMethodLabel(String method) {
        return switch (method) {
            case "nuong" -> "nướng thơm";
            case "chien" -> "chiên/rán giòn";
            case "xao" -> "xào/sốt đậm đà";
            case "nuoc" -> "món nước nóng hổi";
            case "tron" -> "trộn/cuốn thanh mát";
            case "pha_che" -> "pha chế giải khát";
            default -> "tương đồng";
        };
    }

    private static List<String> significantTokens(String folded) {
        Set<String> stop = Set.of("mon", "an", "do", "uong", "nuoc", "co", "va", "voi", "kem", "sot",
                "dia", "to", "bat", "phan", "ly", "coc", "trong", "anh", "cua", "mot");
        List<String> out = new ArrayList<>();
        for (String p : folded.split("[^a-z0-9]+")) {
            if (p.length() >= 2 && !stop.contains(p) && !out.contains(p)) {
                out.add(p);
            }
        }
        return out;
    }

    private static List<String> cleanStringList(Object raw, int max) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o == null) continue;
                String s = o.toString().trim();
                if (!s.isEmpty() && !out.contains(s)) {
                    out.add(truncate(s, 80));
                    if (out.size() >= max) break;
                }
            }
        }
        return out;
    }

    private static List<String> asStrList(Object raw) {
        return cleanStringList(raw, 20);
    }

    private static String fold(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .replace('đ', 'd')
                .replace('Đ', 'D')
                .toLowerCase(Locale.ROOT)
                .trim();
    }

    private static boolean containsAny(String h, String... needles) {
        for (String n : needles) {
            if (h.contains(n)) return true;
        }
        return false;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static Map<String, FamilyMeta> buildFamilies() {
        Map<String, FamilyMeta> m = new LinkedHashMap<>();
        m.put("pho", new FamilyMeta(List.of("pho", "pho bo", "pho ga", "pho tai", "pho tron", "banh pho"), List.of("bun_nuoc", "hu_tieu", "mi_nuoc"), false, true));
        m.put("bun_nuoc", new FamilyMeta(List.of("bun bo", "bun bo hue", "bun rieu", "bun cha ca", "bun thai", "bun moc", "bun ca", "bun"), List.of("pho", "hu_tieu", "mi_nuoc", "banh_canh"), false, true));
        m.put("bun_kho", new FamilyMeta(List.of("bun thit nuong", "bun dau", "bun cha", "bun tron", "bun nem"), List.of("com", "cuon", "bun_nuoc"), false, false));
        m.put("hu_tieu", new FamilyMeta(List.of("hu tieu", "hu tieu nam vang", "mi quang"), List.of("pho", "bun_nuoc", "mi_nuoc"), false, true));
        m.put("banh_canh", new FamilyMeta(List.of("banh canh", "banh canh cua", "banh canh gio heo"), List.of("hu_tieu", "bun_nuoc", "chao"), false, true));
        m.put("mi_nuoc", new FamilyMeta(List.of("mi cay", "my cay", "ramen", "udon", "mi van than", "mi nuoc"), List.of("mi_kho", "pho", "bun_nuoc", "hu_tieu"), false, true));
        m.put("mi_kho", new FamilyMeta(List.of("mi xao", "my xao", "mi y", "spaghetti", "pasta", "mi tron", "pad thai"), List.of("mi_nuoc", "com", "an_nhanh"), false, false));
        m.put("com", new FamilyMeta(List.of("com", "com tam", "com suon", "com ga", "com chien", "com rang", "com tho", "com nieu", "com bo"), List.of("nuong", "ga_ran", "bun_kho"), false, false));
        m.put("chao", new FamilyMeta(List.of("chao", "chao ga", "chao suon", "sup", "sup cua"), List.of("pho", "banh_canh"), false, true));
        m.put("banh_mi", new FamilyMeta(List.of("banh mi", "banh my", "banh mi thit", "banh mi op la", "sandwich"), List.of("an_nhanh", "xoi"), false, false));
        m.put("xoi", new FamilyMeta(List.of("xoi", "xoi man", "xoi ga", "xoi xeo"), List.of("com", "banh_mi"), false, false));
        m.put("nuong", new FamilyMeta(List.of("suon nuong", "thit nuong", "bbq", "ba chi nuong", "bo nuong", "ga nuong", "nuong"), List.of("com", "ga_ran", "lau", "hai_san"), false, false));
        m.put("ga_ran", new FamilyMeta(List.of("ga ran", "ga chien", "ga sot", "canh ga", "dui ga", "ga vien"), List.of("an_nhanh", "nuong", "com"), false, false));
        m.put("an_nhanh", new FamilyMeta(List.of("pizza", "burger", "hamburger", "khoai tay chien", "hotdog", "tokbokki", "kimbap", "sushi"), List.of("ga_ran", "banh_mi", "mi_kho", "an_vat"), false, false));
        m.put("lau", new FamilyMeta(List.of("lau", "lau thai", "lau bo", "lau ga", "lau hai san"), List.of("nuong", "hai_san", "mi_nuoc"), false, true));
        m.put("hai_san", new FamilyMeta(List.of("hai san", "tom", "cua", "ghe", "muc", "bach tuoc", "oc", "ca hoi"), List.of("nuong", "lau", "com"), false, false));
        m.put("cuon", new FamilyMeta(List.of("goi cuon", "nem cuon", "cha gio", "banh cuon", "banh xeo", "salad", "goi"), List.of("bun_kho", "an_vat"), false, false));
        m.put("an_vat", new FamilyMeta(List.of("banh trang", "ca vien chien", "xien que", "banh bao", "ha cao", "dimsum"), List.of("an_nhanh", "cuon", "ga_ran"), false, false));
        m.put("tra_sua", new FamilyMeta(List.of("tra sua", "tran chau", "kem cheese", "matcha", "milk tea"), List.of("tra_trai_cay", "ca_phe", "trang_mieng"), true, false));
        m.put("tra_trai_cay", new FamilyMeta(List.of("tra dao", "tra vai", "tra tac", "tra chanh", "tra trai cay", "nuoc ep", "sinh to", "soda"), List.of("tra_sua", "ca_phe", "trang_mieng"), true, false));
        m.put("ca_phe", new FamilyMeta(List.of("ca phe", "cafe", "coffee", "bac xiu", "espresso", "latte", "cappuccino"), List.of("tra_sua", "tra_trai_cay", "trang_mieng"), true, false));
        m.put("trang_mieng", new FamilyMeta(List.of("che", "kem", "banh ngot", "banh kem", "tiramisu", "flan", "sua chua"), List.of("tra_sua", "tra_trai_cay", "ca_phe"), false, false));
        return m;
    }

    private record RankedMatch(Map<String, Object> row, double rawScore, int matchScore, String matchTier, String reason) { }

    public record VisionMatchOutcome(
            String message,
            String preferences,
            boolean catalogLimited,
            List<Map<String, Object>> recommendations,
            String source,
            String kind,
            Map<String, Object> visionAnalysis,
            AiLlmClient.LlmResult llmResult) { }
}

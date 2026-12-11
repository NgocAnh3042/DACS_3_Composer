package com.example.backend.recommendation;

import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.recommendation.RecommendationDtos.PreferencesDto;
import com.example.backend.recommendation.RecommendationDtos.RecommendationsResponseDto;
import com.example.backend.recommendation.RecommendationDtos.RecommendedDishDto;
import com.example.backend.recommendation.RecommendationRepository.EligibleDishRow;
import com.example.backend.recommendation.RecommendationRepository.HistoryRow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class RecommendationService {
    public static final double WEIGHT_TEXT = 0.40;
    public static final double WEIGHT_CATEGORY = 0.25;
    public static final double WEIGHT_RECENCY = 0.20;
    public static final double WEIGHT_FREQUENCY = 0.15;
    public static final double DEFAULT_RECENCY_LAMBDA = 0.08;
    public static final int DEFAULT_FREQ_CAP = 10;
    public static final long CACHE_TTL_MS = 180_000L;
    private static final int MAX_CACHE_ENTRIES = 1000;

    private static final Set<String> GENERIC_WORDS = Set.of("mon", "an", "do", "banh", "nuoc", "quan", "cua", "cho", "voi");
    private static final Pattern VARIANT_SUFFIX = Pattern.compile("\\b(size [sml]|co [sml]|combo \\d+|phan \\d+|nho|vua|lon|dac biet)\\b");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private static final Map<String, List<String>> SYNONYMS;
    static {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("ga ran", List.of("ga chien", "ga gion", "ga sot", "fried chicken", "ga lac"));
        m.put("ga chien", List.of("ga ran", "ga gion", "ga sot", "fried chicken"));
        m.put("ga gion", List.of("ga ran", "ga chien", "ga sot"));
        m.put("ga sot", List.of("ga ran", "ga chien", "ga gion"));
        m.put("tra sua", List.of("milk tea", "tran chau", "matcha", "tra dao", "tra trai cay"));
        m.put("matcha", List.of("tra sua", "matcha latte", "tra xanh"));
        m.put("tra dao", List.of("tra sua", "tra trai cay", "do uong"));
        m.put("com tam", List.of("com suon", "com ga", "com"));
        m.put("com ga", List.of("com", "ga gion", "ga ran"));
        m.put("com", List.of("com tam", "com ga", "com suon", "bibimbap"));
        m.put("pizza", List.of("banh pizza", "pizza hai san"));
        m.put("mi cay", List.of("mi kim chi", "mi han", "mi y", "mi"));
        m.put("mi", List.of("mi cay", "mi kim chi", "mi y", "ramen", "udon"));
        m.put("bun", List.of("bun bo", "bun cha", "bun rieu", "pho"));
        m.put("lau", List.of("lau bo", "lau hai san", "lau thai"));
        m.put("an vat", List.of("tokbokki", "chuoi", "nem", "goi cuon", "kem", "sundae", "banh"));
        m.put("trang mieng", List.of("kem", "sundae", "banh xoai", "chuoi"));
        SYNONYMS = Map.copyOf(m);
    }

    private record CacheEntry(long userId, long expiresAtMs, RecommendationsResponseDto response) { }
    private record InterestProfile(String query, int frequency, Instant lastAt, double daysSince) { }
    private record ScoredDish(EligibleDishRow dish, double score) { }

    private final RecommendationRepository repo;
    private final SearchHistoryService historyService;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public RecommendationService(RecommendationRepository repo, SearchHistoryService historyService) {
        this.repo = repo;
        this.historyService = historyService;
    }

    public void invalidateUserCache(long userId) {
        cache.entrySet().removeIf(e -> e.getValue().userId() == userId);
    }

    public RecommendationsResponseDto recommend(FirebasePrincipal principal, Integer limitParam) {
        long userId = SearchHistoryService.requireUserId(principal);
        int limit = Math.max(1, Math.min(20, limitParam == null ? 10 : limitParam));
        PreferencesDto prefs = historyService.getPreferencesForUser(userId);
        String cacheKey = userId + ":" + limit + ":" + (prefs.searchPersonalizationEnabled() ? "1" : "0");

        long nowMs = System.currentTimeMillis();
        CacheEntry cached = cache.get(cacheKey);
        if (cached != null && cached.expiresAtMs() > nowMs) {
            return cached.response();
        }

        List<EligibleDishRow> dishes = repo.fetchEligibleDishes();
        if (dishes.isEmpty()) {
            return new RecommendationsResponseDto(true, "popular", "Món phổ biến hôm nay", List.of());
        }

        if (!prefs.searchPersonalizationEnabled()) {
            RecommendationsResponseDto res = buildPopularResponse(dishes, limit);
            putCache(cacheKey, userId, nowMs, res);
            return res;
        }

        List<HistoryRow> history = historyService.listRows(userId, 60);
        if (history.isEmpty()) {
            RecommendationsResponseDto res = buildPopularResponse(dishes, limit);
            putCache(cacheKey, userId, nowMs, res);
            return res;
        }

        List<InterestProfile> profile = buildInterestProfile(history, Instant.now());
        if (profile.isEmpty()) {
            RecommendationsResponseDto res = buildPopularResponse(dishes, limit);
            putCache(cacheKey, userId, nowMs, res);
            return res;
        }

        List<ScoredDish> scored = new ArrayList<>();
        for (EligibleDishRow dish : dishes) {
            double bestScore = 0.0;
            for (InterestProfile interest : profile) {
                double textSim = textSimilarity(interest.query(), dish);
                double catSim = categorySimilarity(interest.query(), dish);
                if (textSim <= 0.0 && catSim <= 0.0) continue;
                double recency = Math.exp(-DEFAULT_RECENCY_LAMBDA * Math.max(0.0, interest.daysSince()));
                double frequency = Math.min(1.0, Math.log(1.0 + interest.frequency()) / Math.log(1.0 + DEFAULT_FREQ_CAP));
                double score = (WEIGHT_TEXT * textSim) + (WEIGHT_CATEGORY * catSim)
                        + (WEIGHT_RECENCY * recency) + (WEIGHT_FREQUENCY * frequency);
                if (score > bestScore) {
                    bestScore = score;
                }
            }
            if (bestScore > 0.0) {
                scored.add(new ScoredDish(dish, round4(bestScore)));
            }
        }

        if (scored.isEmpty()) {
            RecommendationsResponseDto res = buildPopularResponse(dishes, limit);
            putCache(cacheKey, userId, nowMs, res);
            return res;
        }

        scored.sort((a, b) -> {
            int cmp = Double.compare(b.score(), a.score());
            if (cmp != 0) return cmp;
            int rcmp = Double.compare(b.dish().ratingAvg(), a.dish().ratingAvg());
            return rcmp != 0 ? rcmp : Long.compare(b.dish().id(), a.dish().id());
        });

        List<ScoredDish> diverse = applyDiversity(scored, limit, 3);
        List<RecommendedDishDto> items = diverse.stream()
                .map(s -> formatDish(s.dish(), s.score()))
                .toList();
        RecommendationsResponseDto result = new RecommendationsResponseDto(true, "personalized", "Dành riêng cho bạn", items);
        putCache(cacheKey, userId, nowMs, result);
        return result;
    }

    private RecommendationsResponseDto buildPopularResponse(List<EligibleDishRow> dishes, int limit) {
        Map<Long, Integer> orderCounts = repo.dishOrderCounts();
        List<ScoredDish> sorted = dishes.stream()
                .sorted((a, b) -> {
                    int qa = orderCounts.getOrDefault(a.id(), 0);
                    int qb = orderCounts.getOrDefault(b.id(), 0);
                    if (qa != qb) return Integer.compare(qb, qa);
                    int rc = Double.compare(b.ratingAvg(), a.ratingAvg());
                    return rc != 0 ? rc : Long.compare(b.id(), a.id());
                })
                .map(d -> new ScoredDish(d, 0.0))
                .toList();

        List<ScoredDish> diverse = applyDiversity(sorted, limit, 3);
        List<RecommendedDishDto> items = diverse.stream()
                .map(s -> formatDish(s.dish(), null))
                .toList();
        return new RecommendationsResponseDto(true, "popular", "Món phổ biến hôm nay", items);
    }

    private static List<InterestProfile> buildInterestProfile(List<HistoryRow> history, Instant now) {
        Map<String, int[]> freqMap = new LinkedHashMap<>();
        Map<String, Instant> lastMap = new LinkedHashMap<>();
        for (HistoryRow item : history) {
            String norm = item.normalizedQuery();
            if (norm == null || norm.isEmpty()) continue;
            freqMap.computeIfAbsent(norm, ignored -> new int[1])[0]++;
            Instant prev = lastMap.get(norm);
            if (prev == null || item.searchedAt().isAfter(prev)) {
                lastMap.put(norm, item.searchedAt());
            }
        }
        List<InterestProfile> out = new ArrayList<>(freqMap.size());
        for (var entry : freqMap.entrySet()) {
            String norm = entry.getKey();
            Instant last = lastMap.get(norm);
            double daysSince = Math.max(0.0, (now.getEpochSecond() - last.getEpochSecond()) / 86400.0);
            out.add(new InterestProfile(norm, entry.getValue()[0], last, daysSince));
        }
        return out;
    }

    public static double textSimilarity(String normalizedQuery, EligibleDishRow dish) {
        String name = SearchHistoryService.normalizeQuery(dish.name());
        String desc = SearchHistoryService.normalizeQuery(dish.description());
        String store = SearchHistoryService.normalizeQuery(dish.restaurantName());
        String combined = (name + " " + desc).trim();
        if (normalizedQuery.isEmpty() || combined.isEmpty()) return 0.0;

        if (name.equals(normalizedQuery)) return 1.0;
        if ((" " + name + " ").contains(" " + normalizedQuery + " ")) return 0.92;
        if (name.contains(normalizedQuery)) return 0.85;

        if (!desc.isEmpty() && (" " + desc + " ").contains(" " + normalizedQuery + " ")) return 0.65;
        if (!store.isEmpty() && (" " + store + " ").contains(" " + normalizedQuery + " ")) return 0.55;

        List<String> qTokens = Arrays.stream(normalizedQuery.split(" "))
                .filter(t -> t.length() >= 2 && !GENERIC_WORDS.contains(t))
                .toList();
        if (!qTokens.isEmpty()) {
            Set<String> nameTokens = new HashSet<>(Arrays.asList(name.split(" ")));
            Set<String> allTokens = new HashSet<>(Arrays.asList(combined.split(" ")));
            int nameHits = 0;
            int allHits = 0;
            for (String qt : qTokens) {
                if (nameTokens.contains(qt)) nameHits++;
                if (allTokens.contains(qt)) allHits++;
            }
            double nameRatio = (double) nameHits / qTokens.size();
            double allRatio = (double) allHits / qTokens.size();
            if (nameHits > 0 && nameRatio >= 0.5) return round4(0.55 + 0.30 * nameRatio);
            if (allHits > 0 && allRatio >= 0.5) return round4(0.35 + 0.25 * allRatio);
        }

        double bestSyn = 0.0;
        for (var entry : SYNONYMS.entrySet()) {
            String key = entry.getKey();
            if (normalizedQuery.equals(key) || (" " + normalizedQuery + " ").contains(" " + key + " ")) {
                for (String syn : entry.getValue()) {
                    if ((" " + name + " ").contains(" " + syn + " ")) {
                        bestSyn = Math.max(bestSyn, 0.68);
                    } else if (!desc.isEmpty() && (" " + desc + " ").contains(" " + syn + " ")) {
                        bestSyn = Math.max(bestSyn, 0.50);
                    }
                }
            }
        }
        return bestSyn;
    }

    public static double categorySimilarity(String normalizedQuery, EligibleDishRow dish) {
        String menuCat = SearchHistoryService.normalizeQuery(dish.category());
        String platCat = SearchHistoryService.normalizeQuery(dish.platformCategory());
        List<String> cats = new ArrayList<>(2);
        if (!menuCat.isEmpty()) cats.add(menuCat);
        if (!platCat.isEmpty()) cats.add(platCat);
        if (cats.isEmpty() || normalizedQuery.isEmpty()) return 0.0;

        for (String cat : cats) {
            if (cat.equals(normalizedQuery)) return 1.0;
            if ((" " + cat + " ").contains(" " + normalizedQuery + " ")
                    || (" " + normalizedQuery + " ").contains(" " + cat + " ")) {
                return 0.80;
            }
        }

        for (var entry : SYNONYMS.entrySet()) {
            String key = entry.getKey();
            boolean queryInGroup = normalizedQuery.equals(key) || entry.getValue().contains(normalizedQuery);
            if (!queryInGroup) continue;
            for (String cat : cats) {
                if (cat.equals(key) || entry.getValue().contains(cat) || (" " + cat + " ").contains(" " + key + " ")) {
                    return 0.65;
                }
            }
        }
        return 0.0;
    }

    private static List<ScoredDish> applyDiversity(List<ScoredDish> ranked, int limit, int maxPerStore) {
        List<ScoredDish> selected = new ArrayList<>();
        List<ScoredDish> overflow = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        Map<String, Integer> seenRoots = new HashMap<>();
        Map<Long, Integer> storeCounts = new HashMap<>();

        for (ScoredDish item : ranked) {
            long id = item.dish().id();
            if (!seenIds.add(id)) continue;
            long storeId = item.dish().storeId();
            String root = dishNameRoot(item.dish().name());
            int rootCount = seenRoots.getOrDefault(root, 0);
            int storeCount = storeCounts.getOrDefault(storeId, 0);
            if (rootCount >= 1 || storeCount >= maxPerStore) {
                overflow.add(item);
                continue;
            }
            selected.add(item);
            seenRoots.put(root, rootCount + 1);
            storeCounts.put(storeId, storeCount + 1);
            if (selected.size() >= limit) break;
        }
        if (selected.size() < limit && !overflow.isEmpty()) {
            for (ScoredDish item : overflow) {
                selected.add(item);
                if (selected.size() >= limit) break;
            }
        }
        return selected;
    }

    private static String dishNameRoot(String name) {
        String norm = SearchHistoryService.normalizeQuery(name);
        String stripped = VARIANT_SUFFIX.matcher(norm).replaceAll("");
        return MULTI_SPACE.matcher(stripped).replaceAll(" ").trim();
    }

    private static RecommendedDishDto formatDish(EligibleDishRow r, Double score) {
        String cat = !r.category().isEmpty() ? r.category() : (!r.platformCategory().isEmpty() ? r.platformCategory() : "Tất cả");
        return new RecommendedDishDto(
                Long.toString(r.id()),
                r.id(),
                r.name(),
                r.name(),
                r.price(),
                r.imageUrl(),
                cat,
                r.description(),
                true,
                Long.toString(r.storeId()),
                r.restaurantName(),
                score);
    }

    private void putCache(String key, long userId, long nowMs, RecommendationsResponseDto response) {
        if (cache.size() >= MAX_CACHE_ENTRIES) {
            cache.entrySet().removeIf(e -> e.getValue().expiresAtMs() <= nowMs);
            if (cache.size() >= MAX_CACHE_ENTRIES) cache.clear();
        }
        cache.put(key, new CacheEntry(userId, nowMs + CACHE_TTL_MS, response));
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}

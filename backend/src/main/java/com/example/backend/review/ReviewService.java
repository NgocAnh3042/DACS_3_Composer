package com.example.backend.review;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.review.ReviewDtos.CreateDishReviewResponse;
import com.example.backend.review.ReviewDtos.CreateOrderReviewResponse;
import com.example.backend.review.ReviewDtos.DishReviewItemDto;
import com.example.backend.review.ReviewDtos.DishReviewsBundleDto;
import com.example.backend.review.ReviewDtos.EligibleOrderDto;
import com.example.backend.review.ReviewDtos.ModerationResponse;
import com.example.backend.review.ReviewDtos.ReviewListItemDto;
import com.example.backend.review.ReviewDtos.SellerReplyResponse;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewService {
    private final ReviewRepository repo;
    private final JdbcTemplate jdbc;

    public ReviewService(ReviewRepository repo, JdbcTemplate jdbc) {
        this.repo = repo;
        this.jdbc = jdbc;
    }

    private record ValidatedDishEntry(long dishId, long orderItemId, int rating, String comment, List<String> images) { }
    private record RecomputeResult(double storeAvg, int storeCount, Double driverAvg, Integer driverCount, Map<Long, double[]> dishStats) { }

    @Transactional
    public Object createReview(FirebasePrincipal principal, Map<String, Object> input) {
        if (principal == null || !"customer".equals(principal.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CUSTOMER_ONLY",
                    "Chỉ khách hàng đã đặt và nhận món thành công mới được gửi đánh giá.");
        }
        Map<String, Object> safeInput = input == null ? Map.of() : input;
        long directDishId = parsePositiveLong(safeInput.get("dishId"));
        Object rawDishRatings = safeInput.get("dishRatings");
        boolean hasDishRatings = rawDishRatings instanceof List<?> l && !l.isEmpty();
        if (directDishId > 0 && !hasDishRatings) {
            return createDishReview(principal, directDishId, safeInput);
        }

        long customerId = requireUserId(principal);
        long orderId = parsePositiveLong(safeInput.get("orderId"));
        if (orderId <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ORDER_ID",
                    "Vui lòng chọn đơn hàng hợp lệ để đánh giá.");
        }

        Integer driverRating = parseNullableInt(safeInput.get("driverRating"));
        if (driverRating != null && (driverRating < 1 || driverRating > 5)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_DRIVER_RATING",
                    "Điểm đánh giá tài xế phải từ 1 đến 5 sao.");
        }
        String storeComment = truncate(stringOrEmpty(safeInput.get("storeComment") != null ? safeInput.get("storeComment") : safeInput.get("comment")), 1500);
        String driverComment = truncate(stringOrEmpty(safeInput.get("driverComment")), 1500);
        List<String> images = StoreOperationalHelper.validateImageUrls(safeInput.get("images"));

        ReviewRepository.OrderTarget ord = repo.findOrderWithDelivery(orderId);
        if (ord == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
        }
        if (ord.customerId() != customerId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ORDER_OWNERSHIP_REQUIRED",
                    "Bạn chỉ được đánh giá đơn hàng của chính mình.");
        }
        if (!"completed".equals(ord.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_COMPLETED",
                    "Bạn cần đặt và nhận món thành công (đơn hoàn tất) mới được đánh giá.");
        }

        Map<Long, ReviewRepository.OrderItemRow> itemsByDish = new LinkedHashMap<>();
        for (var oi : repo.findOrderItemsWithDish(orderId)) {
            if (oi.dishId() > 0 && !itemsByDish.containsKey(oi.dishId())) {
                itemsByDish.put(oi.dishId(), oi);
            }
        }

        Map<Long, ValidatedDishEntry> validatedEntries = new LinkedHashMap<>();
        if (rawDishRatings instanceof List<?> drList && !drList.isEmpty()) {
            for (Object rawItem : drList) {
                if (!(rawItem instanceof Map<?, ?> dr)) continue;
                long did = parsePositiveLong(dr.get("dishId"));
                int stars = parseIntOrZero(dr.get("rating"));
                if (did <= 0 || !itemsByDish.containsKey(did)) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DISH_NOT_IN_ORDER",
                            "Món ăn được đánh giá không nằm trong đơn hàng đã hoàn tất này.");
                }
                if (stars < 1 || stars > 5) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_DISH_RATING",
                            "Số sao đánh giá cho từng món phải từ 1 đến 5 sao.");
                }
                String dComment = truncate(stringOrEmpty(dr.get("comment") != null ? dr.get("comment") : storeComment), 1500);
                List<String> dImages = dr.containsKey("images")
                        ? StoreOperationalHelper.validateImageUrls(dr.get("images"))
                        : images;
                validatedEntries.put(did, new ValidatedDishEntry(did, itemsByDish.get(did).id(), stars, dComment, dImages));
            }
        }

        int storeRating = parseIntOrZero(safeInput.get("storeRating") != null ? safeInput.get("storeRating") : safeInput.get("rating"));
        if (storeRating <= 0 && !validatedEntries.isEmpty()) {
            int sum = validatedEntries.values().stream().mapToInt(ValidatedDishEntry::rating).sum();
            storeRating = (int) Math.round((double) sum / validatedEntries.size());
        }
        if (storeRating < 1 || storeRating > 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_REVIEW_RATING",
                    "Vui lòng chấm điểm từ 1 đến 5 sao.");
        }

        if (validatedEntries.isEmpty() && !itemsByDish.isEmpty()) {
            for (var entry : itemsByDish.entrySet()) {
                validatedEntries.put(entry.getKey(),
                        new ValidatedDishEntry(entry.getKey(), entry.getValue().id(), storeRating, storeComment, images));
            }
        }

        Long existingOrderReviewId = repo.findOrderReviewId(orderId);
        if (existingOrderReviewId != null && !hasDishRatings) {
            throw new ApiException(HttpStatus.CONFLICT, "REVIEW_ALREADY_EXISTS",
                    "Đơn hàng này đã được bạn đánh giá trước đó.");
        }

        Long driverId = ord.driverId();
        if (driverId == null) {
            driverRating = null;
            driverComment = "";
        }

        Set<Long> affectedDishIds = new LinkedHashSet<>(itemsByDish.keySet());
        long reviewId;
        int insertedDishReviews = 0;
        try {
            if (existingOrderReviewId == null) {
                reviewId = repo.insertOrderReview(orderId, customerId, ord.storeId(), driverId,
                        storeRating, driverRating, storeComment, driverComment, repo.toJsonOrNull(images));
            } else {
                reviewId = existingOrderReviewId;
            }

            for (ValidatedDishEntry entry : validatedEntries.values()) {
                if (repo.existsDishReview(orderId, entry.dishId())) {
                    if (existingOrderReviewId != null) {
                        throw new ApiException(HttpStatus.CONFLICT, "DISH_ALREADY_REVIEWED",
                                "Món ăn này trong đơn hàng đã được bạn đánh giá trước đó.");
                    }
                    continue;
                }
                repo.insertDishReview(orderId, entry.orderItemId(), entry.dishId(), ord.storeId(),
                        customerId, entry.rating(), entry.comment(), repo.toJsonOrNull(entry.images()));
                insertedDishReviews++;
                affectedDishIds.add(entry.dishId());
            }
        } catch (DataIntegrityViolationException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "REVIEW_ALREADY_EXISTS",
                    "Đơn hàng hoặc món ăn này đã được đánh giá.");
        }

        RecomputeResult metrics = recomputeStoreAndDriverRatings(ord.storeId(), driverId, orderId, new ArrayList<>(affectedDishIds));
        return new CreateOrderReviewResponse(true, Long.toString(reviewId), insertedDishReviews,
                metrics.storeAvg(), metrics.storeCount(), metrics.driverAvg(), metrics.driverCount());
    }

    @Transactional
    public CreateDishReviewResponse createDishReview(FirebasePrincipal principal, long dishId, Map<String, Object> input) {
        if (principal == null || !"customer".equals(principal.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CUSTOMER_ONLY",
                    "Chỉ khách hàng đã đặt và nhận món thành công mới được đánh giá món ăn.");
        }
        if (dishId <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_DISH_ID", "Mã món ăn không hợp lệ.");
        }
        Map<String, Object> safeInput = input == null ? Map.of() : input;
        int rating = parseIntOrZero(safeInput.get("rating") != null ? safeInput.get("rating") : safeInput.get("storeRating"));
        if (rating < 1 || rating > 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_DISH_RATING",
                    "Vui lòng chọn số sao từ 1 đến 5 sao cho món ăn.");
        }
        String comment = truncate(stringOrEmpty(safeInput.get("comment")), 1500);
        List<String> images = StoreOperationalHelper.validateImageUrls(safeInput.get("images"));
        long customerId = requireUserId(principal);
        long requestedOrderId = parsePositiveLong(safeInput.get("orderId"));

        ReviewRepository.DishRow dish = repo.findDish(dishId);
        if (dish == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "DISH_NOT_FOUND", "Không tìm thấy món ăn.");
        }

        long orderId;
        long orderItemId;
        long storeId;
        if (requestedOrderId > 0) {
            Object[] ord = repo.findOrderDishCheck(dishId, requestedOrderId);
            if (ord == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
            }
            if ((Long) ord[0] != customerId) {
                throw new ApiException(HttpStatus.FORBIDDEN, "ORDER_OWNERSHIP_REQUIRED",
                        "Bạn chỉ được đánh giá món từ đơn hàng của chính mình.");
            }
            if (!"completed".equals(ord[2])) {
                throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_COMPLETED",
                        "Bạn chỉ có thể đánh giá món \"" + dish.name() + "\" sau khi đơn hàng đã được giao và nhận thành công.");
            }
            if (ord[3] == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DISH_NOT_IN_ORDER",
                        "Món \"" + dish.name() + "\" không có trong đơn hàng #" + requestedOrderId + ".");
            }
            if (repo.existsDishReview(requestedOrderId, dishId)) {
                throw new ApiException(HttpStatus.CONFLICT, "DISH_ALREADY_REVIEWED",
                        "Bạn đã đánh giá món ăn này cho đơn hàng #" + requestedOrderId + " rồi.");
            }
            orderId = requestedOrderId;
            orderItemId = (Long) ord[3];
            storeId = (Long) ord[1];
        } else {
            ReviewRepository.EligibleDishOrder elig = repo.findMostRecentUnreviewedCompletedOrder(dishId, customerId);
            if (elig == null) {
                if (repo.hasAnyCompletedOrderForDish(customerId, dishId)) {
                    throw new ApiException(HttpStatus.CONFLICT, "ALL_COMPLETED_ORDERS_REVIEWED",
                            "Bạn đã đánh giá món \"" + dish.name() + "\" cho tất cả các đơn hàng đã nhận thành công.");
                }
                throw new ApiException(HttpStatus.FORBIDDEN, "DISH_NOT_RECEIVED_YET",
                        "Bạn cần đặt thành công và nhận món \"" + dish.name() + "\" hoàn tất mới được đánh giá món ăn này.");
            }
            orderId = elig.orderId();
            orderItemId = elig.orderItemId();
            storeId = elig.storeId();
        }

        long dishReviewId;
        try {
            dishReviewId = repo.insertDishReview(orderId, orderItemId, dishId, storeId, customerId,
                    rating, comment, repo.toJsonOrNull(images));
        } catch (DataIntegrityViolationException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "DISH_ALREADY_REVIEWED",
                    "Món ăn trong đơn này đã được đánh giá.");
        }

        RecomputeResult metrics = recomputeStoreAndDriverRatings(storeId, null, orderId, List.of(dishId));
        double[] dStat = metrics.dishStats().getOrDefault(dishId, new double[] { rating, 1 });
        return new CreateDishReviewResponse(true, Long.toString(dishReviewId), Long.toString(orderId),
                Long.toString(dishId), dStat[0], (int) dStat[1], metrics.storeAvg(), metrics.storeCount());
    }

    public DishReviewsBundleDto getDishReviewsAndEligibility(FirebasePrincipal viewer, long dishId) {
        ReviewRepository.DishRow dish = repo.findDish(dishId);
        if (dish == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "DISH_NOT_FOUND", "Không tìm thấy món ăn.");
        }
        boolean isAdmin = viewer != null && "admin".equals(viewer.databaseRole());
        List<DishReviewItemDto> reviews = repo.listDishReviewsForDish(dishId, dish.name(), isAdmin);

        List<EligibleOrderDto> eligibleOrders = new ArrayList<>();
        int alreadyReviewedCount = 0;
        if (viewer != null && "customer".equals(viewer.databaseRole()) && viewer.userId() != null) {
            for (Object[] row : repo.findCompletedOrderEligibility(dishId, viewer.userId())) {
                if (Boolean.TRUE.equals(row[1])) {
                    alreadyReviewedCount++;
                } else {
                    eligibleOrders.add((EligibleOrderDto) row[0]);
                }
            }
        }

        return new DishReviewsBundleDto(
                Long.toString(dish.id()),
                dish.name(),
                Long.toString(dish.storeId()),
                dish.ratingAvg(),
                dish.ratingCount(),
                !eligibleOrders.isEmpty(),
                alreadyReviewedCount,
                eligibleOrders,
                reviews);
    }

    public List<?> listReviews(FirebasePrincipal viewer, String dishIdParam, String scope, String driverIdParam,
            String restaurantIdParam, String orderIdParam, String moderationStatus) {
        long dishId = parsePositiveLong(dishIdParam);
        if (dishId > 0) {
            return getDishReviewsAndEligibility(viewer, dishId).reviews();
        }
        boolean isAdmin = viewer != null && "admin".equals(viewer.databaseRole());
        String cleanScope = scope == null ? "" : scope.trim().toLowerCase(Locale.ROOT);
        long driverId = parsePositiveLong(driverIdParam);

        if ("driver".equals(cleanScope) || driverId > 0) {
            if (viewer != null && "driver".equals(viewer.databaseRole())) {
                Long ownDriverId = viewer.userId() == null ? null : repo.findOwnDriverId(viewer.userId());
                if (ownDriverId == null || ownDriverId <= 0) return List.of();
                if (driverId > 0 && driverId != ownDriverId) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "DRIVER_FORBIDDEN",
                            "Bạn chỉ được xem đánh giá của chính mình.");
                }
                driverId = ownDriverId;
            }
            if (driverId <= 0) return List.of();
            return repo.listDriverReviews(driverId, isAdmin, moderationStatus);
        }

        Long restaurantId = parseNullablePositiveLong(restaurantIdParam);
        if ("restaurant".equals(cleanScope) && restaurantId == null
                && viewer != null && "seller".equals(viewer.databaseRole()) && viewer.userId() != null) {
            restaurantId = repo.findOwnedStoreIdForSeller(viewer.userId());
        }
        Long orderId = parseNullablePositiveLong(orderIdParam);

        List<ReviewListItemDto> combined = new ArrayList<>();
        combined.addAll(repo.listDishReviews(isAdmin, moderationStatus, restaurantId, orderId));
        combined.addAll(repo.listStandaloneOrderReviews(isAdmin, moderationStatus, restaurantId, orderId));
        combined.sort(Comparator.comparing(ReviewListItemDto::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return combined.size() > 100 ? combined.subList(0, 100) : combined;
    }

    @Transactional
    public Object updateReview(FirebasePrincipal actor, long reviewId, Map<String, Object> input, boolean forceDishType) {
        Map<String, Object> safeInput = input == null ? Map.of() : input;
        boolean dishFirst = forceDishType || "DISH".equalsIgnoreCase(stringOrEmpty(safeInput.get("reviewType")));
        ReviewRepository.ExistingReviewRow rev = repo.findReviewForUpdate(reviewId, dishFirst);
        if (rev == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "REVIEW_NOT_FOUND", "Không tìm thấy đánh giá.");
        }

        if (safeInput.containsKey("sellerReply")) {
            if (!StoreOperationalHelper.canManageStore(jdbc, actor, rev.storeId(), List.of("owner", "manager"))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "STORE_FORBIDDEN",
                        "Chỉ chủ cửa hàng được phản hồi đánh giá của quán mình.");
            }
            String reply = truncate(stringOrEmpty(safeInput.get("sellerReply")), 1000);
            if (reply.length() < 2) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "REPLY_REQUIRED",
                        "Nội dung phản hồi không được để trống.");
            }
            repo.saveSellerReply(rev.table(), rev.id(), rev.orderId(), reply);
            return new SellerReplyResponse(true, reply);
        }

        if (safeInput.containsKey("moderationStatus")) {
            if (actor == null || !"admin".equals(actor.databaseRole())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED",
                        "Chỉ quản trị viên được kiểm duyệt hiển thị đánh giá.");
            }
            String modStatus = stringOrEmpty(safeInput.get("moderationStatus")).toLowerCase(Locale.ROOT);
            if (!"visible".equals(modStatus) && !"hidden".equals(modStatus)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_MODERATION_STATUS",
                        "Trạng thái kiểm duyệt chỉ nhận visible hoặc hidden.");
            }
            String modNote = truncate(stringOrEmpty(safeInput.get("moderationNote")), 500);
            if ("hidden".equals(modStatus) && modNote.length() < 3) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "MODERATION_REASON_REQUIRED",
                        "Quản trị viên cần nhập lý do ẩn đánh giá.");
            }
            repo.saveModeration(rev.table(), rev.id(), rev.orderId(), modStatus,
                    modNote.isEmpty() ? null : modNote, requireUserId(actor));
            List<Long> dishIds = rev.dishId() != null ? List.of(rev.dishId()) : List.of();
            recomputeStoreAndDriverRatings(rev.storeId(), rev.driverId(), rev.orderId(), dishIds);
            return new ModerationResponse(true, modStatus.toUpperCase(Locale.ROOT));
        }

        throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "NO_REVIEW_UPDATE_FIELDS",
                "Thiếu thông tin cập nhật đánh giá.");
    }

    private RecomputeResult recomputeStoreAndDriverRatings(long storeId, Long driverId, Long orderId, List<Long> initialDishIds) {
        List<Integer> storeStars = repo.findVisibleStoreStars(storeId);
        int storeCount = storeStars.size();
        double storeAvg = storeCount > 0 ? round2((double) storeStars.stream().mapToInt(Integer::intValue).sum() / storeCount) : 0.0;
        repo.updateStoreRating(storeId, storeAvg, storeCount);

        Double driverAvg = null;
        Integer driverCount = null;
        if (driverId != null && driverId > 0) {
            double[] stats = repo.driverRatingStats(driverId);
            driverAvg = round2(stats[0]);
            driverCount = (int) stats[1];
            repo.updateDriverRating(driverId, driverAvg);
        }

        Set<Long> dishIds = new LinkedHashSet<>();
        if (initialDishIds != null && !initialDishIds.isEmpty()) {
            dishIds.addAll(initialDishIds);
        } else if (orderId != null && orderId > 0) {
            dishIds.addAll(repo.findDistinctDishIdsForOrder(orderId));
        }

        Map<Long, double[]> dishStats = new LinkedHashMap<>();
        for (Long did : dishIds) {
            if (did == null || did <= 0) continue;
            List<Integer> dStars = repo.findVisibleDishStars(did);
            int dCnt = dStars.size();
            double dAvg = dCnt > 0 ? round2((double) dStars.stream().mapToInt(Integer::intValue).sum() / dCnt) : 0.0;
            repo.updateDishRating(did, dAvg, dCnt);
            dishStats.put(did, new double[] { dAvg, dCnt });
        }

        return new RecomputeResult(storeAvg, storeCount, driverAvg, driverCount, dishStats);
    }

    private static long requireUserId(FirebasePrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ tài khoản");
        }
        return principal.userId();
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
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

    private static Long parseNullablePositiveLong(String raw) {
        long v = parsePositiveLong(raw);
        return v > 0 ? v : null;
    }

    private static int parseIntOrZero(Object raw) {
        if (raw == null) return 0;
        try {
            return Integer.parseInt(raw.toString().trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static Integer parseNullableInt(Object raw) {
        if (raw == null) return null;
        String s = raw.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return Integer.valueOf(s);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}

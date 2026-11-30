<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';
require_once __DIR__ . '/ComplaintService.php';
require_once __DIR__ . '/StoreHoursService.php';

/**
 * Stage 7 + Dish-Level Completed-Order Rating & Store Arithmetic Mean Service:
 * - Customers can ONLY rate a dish (`dish_reviews`) when they own a `completed` order
 *   (placed AND received successfully) that contains that exact `dish_id` in `order_items`.
 * - Anti-duplicate `UNIQUE(order_id, dish_id)` per order, while allowing rating again on a future completed order.
 * - Store's star rating (`stores.rating_avg`, `stores.rating_count`) is computed in transaction as the
 *   exact arithmetic mean (`AVG`) of ALL visible star ratings belonging to that store
 *   (all visible `dish_reviews.rating` + any standalone order `reviews.store_rating` without `dish_reviews`),
 *   so users see an accurate store star average when choosing a restaurant.
 * - Supports Seller reply by store ownership, Admin moderation (`visible`/`hidden`), and Store Favorites.
 */
final class ReviewFavoriteService {
    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    /**
     * Customer submits a single dish review OR a completed-order review (with optional `dishRatings` array).
     */
    public static function createReview(PDO $pdo, array $actor, array $input, ?int $nowTs = null): array {
        if (($actor['role'] ?? '') !== 'customer') {
            throw new FoodHubDomainException(403, 'CUSTOMER_ONLY', 'Chỉ khách hàng đã đặt và nhận món thành công mới được gửi đánh giá.');
        }

        // Direct single-dish review shortcut (`dishId` provided without `dishRatings` array)
        if (!empty($input['dishId']) && empty($input['dishRatings'])) {
            return self::createDishReview($pdo, $actor, (int)$input['dishId'], $input, $nowTs);
        }

        if (!SchemaInspector::hasTable($pdo, 'reviews')) {
            throw new FoodHubDomainException(503, 'REVIEWS_SCHEMA_MISSING', 'Bảng đánh giá chưa sẵn sàng trên cơ sở dữ liệu.');
        }

        $customerId = (int)$actor['id'];
        $orderId = (int)($input['orderId'] ?? 0);
        $dishRatingsInput = is_array($input['dishRatings'] ?? null) ? $input['dishRatings'] : [];
        $driverRating = isset($input['driverRating']) && $input['driverRating'] !== '' && $input['driverRating'] !== null
            ? (int)$input['driverRating']
            : null;
        $storeComment = mb_substr(trim((string)($input['storeComment'] ?? $input['comment'] ?? '')), 0, 1500, 'UTF-8');
        $driverComment = mb_substr(trim((string)($input['driverComment'] ?? '')), 0, 1500, 'UTF-8');
        $images = ComplaintService::validateImageUrls($input['images'] ?? []);

        if ($orderId <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_ORDER_ID', 'Vui lòng chọn đơn hàng hợp lệ để đánh giá.');
        }
        if ($driverRating !== null && ($driverRating < 1 || $driverRating > 5)) {
            throw new FoodHubDomainException(422, 'INVALID_DRIVER_RATING', 'Điểm đánh giá tài xế phải từ 1 đến 5 sao.');
        }

        $oStmt = $pdo->prepare(
            'SELECT o.id, o.customer_id, o.store_id, o.status, de.driver_id
             FROM orders o
             LEFT JOIN deliveries de ON de.order_id = o.id
             WHERE o.id = ? LIMIT 1'
        );
        $oStmt->execute([$orderId]);
        $ord = $oStmt->fetch(PDO::FETCH_ASSOC);
        if (!$ord) {
            throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
        }
        if ((int)$ord['customer_id'] !== $customerId) {
            throw new FoodHubDomainException(403, 'ORDER_OWNERSHIP_REQUIRED', 'Bạn chỉ được đánh giá đơn hàng của chính mình.');
        }
        if ($ord['status'] !== 'completed') {
            throw new FoodHubDomainException(409, 'ORDER_NOT_COMPLETED', 'Bạn cần đặt và nhận món thành công (đơn hoàn tất) mới được đánh giá.');
        }

        // Fetch ordered dishes on this order
        $oiStmt = $pdo->prepare('SELECT id, dish_id, dish_name FROM order_items WHERE order_id = ? AND dish_id IS NOT NULL ORDER BY id ASC');
        $oiStmt->execute([$orderId]);
        $orderItemsByDish = [];
        foreach ($oiStmt->fetchAll(PDO::FETCH_ASSOC) as $oi) {
            $did = (int)$oi['dish_id'];
            if ($did > 0 && !isset($orderItemsByDish[$did])) {
                $orderItemsByDish[$did] = $oi;
            }
        }

        $hasDishReviewsTable = SchemaInspector::hasTable($pdo, 'dish_reviews');
        $validatedDishEntries = [];
        if ($dishRatingsInput !== []) {
            foreach ($dishRatingsInput as $dr) {
                if (!is_array($dr)) continue;
                $did = (int)($dr['dishId'] ?? 0);
                $stars = (int)($dr['rating'] ?? 0);
                if ($did <= 0 || !isset($orderItemsByDish[$did])) {
                    throw new FoodHubDomainException(422, 'DISH_NOT_IN_ORDER', 'Món ăn được đánh giá không nằm trong đơn hàng đã hoàn tất này.');
                }
                if ($stars < 1 || $stars > 5) {
                    throw new FoodHubDomainException(422, 'INVALID_DISH_RATING', 'Số sao đánh giá cho từng món phải từ 1 đến 5 sao.');
                }
                $dComment = mb_substr(trim((string)($dr['comment'] ?? $storeComment)), 0, 1500, 'UTF-8');
                $dImages = isset($dr['images']) ? ComplaintService::validateImageUrls($dr['images']) : $images;
                $validatedDishEntries[$did] = [
                    'dishId' => $did,
                    'orderItemId' => (int)$orderItemsByDish[$did]['id'],
                    'rating' => $stars,
                    'comment' => $dComment,
                    'images' => $dImages,
                ];
            }
        }

        // Compute storeRating: if dishRatings given and storeRating omitted, take rounded arithmetic mean of dishRatings
        $storeRating = (int)($input['storeRating'] ?? $input['rating'] ?? 0);
        if ($storeRating <= 0 && $validatedDishEntries !== []) {
            $sumStars = array_sum(array_column($validatedDishEntries, 'rating'));
            $storeRating = (int)round($sumStars / count($validatedDishEntries));
        }
        if ($storeRating < 1 || $storeRating > 5) {
            throw new FoodHubDomainException(422, 'INVALID_REVIEW_RATING', 'Vui lòng chấm điểm từ 1 đến 5 sao.');
        }

        // If no explicit per-dish breakdown was passed, apply the customer's rating to each ordered dish on this completed order
        // so dish-level and store-level arithmetic averages stay 100% consistent!
        if ($hasDishReviewsTable && $validatedDishEntries === [] && $orderItemsByDish !== []) {
            foreach ($orderItemsByDish as $did => $oi) {
                $validatedDishEntries[$did] = [
                    'dishId' => $did,
                    'orderItemId' => (int)$oi['id'],
                    'rating' => $storeRating,
                    'comment' => $storeComment,
                    'images' => $images,
                ];
            }
        }

        $dup = $pdo->prepare('SELECT id FROM reviews WHERE order_id = ? LIMIT 1');
        $dup->execute([$orderId]);
        $existingOrderReviewId = $dup->fetchColumn();
        if ($existingOrderReviewId && !$hasDishReviewsTable) {
            throw new FoodHubDomainException(409, 'REVIEW_ALREADY_EXISTS', 'Đơn hàng này đã được bạn đánh giá trước đó.');
        }

        $storeId = (int)$ord['store_id'];
        $driverId = $ord['driver_id'] !== null ? (int)$ord['driver_id'] : null;
        if ($driverId === null) {
            $driverRating = null;
            $driverComment = '';
        }
        $hasDriverCommentCol = SchemaInspector::hasColumn($pdo, 'reviews', 'driver_comment');
        $nowStr = self::nowStr($nowTs);
        $affectedDishIds = array_keys($orderItemsByDish);

        $pdo->beginTransaction();
        try {
            $reviewId = $existingOrderReviewId ? (int)$existingOrderReviewId : 0;
            if (!$existingOrderReviewId) {
                if ($hasDriverCommentCol) {
                    $pdo->prepare(
                        'INSERT INTO reviews
                         (order_id, customer_id, store_id, driver_id, store_rating, driver_rating, comment, driver_comment, images_json, moderation_status, created_at, updated_at)
                         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, \'visible\', ?, ?)'
                    )->execute([
                        $orderId,
                        $customerId,
                        $storeId,
                        $driverId,
                        $storeRating,
                        $driverRating,
                        $storeComment !== '' ? $storeComment : null,
                        $driverComment !== '' ? $driverComment : null,
                        $images ? json_encode($images, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) : null,
                        $nowStr,
                        $nowStr,
                    ]);
                } else {
                    $pdo->prepare(
                        'INSERT INTO reviews
                         (order_id, customer_id, store_id, driver_id, store_rating, driver_rating, comment, images_json, moderation_status, created_at, updated_at)
                         VALUES (?, ?, ?, ?, ?, ?, ?, ?, \'visible\', ?, ?)'
                    )->execute([
                        $orderId,
                        $customerId,
                        $storeId,
                        $driverId,
                        $storeRating,
                        $driverRating,
                        $storeComment !== '' ? $storeComment : null,
                        $images ? json_encode($images, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) : null,
                        $nowStr,
                        $nowStr,
                    ]);
                }
                $reviewId = (int)$pdo->lastInsertId();
            } elseif ($dishRatingsInput === []) {
                $pdo->rollBack();
                throw new FoodHubDomainException(409, 'REVIEW_ALREADY_EXISTS', 'Đơn hàng này đã được bạn đánh giá trước đó.');
            }

            $insertedDishReviews = 0;
            if ($hasDishReviewsTable && $validatedDishEntries !== []) {
                $chkDishRev = $pdo->prepare('SELECT id FROM dish_reviews WHERE order_id = ? AND dish_id = ? LIMIT 1');
                $insDishRev = $pdo->prepare(
                    'INSERT INTO dish_reviews
                     (order_id, order_item_id, dish_id, store_id, customer_id, rating, comment, images_json, moderation_status, created_at, updated_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, \'visible\', ?, ?)'
                );
                foreach ($validatedDishEntries as $entry) {
                    $chkDishRev->execute([$orderId, $entry['dishId']]);
                    if ($chkDishRev->fetchColumn()) {
                        if ($existingOrderReviewId) {
                            $pdo->rollBack();
                            throw new FoodHubDomainException(409, 'DISH_ALREADY_REVIEWED', 'Món ăn này trong đơn hàng đã được bạn đánh giá trước đó.');
                        }
                        continue;
                    }
                    $insDishRev->execute([
                        $orderId,
                        $entry['orderItemId'],
                        $entry['dishId'],
                        $storeId,
                        $customerId,
                        $entry['rating'],
                        $entry['comment'] !== '' ? $entry['comment'] : null,
                        $entry['images'] ? json_encode($entry['images'], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) : null,
                        $nowStr,
                        $nowStr,
                    ]);
                    $insertedDishReviews++;
                    $affectedDishIds[] = $entry['dishId'];
                }
            }

            $storeMetrics = self::recomputeStoreAndDriverRatings($pdo, $storeId, $driverId, $orderId, array_values(array_unique($affectedDishIds)));
            $pdo->commit();
        } catch (FoodHubDomainException $de) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $de;
        } catch (PDOException $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw new FoodHubDomainException(409, 'REVIEW_ALREADY_EXISTS', 'Đơn hàng hoặc món ăn này đã được đánh giá.');
        }

        if (function_exists('foodhubInvalidateJsonCache')) {
            foodhubInvalidateJsonCache('catalog-stores.json', 'catalog-dishes.json');
        }

        return [
            'ok' => true,
            'id' => (string)$reviewId,
            'dishReviewsCount' => $insertedDishReviews ?? 0,
            'storeRatingAvg' => $storeMetrics['storeRatingAvg'] ?? null,
            'storeRatingCount' => $storeMetrics['storeRatingCount'] ?? null,
            'driverRatingAvg' => $storeMetrics['driverRatingAvg'] ?? null,
            'driverRatingCount' => $storeMetrics['driverRatingCount'] ?? null,
        ];
    }

    /**
     * Customer rates a specific dish (`POST /dishes/{dishId}/reviews` or `POST /reviews` with `dishId`).
     * Enforces: Customer must own a `completed` order containing `dishId`!
     * If `orderId` is omitted, automatically binds to the customer's most recent unreviewed `completed` order containing `dishId`.
     */
    public static function createDishReview(PDO $pdo, array $actor, int $dishId, array $input, ?int $nowTs = null): array {
        if (($actor['role'] ?? '') !== 'customer') {
            throw new FoodHubDomainException(403, 'CUSTOMER_ONLY', 'Chỉ khách hàng đã đặt và nhận món thành công mới được đánh giá món ăn.');
        }
        if (!SchemaInspector::hasTable($pdo, 'dish_reviews')) {
            throw new FoodHubDomainException(503, 'DISH_REVIEWS_SCHEMA_MISSING', 'Bảng đánh giá món ăn chưa sẵn sàng trên cơ sở dữ liệu.');
        }
        if ($dishId <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_DISH_ID', 'Mã món ăn không hợp lệ.');
        }

        $rating = (int)($input['rating'] ?? $input['storeRating'] ?? 0);
        if ($rating < 1 || $rating > 5) {
            throw new FoodHubDomainException(422, 'INVALID_DISH_RATING', 'Vui lòng chọn số sao từ 1 đến 5 sao cho món ăn.');
        }
        $comment = mb_substr(trim((string)($input['comment'] ?? '')), 0, 1500, 'UTF-8');
        $images = ComplaintService::validateImageUrls($input['images'] ?? []);
        $customerId = (int)$actor['id'];
        $requestedOrderId = isset($input['orderId']) && is_numeric($input['orderId']) ? (int)$input['orderId'] : 0;

        $dishStmt = $pdo->prepare('SELECT id, store_id, name FROM dishes WHERE id = ? AND deleted_at IS NULL LIMIT 1');
        $dishStmt->execute([$dishId]);
        $dish = $dishStmt->fetch(PDO::FETCH_ASSOC);
        if (!$dish) {
            throw new FoodHubDomainException(404, 'DISH_NOT_FOUND', 'Không tìm thấy món ăn.');
        }

        if ($requestedOrderId > 0) {
            $ordStmt = $pdo->prepare(
                'SELECT o.id AS order_id, o.customer_id, o.store_id, o.status, oi.id AS order_item_id
                 FROM orders o
                 LEFT JOIN order_items oi ON oi.order_id = o.id AND oi.dish_id = ?
                 WHERE o.id = ?
                 LIMIT 1'
            );
            $ordStmt->execute([$dishId, $requestedOrderId]);
            $ord = $ordStmt->fetch(PDO::FETCH_ASSOC);
            if (!$ord) {
                throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
            }
            if ((int)$ord['customer_id'] !== $customerId) {
                throw new FoodHubDomainException(403, 'ORDER_OWNERSHIP_REQUIRED', 'Bạn chỉ được đánh giá món từ đơn hàng của chính mình.');
            }
            if ($ord['status'] !== 'completed') {
                throw new FoodHubDomainException(
                    409,
                    'ORDER_NOT_COMPLETED',
                    'Bạn chỉ có thể đánh giá món "' . $dish['name'] . '" sau khi đơn hàng đã được giao và nhận thành công.'
                );
            }
            if (empty($ord['order_item_id'])) {
                throw new FoodHubDomainException(
                    422,
                    'DISH_NOT_IN_ORDER',
                    'Món "' . $dish['name'] . '" không có trong đơn hàng #' . $requestedOrderId . '.'
                );
            }
            $dupChk = $pdo->prepare('SELECT id FROM dish_reviews WHERE order_id = ? AND dish_id = ? LIMIT 1');
            $dupChk->execute([$requestedOrderId, $dishId]);
            if ($dupChk->fetchColumn()) {
                throw new FoodHubDomainException(409, 'DISH_ALREADY_REVIEWED', 'Bạn đã đánh giá món ăn này cho đơn hàng #' . $requestedOrderId . ' rồi.');
            }
            $orderId = $requestedOrderId;
            $orderItemId = (int)$ord['order_item_id'];
            $storeId = (int)$ord['store_id'];
        } else {
            // Find most recent completed order owned by this customer containing $dishId without an existing dish_review
            $eligStmt = $pdo->prepare(
                "SELECT o.id AS order_id, o.store_id, MIN(oi.id) AS order_item_id
                 FROM orders o
                 JOIN order_items oi ON oi.order_id = o.id AND oi.dish_id = ?
                 LEFT JOIN dish_reviews dr ON dr.order_id = o.id AND dr.dish_id = ?
                 WHERE o.customer_id = ? AND o.status = 'completed' AND dr.id IS NULL
                 GROUP BY o.id, o.store_id
                 ORDER BY o.delivered_at DESC, o.id DESC
                 LIMIT 1"
            );
            $eligStmt->execute([$dishId, $dishId, $customerId]);
            $elig = $eligStmt->fetch(PDO::FETCH_ASSOC);
            if (!$elig) {
                // Distinguish "never completed this dish" vs "already rated all completed orders of this dish"
                $anyCompleted = $pdo->prepare(
                    "SELECT 1 FROM orders o JOIN order_items oi ON oi.order_id = o.id
                     WHERE o.customer_id = ? AND o.status = 'completed' AND oi.dish_id = ? LIMIT 1"
                );
                $anyCompleted->execute([$customerId, $dishId]);
                if ($anyCompleted->fetchColumn()) {
                    throw new FoodHubDomainException(
                        409,
                        'ALL_COMPLETED_ORDERS_REVIEWED',
                        'Bạn đã đánh giá món "' . $dish['name'] . '" cho tất cả các đơn hàng đã nhận thành công.'
                    );
                }
                throw new FoodHubDomainException(
                    403,
                    'DISH_NOT_RECEIVED_YET',
                    'Bạn cần đặt thành công và nhận món "' . $dish['name'] . '" hoàn tất mới được đánh giá món ăn này.'
                );
            }
            $orderId = (int)$elig['order_id'];
            $orderItemId = (int)$elig['order_item_id'];
            $storeId = (int)$elig['store_id'];
        }

        $nowStr = self::nowStr($nowTs);
        $pdo->beginTransaction();
        try {
            $pdo->prepare(
                'INSERT INTO dish_reviews
                 (order_id, order_item_id, dish_id, store_id, customer_id, rating, comment, images_json, moderation_status, created_at, updated_at)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, \'visible\', ?, ?)'
            )->execute([
                $orderId,
                $orderItemId,
                $dishId,
                $storeId,
                $customerId,
                $rating,
                $comment !== '' ? $comment : null,
                $images ? json_encode($images, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) : null,
                $nowStr,
                $nowStr,
            ]);
            $dishReviewId = (int)$pdo->lastInsertId();

            $metrics = self::recomputeStoreAndDriverRatings($pdo, $storeId, null, $orderId, [$dishId]);
            $pdo->commit();
        } catch (PDOException $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw new FoodHubDomainException(409, 'DISH_ALREADY_REVIEWED', 'Món ăn trong đơn này đã được đánh giá.');
        }

        if (function_exists('foodhubInvalidateJsonCache')) {
            foodhubInvalidateJsonCache('catalog-stores.json', 'catalog-dishes.json');
        }

        return [
            'ok' => true,
            'id' => (string)$dishReviewId,
            'orderId' => (string)$orderId,
            'dishId' => (string)$dishId,
            'dishRatingAvg' => $metrics['dishRatings'][$dishId]['ratingAvg'] ?? $rating,
            'dishRatingCount' => $metrics['dishRatings'][$dishId]['ratingCount'] ?? 1,
            'storeRatingAvg' => $metrics['storeRatingAvg'],
            'storeRatingCount' => $metrics['storeRatingCount'],
        ];
    }

    /**
     * Recompute exact arithmetic mean (`AVG`) for:
     * 1. Store (`stores.rating_avg`, `stores.rating_count`): arithmetic mean of ALL visible star ratings
     *    belonging to that store (all visible `dish_reviews.rating` + standalone visible `reviews.store_rating`
     *    for orders that have no `dish_reviews` rows, preventing double counting).
     * 2. Each affected Dish (`dishes.rating_avg`, `dishes.rating_count`).
     * 3. Driver (`drivers.rating_avg`) if `$driverId` provided.
     */
    public static function recomputeStoreAndDriverRatings(
        PDO $pdo,
        int $storeId,
        ?int $driverId,
        ?int $orderId = null,
        array $dishIds = []
    ): array {
        $hasDishReviews = SchemaInspector::hasTable($pdo, 'dish_reviews');
        $hasOrderReviews = SchemaInspector::hasTable($pdo, 'reviews');

        $allStoreStars = [];
        if ($hasDishReviews) {
            $drStmt = $pdo->prepare("SELECT rating FROM dish_reviews WHERE store_id = ? AND moderation_status = 'visible'");
            $drStmt->execute([$storeId]);
            foreach ($drStmt->fetchAll(PDO::FETCH_COLUMN) as $st) {
                $allStoreStars[] = (int)$st;
            }
        }
        if ($hasOrderReviews) {
            if ($hasDishReviews) {
                $orStmt = $pdo->prepare(
                    "SELECT r.store_rating
                     FROM reviews r
                     WHERE r.store_id = ? AND r.moderation_status = 'visible'
                       AND NOT EXISTS (
                           SELECT 1 FROM dish_reviews dr WHERE dr.order_id = r.order_id
                       )"
                );
            } else {
                $orStmt = $pdo->prepare("SELECT store_rating FROM reviews WHERE store_id = ? AND moderation_status = 'visible'");
            }
            $orStmt->execute([$storeId]);
            foreach ($orStmt->fetchAll(PDO::FETCH_COLUMN) as $st) {
                $allStoreStars[] = (int)$st;
            }
        }

        $storeCount = count($allStoreStars);
        $storeAvg = $storeCount > 0 ? round(array_sum($allStoreStars) / $storeCount, 2) : 0.0;
        $pdo->prepare('UPDATE stores SET rating_avg = ?, rating_count = ? WHERE id = ?')
            ->execute([$storeAvg, $storeCount, $storeId]);

        $driverAvg = null;
        $driverCount = null;
        if ($driverId !== null && $driverId > 0 && $hasOrderReviews) {
            $dAgg = $pdo->prepare(
                "SELECT COALESCE(AVG(driver_rating), 0) AS avg_r, COUNT(driver_rating) AS cnt_r
                 FROM reviews
                 WHERE driver_id = ? AND driver_rating IS NOT NULL AND moderation_status = 'visible'"
            );
            $dAgg->execute([$driverId]);
            $dRow = $dAgg->fetch(PDO::FETCH_ASSOC) ?: ['avg_r' => 0, 'cnt_r' => 0];
            $driverAvg = round((float)$dRow['avg_r'], 2);
            $driverCount = (int)$dRow['cnt_r'];
            $pdo->prepare('UPDATE drivers SET rating_avg = ? WHERE id = ?')->execute([$driverAvg, $driverId]);
        }

        if ($orderId !== null && $orderId > 0 && $dishIds === []) {
            $dIdsStmt = $pdo->prepare('SELECT DISTINCT dish_id FROM order_items WHERE order_id = ? AND dish_id IS NOT NULL');
            $dIdsStmt->execute([$orderId]);
            foreach ($dIdsStmt->fetchAll(PDO::FETCH_COLUMN) as $didRaw) {
                $dishIds[] = (int)$didRaw;
            }
        }

        $dishStats = [];
        foreach (array_values(array_unique(array_filter(array_map('intval', $dishIds), static fn($d) => $d > 0))) as $did) {
            $dishStars = [];
            if ($hasDishReviews) {
                $q1 = $pdo->prepare("SELECT rating FROM dish_reviews WHERE dish_id = ? AND moderation_status = 'visible'");
                $q1->execute([$did]);
                foreach ($q1->fetchAll(PDO::FETCH_COLUMN) as $st) {
                    $dishStars[] = (int)$st;
                }
            }
            if ($hasOrderReviews) {
                $q2Sql = $hasDishReviews
                    ? "SELECT r.store_rating
                       FROM reviews r
                       JOIN order_items oi ON oi.order_id = r.order_id
                       WHERE oi.dish_id = ? AND r.moderation_status = 'visible'
                         AND NOT EXISTS (SELECT 1 FROM dish_reviews dr WHERE dr.order_id = r.order_id AND dr.dish_id = ?)"
                    : "SELECT r.store_rating
                       FROM reviews r
                       JOIN order_items oi ON oi.order_id = r.order_id
                       WHERE oi.dish_id = ? AND r.moderation_status = 'visible'";
                $q2 = $pdo->prepare($q2Sql);
                $q2->execute($hasDishReviews ? [$did, $did] : [$did]);
                foreach ($q2->fetchAll(PDO::FETCH_COLUMN) as $st) {
                    $dishStars[] = (int)$st;
                }
            }
            $dCnt = count($dishStars);
            $dAvg = $dCnt > 0 ? round(array_sum($dishStars) / $dCnt, 2) : 0.0;
            $pdo->prepare('UPDATE dishes SET rating_avg = ?, rating_count = ? WHERE id = ?')
                ->execute([$dAvg, $dCnt, $did]);
            $dishStats[$did] = ['ratingAvg' => $dAvg, 'ratingCount' => $dCnt];
        }

        return [
            'storeRatingAvg' => $storeAvg,
            'storeRatingCount' => $storeCount,
            'driverRatingAvg' => $driverAvg,
            'driverRatingCount' => $driverCount,
            'dishRatings' => $dishStats,
        ];
    }

    /**
     * Exact arithmetic mean and total count of visible customer star ratings for a driver.
     */
    public static function getDriverRatingSummary(PDO $pdo, int $driverId): array {
        if ($driverId <= 0 || !SchemaInspector::hasTable($pdo, 'reviews')) {
            return ['ratingAvg' => 0.0, 'ratingCount' => 0];
        }
        $stmt = $pdo->prepare(
            "SELECT COALESCE(AVG(driver_rating), 0) AS avg_r, COUNT(driver_rating) AS cnt_r
             FROM reviews
             WHERE driver_id = ? AND driver_rating IS NOT NULL AND moderation_status = 'visible'"
        );
        $stmt->execute([$driverId]);
        $row = $stmt->fetch(PDO::FETCH_ASSOC) ?: ['avg_r' => 0, 'cnt_r' => 0];
        return [
            'ratingAvg' => round((float)$row['avg_r'], 2),
            'ratingCount' => (int)$row['cnt_r'],
        ];
    }

    /**
     * Get dish reviews AND the current logged-in customer's completed-order eligibility for rating this dish
     * (`GET /dishes/{dishId}/reviews`).
     */
    public static function getDishReviewsAndEligibility(PDO $pdo, array $viewer, int $dishId): array {
        $dStmt = $pdo->prepare('SELECT id, store_id, name, rating_avg, rating_count FROM dishes WHERE id = ? AND deleted_at IS NULL LIMIT 1');
        $dStmt->execute([$dishId]);
        $dish = $dStmt->fetch(PDO::FETCH_ASSOC);
        if (!$dish) {
            throw new FoodHubDomainException(404, 'DISH_NOT_FOUND', 'Không tìm thấy món ăn.');
        }

        $isAdmin = ($viewer['role'] ?? '') === 'admin';
        $reviews = [];
        if (SchemaInspector::hasTable($pdo, 'dish_reviews')) {
            $visClause = $isAdmin ? '1=1' : "dr.moderation_status = 'visible'";
            $rStmt = $pdo->prepare(
                "SELECT dr.*, u.name AS customer_name, u.avatar_url AS customer_avatar, o.code AS order_code
                 FROM dish_reviews dr
                 JOIN users u ON u.id = dr.customer_id
                 JOIN orders o ON o.id = dr.order_id
                 WHERE dr.dish_id = ? AND $visClause
                 ORDER BY dr.created_at DESC, dr.id DESC
                 LIMIT 100"
            );
            $rStmt->execute([$dishId]);
            foreach ($rStmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $reviews[] = [
                    'id' => (string)$r['id'],
                    'reviewType' => 'DISH',
                    'orderId' => (string)$r['order_id'],
                    'orderCode' => (string)$r['order_code'],
                    'dishId' => (string)$r['dish_id'],
                    'dishName' => (string)$dish['name'],
                    'storeId' => (string)$r['store_id'],
                    'customerName' => (string)$r['customer_name'],
                    'customerAvatar' => (string)($r['customer_avatar'] ?? ''),
                    'rating' => (int)$r['rating'],
                    'storeRating' => (int)$r['rating'],
                    'comment' => (string)($r['comment'] ?? ''),
                    'images' => !empty($r['images_json']) ? (json_decode((string)$r['images_json'], true) ?: []) : [],
                    'sellerReply' => $r['seller_reply'] ?? null,
                    'sellerRepliedAt' => $r['seller_replied_at'] ?? null,
                    'moderationStatus' => strtoupper((string)$r['moderation_status']),
                    'createdAt' => (string)$r['created_at'],
                ];
            }
        }

        $eligibleOrders = [];
        $alreadyReviewedCount = 0;
        if (($viewer['role'] ?? '') === 'customer' && SchemaInspector::hasTable($pdo, 'dish_reviews')) {
            $customerId = (int)$viewer['id'];
            $eStmt = $pdo->prepare(
                "SELECT o.id, o.code, COALESCE(o.delivered_at, o.placed_at, o.created_at) AS completed_at,
                        dr.id AS existing_review_id
                 FROM orders o
                 JOIN order_items oi ON oi.order_id = o.id AND oi.dish_id = ?
                 LEFT JOIN dish_reviews dr ON dr.order_id = o.id AND dr.dish_id = ?
                 WHERE o.customer_id = ? AND o.status = 'completed'
                 GROUP BY o.id, o.code, o.delivered_at, o.placed_at, o.created_at, dr.id
                 ORDER BY o.id DESC
                 LIMIT 20"
            );
            $eStmt->execute([$dishId, $dishId, $customerId]);
            foreach ($eStmt->fetchAll(PDO::FETCH_ASSOC) as $eo) {
                if (!empty($eo['existing_review_id'])) {
                    $alreadyReviewedCount++;
                } else {
                    $eligibleOrders[] = [
                        'orderId' => (string)$eo['id'],
                        'orderCode' => (string)$eo['code'],
                        'completedAt' => (string)$eo['completed_at'],
                    ];
                }
            }
        }

        return [
            'dishId' => (string)$dish['id'],
            'dishName' => (string)$dish['name'],
            'storeId' => (string)$dish['store_id'],
            'ratingAvg' => (float)($dish['rating_avg'] ?? 0),
            'ratingCount' => (int)($dish['rating_count'] ?? 0),
            'canReview' => count($eligibleOrders) > 0,
            'alreadyReviewedCompletedCount' => $alreadyReviewedCount,
            'eligibleOrders' => $eligibleOrders,
            'reviews' => $reviews,
        ];
    }

    /**
     * List reviews:
     * - `?dishId=...`: dish-specific reviews.
     * - `?scope=driver` or `?driverId=...`: driver-specific ratings & `driver_comment` ONLY (strictly separated from restaurant reviews).
     * - `?restaurantId=...` or `?scope=restaurant` or `?orderId=...` or Admin view: restaurant & dish reviews (restaurant comments ONLY).
     */
    public static function listReviews(PDO $pdo, array $viewer, array $query = []): array {
        if (!empty($query['dishId']) && ctype_digit((string)$query['dishId'])) {
            $bundle = self::getDishReviewsAndEligibility($pdo, $viewer, (int)$query['dishId']);
            return $bundle['reviews'];
        }

        $isAdmin = ($viewer['role'] ?? '') === 'admin';
        $scope = strtolower(trim((string)($query['scope'] ?? '')));
        $hasDishReviews = SchemaInspector::hasTable($pdo, 'dish_reviews');
        $hasOrderReviews = SchemaInspector::hasTable($pdo, 'reviews');
        $hasDriverCommentCol = $hasOrderReviews && SchemaInspector::hasColumn($pdo, 'reviews', 'driver_comment');

        // 0. Driver-only review feed (separate driver star rating + driver_comment, NEVER restaurant comment)
        if ($scope === 'driver' || (!empty($query['driverId']) && ctype_digit((string)$query['driverId']))) {
            if (!$hasOrderReviews) {
                return [];
            }
            $targetDriverId = !empty($query['driverId']) && ctype_digit((string)$query['driverId'])
                ? (int)$query['driverId']
                : 0;
            if (($viewer['role'] ?? '') === 'driver') {
                $ownStmt = $pdo->prepare('SELECT id FROM drivers WHERE user_id = ? LIMIT 1');
                $ownStmt->execute([(int)$viewer['id']]);
                $ownDriverId = (int)($ownStmt->fetchColumn() ?: 0);
                if ($ownDriverId <= 0) {
                    return [];
                }
                if ($targetDriverId > 0 && $targetDriverId !== $ownDriverId) {
                    throw new FoodHubDomainException(403, 'DRIVER_FORBIDDEN', 'Bạn chỉ được xem đánh giá của chính mình.');
                }
                $targetDriverId = $ownDriverId;
            }
            if ($targetDriverId <= 0) {
                return [];
            }

            $where = ['r.driver_id = ?', 'r.driver_rating IS NOT NULL'];
            $params = [$targetDriverId];
            if (!$isAdmin) {
                $where[] = "r.moderation_status = 'visible'";
            } elseif (!empty($query['moderationStatus']) && $query['moderationStatus'] !== 'all') {
                $where[] = 'r.moderation_status = ?';
                $params[] = strtolower((string)$query['moderationStatus']);
            }
            $drvCommentSelect = $hasDriverCommentCol ? 'r.driver_comment' : 'NULL AS driver_comment';
            $stmt = $pdo->prepare(
                "SELECT r.id, r.order_id, r.store_id, r.driver_id, r.driver_rating, {$drvCommentSelect},
                        r.moderation_status, r.moderation_note, r.created_at,
                        o.code AS order_code, u.name AS customer_name, u.avatar_url AS customer_avatar, s.name AS store_name
                 FROM reviews r
                 JOIN orders o ON o.id = r.order_id
                 JOIN users u ON u.id = r.customer_id
                 JOIN stores s ON s.id = r.store_id
                 WHERE " . implode(' AND ', $where) . '
                 ORDER BY r.created_at DESC, r.id DESC
                 LIMIT 100'
            );
            $stmt->execute($params);
            $driverRows = [];
            foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $drvComment = (string)($r['driver_comment'] ?? '');
                $driverRows[] = [
                    'id' => 'drv-' . $r['id'],
                    'reviewType' => 'DRIVER',
                    'orderId' => (string)$r['order_id'],
                    'orderCode' => (string)($r['order_code'] ?? ''),
                    'dishId' => null,
                    'dishName' => null,
                    'storeId' => (string)$r['store_id'],
                    'storeName' => (string)$r['store_name'],
                    'customerName' => (string)$r['customer_name'],
                    'customerAvatar' => (string)($r['customer_avatar'] ?? ''),
                    'rating' => (int)$r['driver_rating'],
                    'storeRating' => 0,
                    'driverRating' => (int)$r['driver_rating'],
                    'comment' => $drvComment,
                    'driverComment' => $drvComment,
                    'images' => [],
                    'sellerReply' => null,
                    'sellerRepliedAt' => null,
                    'moderationStatus' => strtoupper((string)$r['moderation_status']),
                    'moderationNote' => $r['moderation_note'] ?? null,
                    'createdAt' => (string)$r['created_at'],
                ];
            }
            return $driverRows;
        }

        if ($scope === 'restaurant' && empty($query['restaurantId']) && ($viewer['role'] ?? '') === 'seller') {
            $stStmt = $pdo->prepare('SELECT id FROM stores WHERE merchant_id = ? AND deleted_at IS NULL ORDER BY id ASC LIMIT 1');
            $stStmt->execute([(int)$viewer['id']]);
            $ownedStoreId = (int)($stStmt->fetchColumn() ?: 0);
            if ($ownedStoreId > 0) {
                $query['restaurantId'] = (string)$ownedStoreId;
            }
        }

        if (!$hasDishReviews && !$hasOrderReviews) {
            return [];
        }

        $out = [];
        // 1. Dish-level reviews (primary granular reviews)
        if ($hasDishReviews) {
            $dWhere = [];
            $dParams = [];
            if (!$isAdmin) {
                $dWhere[] = "dr.moderation_status = 'visible'";
            } elseif (!empty($query['moderationStatus']) && $query['moderationStatus'] !== 'all') {
                $dWhere[] = 'dr.moderation_status = ?';
                $dParams[] = strtolower((string)$query['moderationStatus']);
            }
            if (!empty($query['restaurantId']) && ctype_digit((string)$query['restaurantId'])) {
                $dWhere[] = 'dr.store_id = ?';
                $dParams[] = (int)$query['restaurantId'];
            }
            if (!empty($query['orderId']) && ctype_digit((string)$query['orderId'])) {
                $dWhere[] = 'dr.order_id = ?';
                $dParams[] = (int)$query['orderId'];
            }
            if (!$dWhere) $dWhere[] = '1=1';

            $drStmt = $pdo->prepare(
                'SELECT dr.*, o.code AS order_code, d.name AS dish_name, u.name AS customer_name, u.avatar_url AS customer_avatar, s.name AS store_name
                 FROM dish_reviews dr
                 JOIN orders o ON o.id = dr.order_id
                 JOIN dishes d ON d.id = dr.dish_id
                 JOIN users u ON u.id = dr.customer_id
                 JOIN stores s ON s.id = dr.store_id
                 WHERE ' . implode(' AND ', $dWhere) . '
                 ORDER BY dr.created_at DESC, dr.id DESC
                 LIMIT 100'
            );
            $drStmt->execute($dParams);
            foreach ($drStmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $out[] = [
                    'id' => (string)$r['id'],
                    'reviewType' => 'DISH',
                    'orderId' => (string)$r['order_id'],
                    'orderCode' => (string)($r['order_code'] ?? ''),
                    'dishId' => (string)$r['dish_id'],
                    'dishName' => (string)$r['dish_name'],
                    'storeId' => (string)$r['store_id'],
                    'storeName' => (string)$r['store_name'],
                    'customerName' => (string)$r['customer_name'],
                    'customerAvatar' => (string)($r['customer_avatar'] ?? ''),
                    'rating' => (int)$r['rating'],
                    'storeRating' => (int)$r['rating'],
                    'driverRating' => null,
                    'comment' => (string)($r['comment'] ?? ''),
                    'driverComment' => '',
                    'images' => !empty($r['images_json']) ? (json_decode((string)$r['images_json'], true) ?: []) : [],
                    'sellerReply' => $r['seller_reply'] ?? null,
                    'sellerRepliedAt' => $r['seller_replied_at'] ?? null,
                    'moderationStatus' => strtoupper((string)$r['moderation_status']),
                    'moderationNote' => $r['moderation_note'] ?? null,
                    'createdAt' => (string)$r['created_at'],
                ];
            }
        }

        // 2. Standalone order-level reviews (for orders without dish_reviews rows)
        if ($hasOrderReviews) {
            $where = [];
            $params = [];
            if (!$isAdmin) {
                $where[] = "r.moderation_status = 'visible'";
            } elseif (!empty($query['moderationStatus']) && $query['moderationStatus'] !== 'all') {
                $where[] = 'r.moderation_status = ?';
                $params[] = strtolower((string)$query['moderationStatus']);
            }
            if (!empty($query['restaurantId']) && ctype_digit((string)$query['restaurantId'])) {
                $where[] = 'r.store_id = ?';
                $params[] = (int)$query['restaurantId'];
            }
            if (!empty($query['orderId']) && ctype_digit((string)$query['orderId'])) {
                $where[] = 'r.order_id = ?';
                $params[] = (int)$query['orderId'];
            }
            if ($hasDishReviews) {
                $where[] = 'NOT EXISTS (SELECT 1 FROM dish_reviews dr WHERE dr.order_id = r.order_id)';
            }
            if (!$where) $where[] = '1=1';

            $stmt = $pdo->prepare(
                'SELECT r.*, o.code AS order_code, u.name AS customer_name, u.avatar_url AS customer_avatar, s.name AS store_name
                 FROM reviews r
                 JOIN orders o ON o.id = r.order_id
                 JOIN users u ON u.id = r.customer_id
                 JOIN stores s ON s.id = r.store_id
                 WHERE ' . implode(' AND ', $where) . '
                 ORDER BY r.created_at DESC, r.id DESC
                 LIMIT 100'
            );
            $stmt->execute($params);
            foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $out[] = [
                    'id' => (string)$r['id'],
                    'reviewType' => 'ORDER',
                    'orderId' => (string)$r['order_id'],
                    'orderCode' => (string)($r['order_code'] ?? ''),
                    'dishId' => null,
                    'dishName' => null,
                    'storeId' => (string)$r['store_id'],
                    'storeName' => (string)$r['store_name'],
                    'customerName' => (string)$r['customer_name'],
                    'customerAvatar' => (string)($r['customer_avatar'] ?? ''),
                    'rating' => (int)$r['store_rating'],
                    'storeRating' => (int)$r['store_rating'],
                    'driverRating' => $r['driver_rating'] !== null ? (int)$r['driver_rating'] : null,
                    'comment' => (string)($r['comment'] ?? ''),
                    'driverComment' => $hasDriverCommentCol ? (string)($r['driver_comment'] ?? '') : '',
                    'images' => !empty($r['images_json']) ? (json_decode((string)$r['images_json'], true) ?: []) : [],
                    'sellerReply' => $r['seller_reply'] ?? null,
                    'sellerRepliedAt' => $r['seller_replied_at'] ?? null,
                    'moderationStatus' => strtoupper((string)$r['moderation_status']),
                    'moderationNote' => $r['moderation_note'] ?? null,
                    'createdAt' => (string)$r['created_at'],
                ];
            }
        }

        usort($out, static fn(array $a, array $b) => strcmp($b['createdAt'], $a['createdAt']));
        return array_slice($out, 0, 100);
    }

    /**
     * Seller replies to a review OR Admin moderates (`visible` / `hidden`) a review (`PATCH /reviews/{id}`).
     */
    public static function updateReview(PDO $pdo, array $actor, int $reviewId, array $input, ?int $nowTs = null): array {
        $isDishReview = strtoupper(trim((string)($input['reviewType'] ?? ''))) === 'DISH';
        $table = ($isDishReview && SchemaInspector::hasTable($pdo, 'dish_reviews')) ? 'dish_reviews' : 'reviews';

        $stmt = $pdo->prepare("SELECT * FROM $table WHERE id = ? LIMIT 1");
        $stmt->execute([$reviewId]);
        $rev = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$rev && !$isDishReview && SchemaInspector::hasTable($pdo, 'dish_reviews')) {
            $table = 'dish_reviews';
            $stmt = $pdo->prepare("SELECT * FROM dish_reviews WHERE id = ? LIMIT 1");
            $stmt->execute([$reviewId]);
            $rev = $stmt->fetch(PDO::FETCH_ASSOC);
        }
        if (!$rev) {
            throw new FoodHubDomainException(404, 'REVIEW_NOT_FOUND', 'Không tìm thấy đánh giá.');
        }

        $role = (string)($actor['role'] ?? '');
        $nowStr = self::nowStr($nowTs);

        if (array_key_exists('sellerReply', $input)) {
            if (!StoreHoursService::canManageStore($pdo, $actor, (int)$rev['store_id'], ['owner', 'manager'])) {
                throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Chỉ chủ cửa hàng được phản hồi đánh giá của quán mình.');
            }
            $reply = mb_substr(trim((string)$input['sellerReply']), 0, 1000, 'UTF-8');
            if (mb_strlen($reply) < 2) {
                throw new FoodHubDomainException(422, 'REPLY_REQUIRED', 'Nội dung phản hồi không được để trống.');
            }
            $pdo->prepare("UPDATE $table SET seller_reply = ?, seller_replied_at = ?, updated_at = ? WHERE id = ?")
                ->execute([$reply, $nowStr, $nowStr, $reviewId]);
            if ($table === 'reviews' && SchemaInspector::hasTable($pdo, 'dish_reviews')) {
                $pdo->prepare('UPDATE dish_reviews SET seller_reply = COALESCE(seller_reply, ?), seller_replied_at = COALESCE(seller_replied_at, ?) WHERE order_id = ?')
                    ->execute([$reply, $nowStr, (int)$rev['order_id']]);
            }
            return ['ok' => true, 'sellerReply' => $reply];
        }

        if (isset($input['moderationStatus'])) {
            if ($role !== 'admin') {
                throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được kiểm duyệt hiển thị đánh giá.');
            }
            $modStatus = strtolower(trim((string)$input['moderationStatus']));
            if (!in_array($modStatus, ['visible', 'hidden'], true)) {
                throw new FoodHubDomainException(422, 'INVALID_MODERATION_STATUS', 'Trạng thái kiểm duyệt chỉ nhận visible hoặc hidden.');
            }
            $modNote = mb_substr(trim((string)($input['moderationNote'] ?? '')), 0, 500, 'UTF-8');
            if ($modStatus === 'hidden' && mb_strlen($modNote) < 3) {
                throw new FoodHubDomainException(422, 'MODERATION_REASON_REQUIRED', 'Quản trị viên cần nhập lý do ẩn đánh giá.');
            }
            $pdo->beginTransaction();
            try {
                $pdo->prepare(
                    "UPDATE $table SET moderation_status = ?, moderation_note = ?, moderated_by_user_id = ?, moderated_at = ?, updated_at = ? WHERE id = ?"
                )->execute([$modStatus, $modNote !== '' ? $modNote : null, (int)$actor['id'], $nowStr, $nowStr, $reviewId]);
                if ($table === 'reviews' && SchemaInspector::hasTable($pdo, 'dish_reviews')) {
                    $pdo->prepare('UPDATE dish_reviews SET moderation_status = ?, moderation_note = ?, moderated_by_user_id = ?, moderated_at = ?, updated_at = ? WHERE order_id = ?')
                        ->execute([$modStatus, $modNote !== '' ? $modNote : null, (int)$actor['id'], $nowStr, $nowStr, (int)$rev['order_id']]);
                }
                $dishIds = isset($rev['dish_id']) ? [(int)$rev['dish_id']] : [];
                self::recomputeStoreAndDriverRatings(
                    $pdo,
                    (int)$rev['store_id'],
                    isset($rev['driver_id']) && $rev['driver_id'] !== null ? (int)$rev['driver_id'] : null,
                    (int)$rev['order_id'],
                    $dishIds
                );
                $pdo->commit();
            } catch (Throwable $e) {
                if ($pdo->inTransaction()) $pdo->rollBack();
                throw $e;
            }
            if (function_exists('foodhubInvalidateJsonCache')) {
                foodhubInvalidateJsonCache('catalog-stores.json', 'catalog-dishes.json');
            }
            return ['ok' => true, 'moderationStatus' => strtoupper($modStatus)];
        }

        throw new FoodHubDomainException(422, 'NO_REVIEW_UPDATE_FIELDS', 'Thiếu thông tin cập nhật đánh giá.');
    }

    /**
     * Stage 7.2: Favorites (`GET /favorites`, `POST /favorites`, `DELETE /favorites/{storeId}`).
     */
    public static function listFavorites(PDO $pdo, array $viewer, array $config = []): array {
        $userId = (int)$viewer['id'];
        $uLat = isset($_GET['lat']) && is_numeric($_GET['lat']) ? (float)$_GET['lat'] : null;
        $uLng = isset($_GET['lng']) && is_numeric($_GET['lng']) ? (float)$_GET['lng'] : null;

        $hasClosedCols = SchemaInspector::hasColumn($pdo, 'stores', 'closed_until');
        $closedSelect = $hasClosedCols ? ', s.closed_until, s.closure_reason' : '';
        $stmt = $pdo->prepare(
            "SELECT f.created_at AS favorited_at,
                    s.id, s.name, s.rating_avg, s.rating_count, s.address_line, s.avg_prep_minutes,
                    s.latitude, s.longitude, s.description, s.cover_url, s.logo_url,
                    s.open_time, s.close_time, s.is_open, s.status, s.deleted_at$closedSelect
             FROM favorites f
             JOIN stores s ON s.id = f.store_id
             WHERE f.user_id = ?
             ORDER BY f.created_at DESC"
        );
        $stmt->execute([$userId]);
        $out = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $isActive = ($r['status'] === 'active' && $r['deleted_at'] === null);
            $opState = $isActive
                ? StoreHoursService::computeOperationalStatus($pdo, $r)
                : ['operationalStatus' => 'CLOSED', 'operationalStatusLabel' => 'Ngừng hoạt động', 'isAcceptingImmediate' => false];
            $sLat = $r['latitude'] !== null ? (float)$r['latitude'] : null;
            $sLng = $r['longitude'] !== null ? (float)$r['longitude'] : null;
            $km = function_exists('foodhubDistanceKm') ? foodhubDistanceKm($sLat, $sLng, $uLat, $uLng) : null;
            $prep = $r['avg_prep_minutes'] !== null ? (int)$r['avg_prep_minutes'] : null;
            $out[] = [
                'id' => (string)$r['id'],
                'name' => (string)$r['name'],
                'rating' => (float)$r['rating_avg'],
                'ratingCount' => (int)($r['rating_count'] ?? 0),
                'address' => (string)($r['address_line'] ?? ''),
                'deliveryTime' => ($km !== null && function_exists('foodhubDeliveryEstimate'))
                    ? foodhubDeliveryEstimate($km, $prep)
                    : (string)($prep ?? 20),
                'avgPrepMinutes' => $prep ?? 20,
                'distance' => $km !== null ? (number_format($km, 1, '.', '') . ' km') : '',
                'distanceKm' => $km,
                'shippingFee' => function_exists('foodhubShippingFee')
                    ? foodhubShippingFee($km, (float)($config['delivery_fee'] ?? 15000))
                    : (float)($config['delivery_fee'] ?? 15000),
                'description' => (string)($r['description'] ?? ''),
                'coverImage' => (string)($r['cover_url'] ?? ''),
                'avatarUrl' => (string)($r['logo_url'] ?? ''),
                'openTime' => (string)($r['open_time'] ?? ''),
                'closeTime' => (string)($r['close_time'] ?? ''),
                'closedUntil' => $hasClosedCols ? ($r['closed_until'] ?? null) : null,
                'isOpen' => $isActive && (bool)$r['is_open'],
                'isActive' => $isActive,
                'operationalStatus' => $opState['operationalStatus'],
                'operationalStatusLabel' => $opState['operationalStatusLabel'],
                'isAcceptingImmediate' => (bool)$opState['isAcceptingImmediate'],
                'statusNotice' => !$isActive ? 'Quán hiện tạm ngừng hoạt động' : (!$opState['isAcceptingImmediate'] ? $opState['operationalStatusLabel'] : null),
                'favoritedAt' => (string)$r['favorited_at'],
            ];
        }
        return $out;
    }

    public static function addFavorite(PDO $pdo, array $viewer, int $storeId, ?int $nowTs = null): array {
        if ($storeId <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_STORE_ID', 'Mã cửa hàng không hợp lệ.');
        }
        $sChk = $pdo->prepare('SELECT id, status, deleted_at FROM stores WHERE id = ? LIMIT 1');
        $sChk->execute([$storeId]);
        $st = $sChk->fetch(PDO::FETCH_ASSOC);
        if (!$st || $st['deleted_at'] !== null || $st['status'] !== 'active') {
            throw new FoodHubDomainException(409, 'STORE_INACTIVE', 'Cửa hàng không tồn tại hoặc đã ngừng hoạt động.');
        }
        $userId = (int)$viewer['id'];
        $exists = $pdo->prepare('SELECT 1 FROM favorites WHERE user_id = ? AND store_id = ? LIMIT 1');
        $exists->execute([$userId, $storeId]);
        if (!$exists->fetchColumn()) {
            $pdo->prepare('INSERT INTO favorites (user_id, store_id, created_at) VALUES (?, ?, ?)')
                ->execute([$userId, $storeId, self::nowStr($nowTs)]);
        }
        return ['ok' => true, 'isFavorite' => true, 'restaurantId' => (string)$storeId];
    }

    public static function removeFavorite(PDO $pdo, array $viewer, int $storeId): array {
        $pdo->prepare('DELETE FROM favorites WHERE user_id = ? AND store_id = ?')
            ->execute([(int)$viewer['id'], $storeId]);
        return ['ok' => true, 'isFavorite' => false, 'restaurantId' => (string)$storeId];
    }
}

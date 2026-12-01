<?php
declare(strict_types=1);

/**
 * FoodHub Merchant Operations Copilot (Phase 3.2):
 * Analyzes real store orders, peak hours, cancellation reasons, dish ratings,
 * out-of-stock dishes, and unanswered reviews to generate concrete operational
 * insights and polite Vietnamese review-reply drafts.
 */
final class MerchantCopilotService
{
    public static function getStoreCopilotReport(PDO $pdo, array $actor, int $storeId, array $config = [], ?int $nowTs = null): array
    {
        $canOrders = StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canManageOrders');
        $canStore = StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canManageStore');
        $canMenu = StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canManageMenu');
        if (!$canOrders && !$canStore && !$canMenu) {
            throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Bạn không có quyền truy cập trợ lý vận hành của cửa hàng này.');
        }

        $now = $nowTs ?? time();
        $sinceStr = date('Y-m-d H:i:s', $now - 30 * 86400);

        $storeStmt = $pdo->prepare('SELECT id, name, rating_avg, rating_count, avg_prep_minutes FROM stores WHERE id = ? LIMIT 1');
        $storeStmt->execute([$storeId]);
        $store = $storeStmt->fetch(PDO::FETCH_ASSOC);
        if (!$store) {
            throw new FoodHubDomainException(404, 'STORE_NOT_FOUND', 'Không tìm thấy cửa hàng.');
        }

        // 1. Orders last 30 days: totals, completion, cancellation reasons, peak hours
        $ordStmt = $pdo->prepare(
            'SELECT id, status, subtotal, cancel_reason, placed_at
             FROM orders
             WHERE store_id = ? AND placed_at >= ?
             ORDER BY placed_at DESC
             LIMIT 1000'
        );
        $ordStmt->execute([$storeId, $sinceStr]);
        $orders = $ordStmt->fetchAll(PDO::FETCH_ASSOC);

        $totalOrders = count($orders);
        $completedOrders = 0;
        $cancelledOrders = 0;
        $grossRevenue = 0.0;
        $hourBuckets = [];
        $cancelReasonCounts = [];

        foreach ($orders as $o) {
            $st = strtolower((string)($o['status'] ?? ''));
            if ($st === 'completed') {
                $completedOrders++;
                $grossRevenue += (float)($o['subtotal'] ?? 0);
            } elseif ($st === 'cancelled') {
                $cancelledOrders++;
                $reason = trim((string)($o['cancel_reason'] ?? ''));
                if ($reason === '') $reason = 'Không ghi lý do';
                $cancelReasonCounts[$reason] = ($cancelReasonCounts[$reason] ?? 0) + 1;
            }
            $ts = strtotime((string)($o['placed_at'] ?? ''));
            if ($ts !== false) {
                $h = (int)date('G', $ts);
                $hourBuckets[$h] = ($hourBuckets[$h] ?? 0) + 1;
            }
        }

        arsort($hourBuckets);
        $peakHours = [];
        foreach (array_slice($hourBuckets, 0, 3, true) as $hour => $cnt) {
            $peakHours[] = [
                'hour' => (int)$hour,
                'windowLabel' => sprintf('%02d:00 – %02d:00', $hour, ($hour + 1) % 24),
                'orderCount' => (int)$cnt,
            ];
        }

        arsort($cancelReasonCounts);
        $topCancelReasons = [];
        foreach (array_slice($cancelReasonCounts, 0, 3, true) as $reason => $cnt) {
            $topCancelReasons[] = ['reason' => $reason, 'count' => (int)$cnt];
        }

        // 2. Dish health: out-of-stock dishes + low-rated dishes from dish_reviews
        $outStmt = $pdo->prepare(
            'SELECT id, name, price FROM dishes WHERE store_id = ? AND deleted_at IS NULL AND is_available = 0 ORDER BY id DESC LIMIT 10'
        );
        $outStmt->execute([$storeId]);
        $outOfStockDishes = array_map(static fn(array $r): array => [
            'dishId' => (string)$r['id'],
            'name' => (string)$r['name'],
            'price' => (float)$r['price'],
        ], $outStmt->fetchAll(PDO::FETCH_ASSOC));

        $lowRatedDishes = [];
        if (SchemaInspector::hasTable($pdo, 'dish_reviews')) {
            $lrStmt = $pdo->prepare(
                'SELECT d.id, d.name, AVG(dr.rating) AS avg_rating, COUNT(dr.id) AS rev_count
                 FROM dish_reviews dr
                 JOIN dishes d ON d.id = dr.dish_id
                 WHERE d.store_id = ? AND d.deleted_at IS NULL
                 GROUP BY d.id, d.name
                 HAVING AVG(dr.rating) <= 3.5
                 ORDER BY avg_rating ASC, rev_count DESC
                 LIMIT 5'
            );
            $lrStmt->execute([$storeId]);
            foreach ($lrStmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $lowRatedDishes[] = [
                    'dishId' => (string)$r['id'],
                    'name' => (string)$r['name'],
                    'avgRating' => round((float)$r['avg_rating'], 1),
                    'reviewCount' => (int)$r['rev_count'],
                ];
            }
        }

        // 3. Unanswered reviews + ready-to-send Vietnamese drafts
        $unansweredReviews = [];
        if (SchemaInspector::hasTable($pdo, 'reviews') && SchemaInspector::hasColumn($pdo, 'reviews', 'seller_reply')) {
            $hasMod = SchemaInspector::hasColumn($pdo, 'reviews', 'moderation_status');
            $modWhere = $hasMod ? " AND r.moderation_status = 'visible'" : '';
            $rvStmt = $pdo->prepare(
                "SELECT r.id, r.order_id, r.store_rating, r.comment, r.created_at, u.name AS customer_name
                 FROM reviews r
                 JOIN users u ON u.id = r.customer_id
                 WHERE r.store_id = ? AND (r.seller_reply IS NULL OR TRIM(r.seller_reply) = '') $modWhere
                 ORDER BY r.store_rating ASC, r.created_at DESC
                 LIMIT 8"
            );
            $rvStmt->execute([$storeId]);
            foreach ($rvStmt->fetchAll(PDO::FETCH_ASSOC) as $rv) {
                $rating = max(1, min(5, (int)($rv['store_rating'] ?? 5)));
                $custName = trim((string)($rv['customer_name'] ?? 'Quý khách'));
                $comment = trim((string)($rv['comment'] ?? ''));
                $drafts = self::buildReplyDrafts((string)$store['name'], $custName, $rating, $comment, '');
                $unansweredReviews[] = [
                    'reviewId' => (string)$rv['id'],
                    'orderId' => (string)($rv['order_id'] ?? ''),
                    'customerName' => $custName,
                    'rating' => $rating,
                    'comment' => $comment,
                    'createdAt' => (string)($rv['created_at'] ?? ''),
                    'suggestedReply' => $drafts[0]['text'],
                    'draftOptions' => $drafts,
                ];
            }
        }

        // 4. Actionable operational insights (100% derived from real store metrics)
        $cancelRate = $totalOrders > 0 ? round(($cancelledOrders / $totalOrders) * 100.0, 1) : 0.0;
        $completionRate = $totalOrders > 0 ? round(($completedOrders / $totalOrders) * 100.0, 1) : 0.0;
        $insights = [];

        if (!empty($peakHours)) {
            $topPeak = $peakHours[0];
            $insights[] = [
                'severity' => 'info',
                'title' => 'Khung giờ cao điểm: ' . $topPeak['windowLabel'],
                'detail' => 'Quán ghi nhận ' . $topPeak['orderCount'] . ' đơn trong khung giờ này (30 ngày qua). Nên sơ chế sẵn nguyên liệu trước 20 phút để giữ thời gian chuẩn bị dưới ' . (int)($store['avg_prep_minutes'] ?? 20) . ' phút.',
                'actionType' => 'schedule',
            ];
        }
        if ($cancelRate >= 10.0 && $cancelledOrders >= 2) {
            $topReason = $topCancelReasons[0]['reason'] ?? 'quá tải/hết món';
            $insights[] = [
                'severity' => 'warning',
                'title' => "Tỷ lệ hủy đơn ở mức {$cancelRate}% ($cancelledOrders/$totalOrders đơn)",
                'detail' => "Lý do phổ biến nhất: \"$topReason\". Hãy dùng nút Tạm ngừng 30 phút hoặc tắt nhanh món hết trong tab Thực đơn để giảm đơn bị hủy.",
                'actionType' => 'orders',
            ];
        }
        if (!empty($lowRatedDishes)) {
            $worst = $lowRatedDishes[0];
            $insights[] = [
                'severity' => 'warning',
                'title' => 'Món cần cải thiện chất lượng: ' . $worst['name'] . ' (' . $worst['avgRating'] . '★)',
                'detail' => 'Món nhận ' . $worst['reviewCount'] . ' đánh giá thấp. Nên kiểm tra lại định lượng, đóng gói nóng/nguội hoặc ghi chú tùy chọn món.',
                'actionType' => 'menu',
            ];
        }
        if (!empty($outOfStockDishes)) {
            $insights[] = [
                'severity' => 'info',
                'title' => count($outOfStockDishes) . ' món đang ở trạng thái Hết món',
                'detail' => 'Kiểm tra lại các món như "' . $outOfStockDishes[0]['name'] . '" để mở bán lại ngay khi nhập đủ nguyên liệu, tránh hụt doanh thu.',
                'actionType' => 'menu',
            ];
        }
        if (!empty($unansweredReviews)) {
            $lowUnans = count(array_filter($unansweredReviews, static fn($r) => $r['rating'] <= 3));
            $insights[] = [
                'severity' => $lowUnans > 0 ? 'warning' : 'success',
                'title' => count($unansweredReviews) . ' đánh giá khách hàng chưa phản hồi',
                'detail' => $lowUnans > 0
                    ? "Có $lowUnans đánh giá 1–3 sao cần phản hồi sớm để giữ uy tín quán. Chọn nhanh mẫu phản hồi gợi ý ngay bên dưới."
                    : 'Phản hồi nhanh lời khen của khách giúp tăng tỷ lệ quay lại đặt món.',
                'actionType' => 'reviews',
            ];
        }
        if (empty($insights)) {
            $insights[] = [
                'severity' => 'success',
                'title' => 'Vận hành cửa hàng đang ổn định',
                'detail' => 'Chưa phát hiện cảnh báo bất thường về hủy đơn, hết món hay đánh giá thấp. Có thể tạo thêm Voucher riêng của quán để đẩy đơn khung giờ thấp điểm.',
                'actionType' => 'vouchers',
            ];
        }

        return [
            'storeName' => (string)$store['name'],
            'windowDays' => 30,
            'generatedAt' => date('Y-m-d H:i:s', $now),
            'kpis' => [
                'totalOrders30d' => $totalOrders,
                'completedOrders30d' => $completedOrders,
                'cancelledOrders30d' => $cancelledOrders,
                'completionRatePercent' => $completionRate,
                'cancelRatePercent' => $cancelRate,
                'grossRevenue30dVnd' => (int)round($grossRevenue),
                'storeRatingAvg' => round((float)($store['rating_avg'] ?? 0), 1),
                'storeRatingCount' => (int)($store['rating_count'] ?? 0),
                'outOfStockCount' => count($outOfStockDishes),
                'unansweredReviewsCount' => count($unansweredReviews),
            ],
            'peakHours' => $peakHours,
            'topCancelReasons' => $topCancelReasons,
            'lowRatedDishes' => $lowRatedDishes,
            'outOfStockDishes' => $outOfStockDishes,
            'insights' => $insights,
            'unansweredReviews' => $unansweredReviews,
        ];
    }

    public static function generateReplyDrafts(PDO $pdo, array $actor, int $storeId, array $input): array
    {
        $canStore = StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canManageStore');
        $canOrders = StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canManageOrders');
        if (!$canStore && !$canOrders) {
            throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Bạn không có quyền tạo mẫu phản hồi cho cửa hàng này.');
        }
        $sStmt = $pdo->prepare('SELECT name FROM stores WHERE id = ? LIMIT 1');
        $sStmt->execute([$storeId]);
        $storeName = (string)($sStmt->fetchColumn() ?: 'Quán');

        $customerName = trim((string)($input['customerName'] ?? 'Quý khách'));
        $rating = max(1, min(5, (int)($input['rating'] ?? 5)));
        $comment = trim((string)($input['comment'] ?? ''));
        $dishName = trim((string)($input['dishName'] ?? ''));

        return [
            'drafts' => self::buildReplyDrafts($storeName, $customerName, $rating, $comment, $dishName),
        ];
    }

    public static function buildReplyDrafts(
        string $storeName,
        string $customerName,
        int $rating,
        string $comment,
        string $dishName
    ): array {
        $who = $customerName !== '' ? $customerName : 'anh/chị';
        $dishRef = $dishName !== '' ? " món $dishName" : '';
        $lower = mb_strtolower($comment, 'UTF-8');
        $mentionsLate = str_contains($lower, 'chậm') || str_contains($lower, 'lâu') || str_contains($lower, 'trễ');
        $mentionsCold = str_contains($lower, 'nguội') || str_contains($lower, 'đổ') || str_contains($lower, 'đóng gói');
        $mentionsTaste = str_contains($lower, 'mặn') || str_contains($lower, 'nhạt') || str_contains($lower, 'ngọt') || str_contains($lower, 'cay');

        if ($rating <= 3) {
            $issueFix = match (true) {
                $mentionsLate => 'rút ngắn thời gian chuẩn bị bếp vào khung giờ cao điểm',
                $mentionsCold => 'cải thiện quy cách đóng gói giữ nhiệt và chống tràn kỹ hơn',
                $mentionsTaste => 'điều chỉnh lại công thức nêm nếm để vừa khẩu vị hơn',
                default => 'kiểm tra kỹ lại chất lượng món và khâu đóng gói trước khi bàn giao',
            };
            return [
                [
                    'tone' => 'Xin lỗi chân thành',
                    'text' => "Chào $who, $storeName thành thật xin lỗi vì trải nghiệm chưa trọn vẹn với$dishRef. Quán đã ghi nhận góp ý của bạn và sẽ $issueFix ngay hôm nay. Rất mong có cơ hội phục vụ bạn tốt hơn ở đơn sau!",
                ],
                [
                    'tone' => 'Ngắn gọn & Cầu thị',
                    'text' => "Cảm ơn $who đã góp ý thẳng thắn cho $storeName. Quán xin rút kinh nghiệm và $issueFix. Mong bạn tiếp tục ủng hộ quán nhé!",
                ],
                [
                    'tone' => 'Hỗ trợ trực tiếp',
                    'text' => "Chào $who, $storeName rất tiếc về sự bất tiện lần này. Nếu đơn hàng có vấn đề cần hỗ trợ thêm, bạn nhắn tin trực tiếp cho quán qua mục Tin nhắn để quán chăm sóc chu đáo hơn nhé!",
                ],
            ];
        }

        return [
            [
                'tone' => 'Thân thiện',
                'text' => "Cảm ơn $who đã ủng hộ$dishRef và chấm $rating sao cho $storeName! Sự hài lòng của bạn là động lực để bếp luôn giữ món nóng ngon mỗi ngày. Hẹn gặp lại bạn ở đơn tiếp theo nhé!",
            ],
            [
                'tone' => 'Lịch sự & Ngắn gọn',
                'text' => "$storeName chân thành cảm ơn đánh giá $rating sao từ $who. Rất vui vì bạn hài lòng và mong sớm được phục vụ bạn lần nữa!",
            ],
            [
                'tone' => 'Gợi ý ưu đãi',
                'text' => "Cảm ơn $who rất nhiều vì lời khen dành cho $storeName! Đừng quên theo dõi các mã voucher của quán trên FoodHub cho những lần đặt món tiếp theo nhé!",
            ],
        ];
    }
}

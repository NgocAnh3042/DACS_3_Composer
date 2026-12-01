<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';
require_once __DIR__ . '/DishOptionService.php';
require_once __DIR__ . '/StoreHoursService.php';
require_once __DIR__ . '/ShipperLedgerService.php';
require_once __DIR__ . '/FinancialEngineService.php';

/**
 * Stage 1 (3.2 & 3.3), Stage 3 (5.2), and Stage 5 (7.1) Shared Order Domain Service:
 * - Unifies regular `POST /orders` and AI `AiOrderDraftService` pricing, dish options, store opening hours,
 *   stock tracking, distance shipping fee, voucher locking/calculation, and scheduled delivery (`scheduled_for`).
 * - Enforces DB-backed idempotency (`order_idempotency`) with canonical SHA-256 `payload_hash` verification.
 * - Hydrates order DTOs consistently across Customer, Seller, Shipper, and Admin.
 */
final class OrderDomainService {
    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    /**
     * Shared voucher discount formula used identically by regular checkout and AI checkout.
     */
    public static function calculateVoucherDiscount(array $voucherRow, float $subtotal, float $shippingFee): float {
        $type = (string)($voucherRow['discount_type'] ?? 'fixed');
        $val = (float)($voucherRow['discount_value'] ?? 0);
        $maxCap = isset($voucherRow['max_discount']) && $voucherRow['max_discount'] !== null && (float)$voucherRow['max_discount'] > 0
            ? (float)$voucherRow['max_discount']
            : null;

        $discount = 0.0;
        if ($type === 'percentage') {
            $raw = floor(($subtotal * $val) / 100.0);
            $discount = min($subtotal, $maxCap !== null ? min($raw, $maxCap) : $raw);
        } elseif ($type === 'fixed') {
            $discount = min($subtotal + $shippingFee, round($val));
        } elseif ($type === 'free_shipping') {
            $discount = min($shippingFee, $maxCap !== null ? min($shippingFee, $maxCap) : $shippingFee);
        }
        return round(max(0.0, min($discount, $subtotal + $shippingFee)), 2);
    }

    /**
     * Lock and validate a voucher by ID or code inside an active transaction (`FOR UPDATE`),
     * preventing last-slot race conditions (`used_count < usage_limit`).
     *
     * @return array{voucher: array, discount: float}|null
     */
    public static function validateAndLockVoucher(
        PDO $pdo,
        int $storeId,
        ?int $voucherId,
        ?string $voucherCode,
        float $subtotal,
        float $shippingFee,
        int $nowTs
    ): ?array {
        $cleanCode = $voucherCode !== null ? strtoupper(trim($voucherCode)) : '';
        if (($voucherId === null || $voucherId <= 0) && ($cleanCode === '' || $cleanCode === 'NONE')) {
            return null;
        }

        $lock = self::forUpdate($pdo);
        if ($voucherId !== null && $voucherId > 0) {
            $stmt = $pdo->prepare('SELECT * FROM vouchers WHERE id = ?' . $lock);
            $stmt->execute([$voucherId]);
        } else {
            $stmt = $pdo->prepare('SELECT * FROM vouchers WHERE UPPER(code) = ?' . $lock);
            $stmt->execute([$cleanCode]);
        }
        $v = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$v || !(bool)$v['is_active']) {
            throw new FoodHubDomainException(422, 'VOUCHER_INACTIVE', 'Voucher không tồn tại hoặc đã ngừng áp dụng.');
        }
        if ($v['store_id'] !== null && (int)$v['store_id'] > 0 && (int)$v['store_id'] !== $storeId) {
            throw new FoodHubDomainException(422, 'VOUCHER_WRONG_STORE', 'Voucher này không áp dụng cho cửa hàng bạn chọn.');
        }
        $startsTs = !empty($v['starts_at']) ? strtotime((string)$v['starts_at']) : false;
        $endsTs = !empty($v['ends_at']) ? strtotime((string)$v['ends_at']) : false;
        if ($startsTs !== false && $startsTs > $nowTs) {
            throw new FoodHubDomainException(422, 'VOUCHER_NOT_STARTED', 'Voucher chưa đến thời gian có hiệu lực.');
        }
        if ($endsTs !== false && $endsTs < $nowTs) {
            throw new FoodHubDomainException(422, 'VOUCHER_EXPIRED', 'Voucher đã hết hạn sử dụng.');
        }
        if ($subtotal + 0.001 < (float)$v['min_order_amount']) {
            throw new FoodHubDomainException(
                422,
                'VOUCHER_MIN_ORDER_NOT_MET',
                'Đơn hàng cần đạt tối thiểu ' . number_format((float)$v['min_order_amount'], 0, ',', '.') . 'đ để dùng voucher này.'
            );
        }
        if ($v['usage_limit'] !== null && (int)$v['usage_limit'] > 0 && (int)$v['used_count'] >= (int)$v['usage_limit']) {
            throw new FoodHubDomainException(409, 'VOUCHER_EXHAUSTED', 'Voucher vừa hết lượt sử dụng.');
        }

        $discount = self::calculateVoucherDiscount($v, $subtotal, $shippingFee);
        return [
            'voucher' => $v,
            'discount' => $discount,
        ];
    }

    /**
     * Build a deterministic SHA-256 fingerprint of the order creation request payload
     * so replaying the same idempotencyKey with different cart/address/payment contents is rejected!
     */
    public static function canonicalPayloadHash(array $input): string {
        $normItems = [];
        foreach ((array)($input['items'] ?? []) as $it) {
            if (!is_array($it)) continue;
            $optIds = [];
            foreach ((array)($it['optionIds'] ?? $it['selectedOptionIds'] ?? []) as $oid) {
                if (is_numeric($oid)) $optIds[] = (int)$oid;
            }
            if (!$optIds && is_array($it['selectedOptions'] ?? null)) {
                foreach ($it['selectedOptions'] as $so) {
                    if (is_array($so) && isset($so['optionId']) && is_numeric($so['optionId'])) {
                        $optIds[] = (int)$so['optionId'];
                    }
                }
            }
            sort($optIds);
            $normItems[] = [
                'd' => (int)($it['dishId'] ?? 0),
                'q' => max(1, (int)($it['quantity'] ?? 1)),
                'o' => array_values(array_unique($optIds)),
                'n' => trim((string)($it['note'] ?? '')),
            ];
        }
        usort($normItems, static fn($a, $b) => strcmp(json_encode($a), json_encode($b)));

        $method = strtolower(trim((string)($input['paymentMethod'] ?? 'cash')));
        $method = in_array($method, ['payos', 'online'], true) ? 'payos' : 'cash';

        $canonical = [
            'storeId' => (int)($input['restaurantId'] ?? 0),
            'items' => $normItems,
            'address' => trim((string)($input['customerAddress'] ?? '')),
            'phone' => trim((string)($input['customerPhone'] ?? '')),
            'lat' => isset($input['customerLat']) && is_numeric($input['customerLat']) ? round((float)$input['customerLat'], 5) : null,
            'lng' => isset($input['customerLng']) && is_numeric($input['customerLng']) ? round((float)$input['customerLng'], 5) : null,
            'method' => $method,
            'voucherId' => (int)($input['appliedPromotionId'] ?? 0),
            'voucherCode' => strtoupper(trim((string)($input['voucherCode'] ?? ''))),
            'scheduledFor' => trim((string)($input['scheduledFor'] ?? '')),
        ];

        return hash('sha256', json_encode($canonical, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES));
    }

    /**
     * Extract `idempotencyKey` from body or standard HTTP headers.
     */
    public static function extractIdempotencyKey(array $input): ?string {
        $candidates = [
            $input['idempotencyKey'] ?? null,
            $_SERVER['HTTP_IDEMPOTENCY_KEY'] ?? null,
            $_SERVER['HTTP_X_IDEMPOTENCY_KEY'] ?? null,
        ];
        foreach ($candidates as $raw) {
            if (is_string($raw) && trim($raw) !== '') {
                $clean = trim($raw);
                if (strlen($clean) > 120) {
                    throw new FoodHubDomainException(422, 'INVALID_IDEMPOTENCY_KEY', 'Khóa idempotencyKey vượt quá 120 ký tự.');
                }
                return $clean;
            }
        }
        return null;
    }

    /**
     * Authoritative Server-Side Checkout Quote (`POST /orders/quote`) before customer confirmation.
     * Returns exact integer VND breakdown (items, merchant/platform discount, shipping, service fee, tax, total, policy code).
     */
    public static function quoteOrder(
        PDO $pdo,
        array $config,
        array $customer,
        array $input,
        ?int $nowTs = null
    ): array {
        $now = $nowTs ?? time();
        $storeId = (int)($input['restaurantId'] ?? 0);
        $rawItems = $input['items'] ?? [];
        if ($storeId <= 0 || !is_array($rawItems) || count($rawItems) === 0) {
            throw new FoodHubDomainException(422, 'MISSING_STORE_OR_ITEMS', 'Vui lòng chọn cửa hàng và ít nhất 1 món ăn.');
        }

        $sStmt = $pdo->prepare('SELECT id, name, latitude, longitude, is_open, status, avg_prep_minutes FROM stores WHERE id = ? AND deleted_at IS NULL LIMIT 1');
        $sStmt->execute([$storeId]);
        $storeRow = $sStmt->fetch(PDO::FETCH_ASSOC);
        if (!$storeRow) {
            throw new FoodHubDomainException(404, 'STORE_NOT_FOUND', 'Không tìm thấy cửa hàng.');
        }

        $subtotalVnd = 0;
        foreach ($rawItems as $it) {
            $did = (int)($it['dishId'] ?? 0);
            $qty = max(1, min(99, (int)($it['quantity'] ?? 1)));
            $dStmt = $pdo->prepare('SELECT id, store_id, name, price, is_available FROM dishes WHERE id = ? AND deleted_at IS NULL LIMIT 1');
            $dStmt->execute([$did]);
            $d = $dStmt->fetch(PDO::FETCH_ASSOC);
            if (!$d || (int)$d['store_id'] !== $storeId) {
                throw new FoodHubDomainException(422, 'DISH_NOT_IN_STORE', 'Món ăn không thuộc cửa hàng đang chọn.');
            }
            $rawOptIds = (array)($it['optionIds'] ?? $it['selectedOptionIds'] ?? []);
            $optValidation = DishOptionService::validateDishSelection($pdo, $did, (string)$d['name'], $rawOptIds);
            $unitVnd = (int)round((float)$d['price'] + $optValidation['extraTotal']);
            $subtotalVnd += ($unitVnd * $qty);
        }

        $storeLat = $storeRow['latitude'] !== null ? (float)$storeRow['latitude'] : null;
        $storeLng = $storeRow['longitude'] !== null ? (float)$storeRow['longitude'] : null;
        $custLat = isset($input['customerLat']) && is_numeric($input['customerLat']) ? (float)$input['customerLat'] : null;
        $custLng = isset($input['customerLng']) && is_numeric($input['customerLng']) ? (float)$input['customerLng'] : null;

        $routeEst = ShipperLedgerService::estimateRouteAndEta(
            $storeLat,
            $storeLng,
            $custLat,
            $custLng,
            $storeRow['avg_prep_minutes'] !== null ? (int)$storeRow['avg_prep_minutes'] : 20,
            $config
        );
        $distKm = $routeEst['airDistanceKm'];
        $shippingFeeVnd = (int)round(function_exists('foodhubShippingFee')
            ? (float)foodhubShippingFee($distKm, (float)($config['delivery_fee'] ?? 15000))
            : (float)($config['delivery_fee'] ?? 15000));

        $voucherId = isset($input['appliedPromotionId']) && is_numeric($input['appliedPromotionId']) ? (int)$input['appliedPromotionId'] : null;
        $voucherCode = isset($input['voucherCode']) ? trim((string)$input['voucherCode']) : '';
        $voucherRow = null;
        if (($voucherId !== null && $voucherId > 0) || ($voucherCode !== '' && strtoupper($voucherCode) !== 'NONE')) {
            try {
                $vRes = self::validateAndLockVoucher($pdo, $storeId, $voucherId, $voucherCode, (float)$subtotalVnd, (float)$shippingFeeVnd, $now);
                $voucherRow = $vRes['voucher'] ?? null;
            } catch (FoodHubDomainException) {
                $voucherRow = null;
            }
        }

        $methodRaw = strtolower(trim((string)($input['paymentMethod'] ?? 'cash')));
        $paymentMethod = in_array($methodRaw, ['payos', 'online'], true) ? 'payos' : 'cash';
        $policy = FinancialEngineService::resolveEffectivePolicy($pdo, $storeId, $now, $config);
        $alloc = FinancialEngineService::computeOrderAllocation($subtotalVnd, $shippingFeeVnd, $policy, $paymentMethod, $voucherRow);

        return [
            'feePolicyCode' => $alloc['feePolicyCode'],
            'itemsGrossVnd' => $alloc['itemsGrossVnd'],
            'shippingFeeVnd' => $alloc['shippingFeeGrossVnd'],
            'serviceFeeVnd' => $alloc['customerServiceFeeGrossVnd'],
            'merchantDiscountVnd' => $alloc['merchantFundedItemDiscountVnd'] + $alloc['merchantFundedShippingDiscountVnd'],
            'platformDiscountVnd' => $alloc['platformFundedDiscountVnd'],
            'discountVnd' => $alloc['totalCustomerDiscountVnd'],
            'voucherFundingSource' => strtoupper($alloc['voucherFundingSource']),
            'taxMode' => strtoupper($alloc['taxMode']),
            'taxAmountVnd' => $alloc['taxAmountVnd'],
            'totalVnd' => $alloc['customerPayableVnd'],
            'distanceKm' => $distKm,
            'estimatedMinutes' => $routeEst['estimatedMinutes'],
        ];
    }

    /**
     * Authoritative Order Creation for `POST /orders` (Stage 1.2, 1.3, 3.2, 5.1 & Section 7 Financial Sync).
     */
    public static function createOrder(
        PDO $pdo,
        array $config,
        array $customer,
        array $input,
        ?int $nowTs = null
    ): array {
        if (($customer['role'] ?? '') !== 'customer') {
            throw new FoodHubDomainException(403, 'CUSTOMER_ONLY', 'Chỉ tài khoản khách hàng được phép đặt đơn.');
        }

        $userId = (int)$customer['id'];
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $storeId = (int)($input['restaurantId'] ?? 0);
        $rawItems = $input['items'] ?? [];
        if ($storeId <= 0 || !is_array($rawItems) || count($rawItems) === 0) {
            throw new FoodHubDomainException(422, 'MISSING_STORE_OR_ITEMS', 'Vui lòng chọn cửa hàng và ít nhất 1 món ăn.');
        }

        $address = trim((string)($input['customerAddress'] ?? ''));
        $receiver = trim((string)($input['customerName'] ?? ($customer['name'] ?? '')));
        $phone = trim((string)($input['customerPhone'] ?? ($customer['phone'] ?? '')));
        if ($address === '' || $phone === '') {
            throw new FoodHubDomainException(422, 'MISSING_DELIVERY_CONTACT', 'Vui lòng nhập đầy đủ địa chỉ và số điện thoại nhận hàng.');
        }

        $idempotencyKey = self::extractIdempotencyKey($input);
        $payloadHash = self::canonicalPayloadHash($input);
        $hasIdemTable = $idempotencyKey !== null && SchemaInspector::hasTable($pdo, 'order_idempotency');

        // 1. Check / Reserve Idempotency Slot BEFORE opening order transaction
        if ($hasIdemTable) {
            $chk = $pdo->prepare('SELECT * FROM order_idempotency WHERE user_id = ? AND idempotency_key = ? LIMIT 1');
            $chk->execute([$userId, $idempotencyKey]);
            $existing = $chk->fetch(PDO::FETCH_ASSOC);

            if ($existing) {
                if ((string)$existing['payload_hash'] !== $payloadHash) {
                    throw new FoodHubDomainException(
                        409,
                        'IDEMPOTENCY_PAYLOAD_MISMATCH',
                        'Khóa chống trùng đơn (idempotencyKey) đã được gắn với một nội dung đặt hàng khác.'
                    );
                }
                if ($existing['status'] === 'completed' && !empty($existing['response_json'])) {
                    $saved = json_decode((string)$existing['response_json'], true);
                    if (is_array($saved)) {
                        $saved['idempotentReplay'] = true;
                        return $saved;
                    }
                }
                $ageSec = !empty($existing['updated_at']) ? ($now - (int)strtotime((string)$existing['updated_at'])) : 0;
                if ($existing['status'] === 'processing' && $ageSec < 60) {
                    throw new FoodHubDomainException(
                        409,
                        'ORDER_REQUEST_IN_PROGRESS',
                        'Đơn hàng đang được xử lý, vui lòng không bấm đặt lặp lại.'
                    );
                }
                $pdo->prepare("UPDATE order_idempotency SET status = 'processing', updated_at = ? WHERE id = ?")
                    ->execute([$nowStr, (int)$existing['id']]);
            } else {
                try {
                    $pdo->prepare(
                        'INSERT INTO order_idempotency (user_id, idempotency_key, payload_hash, status, created_at, updated_at)
                         VALUES (?, ?, ?, \'processing\', ?, ?)'
                    )->execute([$userId, $idempotencyKey, $payloadHash, $nowStr, $nowStr]);
                } catch (PDOException $dupEx) {
                    // Concurrent thread inserted the exact same (user_id, idempotency_key) first!
                    $rechk = $pdo->prepare('SELECT * FROM order_idempotency WHERE user_id = ? AND idempotency_key = ? LIMIT 1');
                    $rechk->execute([$userId, $idempotencyKey]);
                    $raceRow = $rechk->fetch(PDO::FETCH_ASSOC);
                    if ($raceRow && (string)$raceRow['payload_hash'] !== $payloadHash) {
                        throw new FoodHubDomainException(409, 'IDEMPOTENCY_PAYLOAD_MISMATCH', 'Khóa idempotencyKey xung đột với nội dung giỏ hàng khác.');
                    }
                    if ($raceRow && $raceRow['status'] === 'completed' && !empty($raceRow['response_json'])) {
                        $saved = json_decode((string)$raceRow['response_json'], true);
                        if (is_array($saved)) {
                            $saved['idempotentReplay'] = true;
                            return $saved;
                        }
                    }
                    throw new FoodHubDomainException(409, 'ORDER_REQUEST_IN_PROGRESS', 'Yêu cầu đặt hàng đồng thời đang được xử lý.');
                }
            }
        }

        $pdo->beginTransaction();
        try {
            // 2. Lock store & validate open hours / break / scheduled_for
            $extraStoreCols = [];
            foreach (['open_time', 'close_time', 'avg_prep_minutes', 'closed_until', 'closure_reason'] as $sc) {
                if (SchemaInspector::hasColumn($pdo, 'stores', $sc)) $extraStoreCols[] = $sc;
            }
            $storeCols = 'id, name, latitude, longitude, is_open, status' . ($extraStoreCols ? (', ' . implode(', ', $extraStoreCols)) : '');
            $sStmt = $pdo->prepare("SELECT $storeCols FROM stores WHERE id = ? AND deleted_at IS NULL" . $lock);
            $sStmt->execute([$storeId]);
            $storeRow = $sStmt->fetch(PDO::FETCH_ASSOC);
            if (!$storeRow) {
                throw new FoodHubDomainException(404, 'STORE_NOT_FOUND', 'Không tìm thấy cửa hàng.');
            }

            $rawScheduledFor = isset($input['scheduledFor']) ? (string)$input['scheduledFor'] : null;
            $scheduleInfo = StoreHoursService::validateOrderTiming($pdo, $storeRow, $rawScheduledFor, $now);
            $scheduledFor = $scheduleInfo['scheduledFor'];

            // 3. Collect dish IDs in deterministic ascending order & lock rows (`FOR UPDATE`)
            $totalQtyByDish = [];
            foreach ($rawItems as $it) {
                $did = (int)($it['dishId'] ?? 0);
                $qty = max(1, min(99, (int)($it['quantity'] ?? 1)));
                if ($did <= 0) {
                    throw new FoodHubDomainException(422, 'INVALID_DISH_ID', 'Mã món ăn trong giỏ hàng không hợp lệ.');
                }
                $totalQtyByDish[$did] = ($totalQtyByDish[$did] ?? 0) + $qty;
            }
            ksort($totalQtyByDish);
            $dishIds = array_keys($totalQtyByDish);
            $marks = implode(',', array_fill(0, count($dishIds), '?'));
            $hasStockCol = SchemaInspector::hasColumn($pdo, 'dishes', 'stock_quantity');
            $hasDishPauseCol = SchemaInspector::hasColumn($pdo, 'dishes', 'paused_until');
            $hasDishHiddenCol = SchemaInspector::hasColumn($pdo, 'dishes', 'is_hidden');
            $dishCols = 'id, store_id, name, price, is_available'
                . ($hasStockCol ? ', stock_quantity' : '')
                . ($hasDishPauseCol ? ', paused_until' : '')
                . ($hasDishHiddenCol ? ', is_hidden' : '');
            $dStmt = $pdo->prepare("SELECT $dishCols FROM dishes WHERE id IN ($marks) AND deleted_at IS NULL ORDER BY id ASC" . $lock);
            $dStmt->execute($dishIds);
            $dishById = [];
            foreach ($dStmt->fetchAll(PDO::FETCH_ASSOC) as $d) {
                $dishById[(int)$d['id']] = $d;
            }

            foreach ($totalQtyByDish as $did => $sumQty) {
                $d = $dishById[$did] ?? null;
                if (!$d || (int)$d['store_id'] !== $storeId) {
                    throw new FoodHubDomainException(422, 'DISH_NOT_IN_STORE', 'Món ăn không tồn tại hoặc không thuộc cửa hàng đang chọn.');
                }
                $isPausedDish = $hasDishPauseCol && !empty($d['paused_until']) && strtotime((string)$d['paused_until']) > $now;
                $isHiddenDish = $hasDishHiddenCol && (bool)$d['is_hidden'];
                if (!(bool)$d['is_available'] || $isPausedDish || $isHiddenDish) {
                    throw new FoodHubDomainException(
                        409,
                        'DISH_OUT_OF_STOCK',
                        'Món "' . $d['name'] . '" vừa tạm ngừng bán.',
                        ['dishId' => (string)$did, 'dishName' => (string)$d['name']]
                    );
                }
                if ($hasStockCol && $d['stock_quantity'] !== null && (int)$d['stock_quantity'] < $sumQty) {
                    throw new FoodHubDomainException(
                        409,
                        'INSUFFICIENT_STOCK',
                        'Món "' . $d['name'] . '" chỉ còn ' . (int)$d['stock_quantity'] . ' phần trong kho.',
                        ['dishId' => (string)$did, 'remainingStock' => (int)$d['stock_quantity']]
                    );
                }
            }

            // 4. Validate options & build priced lines (integer VND exactness)
            $pricedLines = [];
            $subtotalVnd = 0;
            $priceChanges = [];

            foreach ($rawItems as $it) {
                $did = (int)$it['dishId'];
                $qty = max(1, min(99, (int)($it['quantity'] ?? 1)));
                $d = $dishById[$did];
                $basePriceVnd = (int)round((float)$d['price']);

                $rawOptIds = (array)($it['optionIds'] ?? $it['selectedOptionIds'] ?? []);
                if (!$rawOptIds && is_array($it['selectedOptions'] ?? null)) {
                    foreach ($it['selectedOptions'] as $so) {
                        if (is_array($so) && isset($so['optionId'])) {
                            $rawOptIds[] = $so['optionId'];
                        }
                    }
                }
                $optValidation = DishOptionService::validateDishSelection($pdo, $did, (string)$d['name'], $rawOptIds);
                $unitPriceVnd = $basePriceVnd + (int)round($optValidation['extraTotal']);
                $lineTotalVnd = $unitPriceVnd * $qty;

                if (isset($it['expectedUnitPrice']) && is_numeric($it['expectedUnitPrice'])) {
                    $expUnitVnd = (int)round((float)$it['expectedUnitPrice']);
                    if (abs($expUnitVnd - $unitPriceVnd) > 0) {
                        $priceChanges[] = [
                            'dishId' => (string)$did,
                            'dishName' => (string)$d['name'],
                            'expectedUnitPrice' => (float)$expUnitVnd,
                            'liveUnitPrice' => (float)$unitPriceVnd,
                        ];
                    }
                }

                $subtotalVnd += $lineTotalVnd;
                $pricedLines[] = [
                    'dishId' => $did,
                    'dishName' => (string)$d['name'],
                    'unitPrice' => (float)$unitPriceVnd,
                    'quantity' => $qty,
                    'lineTotal' => (float)$lineTotalVnd,
                    'note' => mb_substr(trim((string)($it['note'] ?? '')), 0, 500, 'UTF-8'),
                    'options' => $optValidation['options'],
                ];
            }
            $subtotal = (float)$subtotalVnd;

            if ($priceChanges !== []) {
                throw new FoodHubDomainException(
                    409,
                    'PRICE_CHANGED',
                    'Giá món hoặc phụ thu tùy chọn vừa thay đổi. Vui lòng kiểm tra lại giỏ hàng trước khi xác nhận.',
                    ['priceChanges' => $priceChanges, 'liveSubtotal' => $subtotal]
                );
            }

            // 5. Compute distance, ETA & locked shipping fee
            $storeLat = $storeRow['latitude'] !== null ? (float)$storeRow['latitude'] : null;
            $storeLng = $storeRow['longitude'] !== null ? (float)$storeRow['longitude'] : null;
            $custLat = isset($input['customerLat']) && is_numeric($input['customerLat']) ? (float)$input['customerLat'] : null;
            $custLng = isset($input['customerLng']) && is_numeric($input['customerLng']) ? (float)$input['customerLng'] : null;

            $routeEst = ShipperLedgerService::estimateRouteAndEta(
                $storeLat,
                $storeLng,
                $custLat,
                $custLng,
                $storeRow['avg_prep_minutes'] !== null ? (int)$storeRow['avg_prep_minutes'] : 20,
                $config
            );
            $distKm = $routeEst['airDistanceKm'];
            $shippingFeeVnd = (int)round(function_exists('foodhubShippingFee')
                ? (float)foodhubShippingFee($distKm, (float)($config['delivery_fee'] ?? 15000))
                : (float)($config['delivery_fee'] ?? 15000));
            $shippingFee = (float)$shippingFeeVnd;

            // 6. Validate & lock voucher (`FOR UPDATE`) + Resolve Authoritative Fee Policy & Financial Allocation!
            $voucherId = isset($input['appliedPromotionId']) && is_numeric($input['appliedPromotionId']) ? (int)$input['appliedPromotionId'] : null;
            $voucherCode = isset($input['voucherCode']) ? (string)$input['voucherCode'] : null;
            $voucherRes = self::validateAndLockVoucher($pdo, $storeId, $voucherId, $voucherCode, $subtotal, $shippingFee, $now);
            $appliedVoucher = $voucherRes['voucher'] ?? null;

            $methodRaw = strtolower(trim((string)($input['paymentMethod'] ?? 'cash')));
            $paymentMethod = in_array($methodRaw, ['payos', 'online'], true) ? 'payos' : 'cash';

            // Scheduled orders lock the active policy at the moment of order confirmation (Section 7)
            $policy = FinancialEngineService::resolveEffectivePolicy($pdo, $storeId, $now, $config);
            $alloc = FinancialEngineService::computeOrderAllocation(
                $subtotalVnd,
                $shippingFeeVnd,
                $policy,
                $paymentMethod,
                $appliedVoucher
            );

            $discount = (float)$alloc['totalCustomerDiscountVnd'];
            $serviceFee = (float)$alloc['customerServiceFeeGrossVnd'];
            $total = (float)$alloc['customerPayableVnd'];

            // Guard against policy or price changes since customer viewed quote (`expectedTotal` / `expectedPolicyCode`)
            if (!empty($input['expectedPolicyCode']) && trim((string)$input['expectedPolicyCode']) !== $alloc['feePolicyCode']) {
                throw new FoodHubDomainException(
                    409,
                    'PRICE_CHANGED',
                    'Chính sách phí vừa cập nhật sang phiên bản mới. Vui lòng xem lại chi tiết phí và xác nhận lại.',
                    [
                        'liveTotal' => $total,
                        'liveSubtotal' => $subtotal,
                        'shippingFee' => $shippingFee,
                        'serviceFee' => $serviceFee,
                        'discount' => $discount,
                        'feePolicyCode' => $alloc['feePolicyCode'],
                    ]
                );
            }
            if (isset($input['expectedTotal']) && is_numeric($input['expectedTotal'])) {
                $expTotal = round((float)$input['expectedTotal'], 2);
                if (abs($expTotal - $total) > 0.01) {
                    throw new FoodHubDomainException(
                        409,
                        'PRICE_CHANGED',
                        'Tổng thanh toán vừa thay đổi từ ' . number_format($expTotal, 0, ',', '.') . 'đ sang ' . number_format($total, 0, ',', '.') . 'đ. Vui lòng xác nhận lại.',
                        [
                            'expectedTotal' => $expTotal,
                            'liveTotal' => $total,
                            'liveSubtotal' => $subtotal,
                            'shippingFee' => $shippingFee,
                            'serviceFee' => $serviceFee,
                            'discount' => $discount,
                            'feePolicyCode' => $alloc['feePolicyCode'],
                        ]
                    );
                }
            }

            // 7. Decrement tracked stock
            if ($hasStockCol) {
                $decStmt = $pdo->prepare('UPDATE dishes SET stock_quantity = stock_quantity - ? WHERE id = ? AND stock_quantity IS NOT NULL');
                foreach ($totalQtyByDish as $did => $sumQty) {
                    if ($dishById[$did]['stock_quantity'] !== null) {
                        $decStmt->execute([$sumQty, $did]);
                    }
                }
            }

            // 8. Persist Order, Items, Option Snapshots, Voucher, Status Log, Delivery, Payment & Financial Snapshot
            $initialStatus = $paymentMethod === 'payos' ? 'pending_payment' : 'pending';
            $orderCode = 'FH' . date('ymd', $now) . strtoupper(bin2hex(random_bytes(4)));

            $customerNote = mb_substr(trim((string)($input['note'] ?? '')), 0, 900, 'UTF-8');
            $hasScheduledCol = SchemaInspector::hasColumn($pdo, 'orders', 'scheduled_for');
            $hasServiceFeeCol = SchemaInspector::hasColumn($pdo, 'orders', 'service_fee');

            if ($hasScheduledCol && $hasServiceFeeCol) {
                $insOrd = $pdo->prepare(
                    'INSERT INTO orders
                     (code, customer_id, store_id, status, receiver_name, receiver_phone, delivery_address,
                      delivery_lat, delivery_lng, customer_note, subtotal, delivery_fee, service_fee, discount_amount,
                      total_amount, payment_method, payment_status, scheduled_for, placed_at, created_at, updated_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, \'pending\', ?, ?, ?, ?)'
                );
                $insOrd->execute([
                    $orderCode, $userId, $storeId, $initialStatus, $receiver, $phone, $address,
                    $custLat, $custLng, $customerNote !== '' ? $customerNote : null,
                    $subtotal, $shippingFee, $serviceFee, $discount, $total, $paymentMethod, $scheduledFor,
                    $nowStr, $nowStr, $nowStr,
                ]);
            } elseif ($hasScheduledCol) {
                $insOrd = $pdo->prepare(
                    'INSERT INTO orders
                     (code, customer_id, store_id, status, receiver_name, receiver_phone, delivery_address,
                      delivery_lat, delivery_lng, customer_note, subtotal, delivery_fee, discount_amount,
                      total_amount, payment_method, payment_status, scheduled_for, placed_at, created_at, updated_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, \'pending\', ?, ?, ?, ?)'
                );
                $insOrd->execute([
                    $orderCode, $userId, $storeId, $initialStatus, $receiver, $phone, $address,
                    $custLat, $custLng, $customerNote !== '' ? $customerNote : null,
                    $subtotal, $shippingFee, $discount, $total, $paymentMethod, $scheduledFor,
                    $nowStr, $nowStr, $nowStr,
                ]);
            } else {
                $fallbackNote = $scheduledFor !== null
                    ? trim('[Hẹn giao: ' . $scheduleInfo['scheduledDisplay'] . '] ' . $customerNote)
                    : $customerNote;
                $insOrd = $pdo->prepare(
                    'INSERT INTO orders
                     (code, customer_id, store_id, status, receiver_name, receiver_phone, delivery_address,
                      delivery_lat, delivery_lng, customer_note, subtotal, delivery_fee, discount_amount,
                      total_amount, payment_method, payment_status, placed_at, created_at, updated_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, \'pending\', ?, ?, ?)'
                );
                $insOrd->execute([
                    $orderCode, $userId, $storeId, $initialStatus, $receiver, $phone, $address,
                    $custLat, $custLng, $fallbackNote !== '' ? $fallbackNote : null,
                    $subtotal, $shippingFee, $discount, $total, $paymentMethod,
                    $nowStr, $nowStr, $nowStr,
                ]);
            }
            $orderId = (int)$pdo->lastInsertId();

            $insItem = $pdo->prepare(
                'INSERT INTO order_items (order_id, dish_id, dish_name, unit_price, quantity, line_total, note, created_at)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?)'
            );
            $hasItemOpts = SchemaInspector::hasTable($pdo, 'order_item_options');
            $insOpt = $hasItemOpts
                ? $pdo->prepare('INSERT INTO order_item_options (order_item_id, option_id, option_name, extra_price) VALUES (?, ?, ?, ?)')
                : null;

            foreach ($pricedLines as $line) {
                $insItem->execute([
                    $orderId,
                    $line['dishId'],
                    $line['dishName'],
                    $line['unitPrice'],
                    $line['quantity'],
                    $line['lineTotal'],
                    $line['note'] !== '' ? $line['note'] : null,
                    $nowStr,
                ]);
                $orderItemId = (int)$pdo->lastInsertId();
                if ($insOpt !== null) {
                    foreach ($line['options'] as $opt) {
                        $insOpt->execute([$orderItemId, $opt['optionId'], $opt['name'], $opt['extraPrice']]);
                    }
                }
            }

            if ($appliedVoucher !== null) {
                $vid = (int)$appliedVoucher['id'];
                if (SchemaInspector::hasColumn($pdo, 'order_vouchers', 'voucher_state')) {
                    $pdo->prepare("INSERT INTO order_vouchers (order_id, voucher_id, discount_amount, voucher_state) VALUES (?, ?, ?, 'applied')")
                        ->execute([$orderId, $vid, $discount]);
                } else {
                    $pdo->prepare('INSERT INTO order_vouchers (order_id, voucher_id, discount_amount) VALUES (?, ?, ?)')
                        ->execute([$orderId, $vid, $discount]);
                }
                $pdo->prepare('UPDATE vouchers SET used_count = used_count + 1 WHERE id = ?')->execute([$vid]);
            }

            $logNote = $scheduledFor !== null ? ('Đặt đơn hẹn giao lúc ' . $scheduleInfo['scheduledDisplay']) : 'Tạo đơn hàng mới';
            $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, ?, ?, ?, ?)')
                ->execute([$orderId, $initialStatus, $logNote, $userId, $nowStr]);

            // Lock driver payout from exact order financial allocation (`driverPayableVnd`)
            $driverEarning = (float)$alloc['driverPayableVnd'];
            if (SchemaInspector::hasColumn($pdo, 'deliveries', 'estimated_distance_km')) {
                $pdo->prepare(
                    'INSERT INTO deliveries
                     (order_id, status, delivery_fee, driver_earning, estimated_distance_km, route_distance_km, estimated_minutes, created_at, updated_at)
                     VALUES (?, \'unassigned\', ?, ?, ?, ?, ?, ?, ?)'
                )->execute([
                    $orderId,
                    $shippingFee,
                    $driverEarning,
                    $routeEst['airDistanceKm'],
                    $routeEst['roadDistanceKm'],
                    $routeEst['estimatedMinutes'],
                    $nowStr,
                    $nowStr,
                ]);
            } elseif (SchemaInspector::hasColumn($pdo, 'deliveries', 'driver_earning')) {
                $pdo->prepare('INSERT INTO deliveries (order_id, status, delivery_fee, driver_earning, created_at, updated_at) VALUES (?, \'unassigned\', ?, ?, ?, ?)')
                    ->execute([$orderId, $shippingFee, $driverEarning, $nowStr, $nowStr]);
            } else {
                $pdo->prepare('INSERT INTO deliveries (order_id, status, delivery_fee, created_at, updated_at) VALUES (?, \'unassigned\', ?, ?, ?)')
                    ->execute([$orderId, $shippingFee, $nowStr, $nowStr]);
            }

            $pdo->prepare('INSERT INTO payments (order_id, provider, method, amount, status, created_at, updated_at) VALUES (?, ?, ?, ?, \'pending\', ?, ?)')
                ->execute([$orderId, $paymentMethod, $paymentMethod, $total, $nowStr, $nowStr]);

            // Persist immutable per-order financial snapshot (`quoted_obligation`)
            FinancialEngineService::persistOrderSnapshot($pdo, $orderId, $storeId, $userId, $alloc, 'checkout_regular', $now);

            $responsePayload = [
                'id' => (string)$orderId,
                'idempotentReplay' => false,
                'data' => [
                    'id' => (string)$orderId,
                    'code' => $orderCode,
                    'status' => strtoupper($initialStatus),
                    'paymentMethod' => strtoupper($paymentMethod),
                    'paymentStatus' => 'PENDING',
                    'subtotal' => $subtotal,
                    'shippingFee' => $shippingFee,
                    'serviceFee' => $serviceFee,
                    'discountAmount' => $discount,
                    'totalPrice' => $total,
                    'feePolicyCode' => $alloc['feePolicyCode'],
                    'voucherFundingSource' => strtoupper($alloc['voucherFundingSource']),
                    'restaurantId' => (string)$storeId,
                    'scheduledFor' => $scheduledFor,
                ],
            ];

            if ($hasIdemTable) {
                $pdo->prepare(
                    "UPDATE order_idempotency
                     SET status = 'completed', order_id = ?, response_json = ?, updated_at = ?
                     WHERE user_id = ? AND idempotency_key = ?"
                )->execute([
                    $orderId,
                    json_encode($responsePayload, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    $nowStr,
                    $userId,
                    $idempotencyKey,
                ]);
            }

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            if ($hasIdemTable) {
                try {
                    $pdo->prepare("UPDATE order_idempotency SET status = 'failed', updated_at = ? WHERE user_id = ? AND idempotency_key = ? AND status = 'processing'")
                        ->execute([$nowStr, $userId, $idempotencyKey]);
                } catch (Throwable) {}
            }
            throw $e;
        }

        if ($appliedVoucher !== null && function_exists('foodhubInvalidateJsonCache')) {
            foodhubInvalidateJsonCache('catalog-vouchers.json');
        }

        // CRITICAL STAGE 1 RULE: Do NOT push "Có đơn hàng mới" to Seller for unpaid PayOS (`pending_payment`) orders!
        // PayOS orders notify Seller inside `PaymentRefundService::handlePayosWebhook` once paid.
        if ($paymentMethod === 'cash' && function_exists('notifyUser')) {
            try {
                $ownerQ = $pdo->prepare('SELECT m.owner_user_id FROM stores s JOIN merchants m ON m.id = s.merchant_id WHERE s.id = ?');
                $ownerQ->execute([$storeId]);
                $sellerId = (int)$ownerQ->fetchColumn();
                if ($sellerId > 0) {
                    $title = $scheduledFor !== null ? 'Có đơn hẹn giờ mới' : 'Có đơn hàng mới';
                    $body = $scheduledFor !== null
                        ? ('Đơn #' . $orderCode . ' hẹn giao lúc ' . $scheduleInfo['scheduledDisplay'])
                        : ('Bạn vừa nhận đơn #' . $orderCode);
                    notifyUser($pdo, $config, $sellerId, $orderId, 'new_order', $title, $body);
                }
            } catch (Throwable) {}
        }

        return $responsePayload;
    }

    /**
     * Fetch available orders for Shipper (`GET /orders/available`).
     * Holds future scheduled orders out of the immediate driver pool until their prep/dispatch window opens!
     */
    public static function fetchAvailableOrdersForDriver(PDO $pdo, array $viewer, int $limit = 100, int $offset = 0, ?int $nowTs = null): array {
        if (($viewer['role'] ?? '') !== 'driver') {
            throw new FoodHubDomainException(403, 'DRIVER_ONLY', 'Chỉ tài khoản shipper được xem danh sách đơn trống.');
        }
        $now = $nowTs ?? time();
        $hasSched = SchemaInspector::hasColumn($pdo, 'orders', 'scheduled_for');
        $hasDistCols = SchemaInspector::hasColumn($pdo, 'deliveries', 'estimated_distance_km');
        $schedSelect = $hasSched ? ', o.scheduled_for' : '';
        $distSelect = $hasDistCols ? ', d.estimated_distance_km, d.route_distance_km, d.estimated_minutes' : '';
        $schedWhere = $hasSched ? ' AND (o.scheduled_for IS NULL OR o.scheduled_for <= ?)' : '';
        // Max dispatch horizon: 55 minutes ahead; refined per-store `avg_prep_minutes` in loop
        $horizonStr = self::nowStr($now + 55 * 60);

        $sql = "SELECT o.id, o.code, o.placed_at, o.delivered_at, o.status, o.payment_method, o.payment_status,
                       o.subtotal, o.delivery_fee, o.discount_amount, o.total_amount, o.customer_note,
                       o.receiver_name, o.receiver_phone, o.delivery_address, o.delivery_lat, o.delivery_lng,
                       o.store_id, s.name AS store_name, s.address_line AS restaurant_address,
                       s.latitude AS restaurant_lat, s.longitude AS restaurant_lng,
                       s.avg_prep_minutes, d.driver_earning $distSelect $schedSelect
                FROM orders o
                JOIN stores s ON s.id = o.store_id
                JOIN deliveries d ON d.order_id = o.id
                WHERE o.status = 'accepted'
                  AND d.driver_id IS NULL
                  AND NOT (o.payment_method = 'payos' AND o.payment_status <> 'paid')
                  $schedWhere
                ORDER BY o.placed_at ASC, o.id ASC
                LIMIT ? OFFSET ?";

        $stmt = $pdo->prepare($sql);
        $bindIdx = 1;
        if ($hasSched) {
            $stmt->bindValue($bindIdx++, $horizonStr, PDO::PARAM_STR);
        }
        $stmt->bindValue($bindIdx++, $limit, PDO::PARAM_INT);
        $stmt->bindValue($bindIdx++, $offset, PDO::PARAM_INT);
        $stmt->execute();

        $rows = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $o) {
            if ($hasSched && !empty($o['scheduled_for'])) {
                $schedTs = strtotime((string)$o['scheduled_for']);
                $windowMins = StoreHoursService::dispatchWindowMinutes(
                    $o['avg_prep_minutes'] !== null ? (int)$o['avg_prep_minutes'] : 20
                );
                if ($schedTs !== false && $schedTs > ($now + $windowMins * 60)) {
                    continue; // Future scheduled order — hold until prep/dispatch window!
                }
            }
            $sLat = $o['restaurant_lat'] === null ? null : (float)$o['restaurant_lat'];
            $sLng = $o['restaurant_lng'] === null ? null : (float)$o['restaurant_lng'];
            $cLat = $o['delivery_lat'] === null ? null : (float)$o['delivery_lat'];
            $cLng = $o['delivery_lng'] === null ? null : (float)$o['delivery_lng'];
            $distKm = null;
            if ($hasDistCols && $o['route_distance_km'] !== null && (float)$o['route_distance_km'] > 0) {
                $distKm = round((float)$o['route_distance_km'], 2);
            } elseif ($hasDistCols && $o['estimated_distance_km'] !== null && (float)$o['estimated_distance_km'] > 0) {
                $distKm = round((float)$o['estimated_distance_km'], 2);
            } elseif ($sLat !== null && $sLng !== null && $cLat !== null && $cLng !== null) {
                $airKm = function_exists('foodhubDistanceKm')
                    ? foodhubDistanceKm($sLat, $sLng, $cLat, $cLng)
                    : null;
                if ($airKm !== null) {
                    $distKm = round(max($airKm, $airKm * 1.25), 2);
                }
            }
            $estMins = ($hasDistCols && $o['estimated_minutes'] !== null && (int)$o['estimated_minutes'] > 0)
                ? (int)$o['estimated_minutes']
                : ($distKm !== null ? max(5, (int)ceil(($distKm / 24.0) * 60.0)) : null);

            $rows[] = [
                'id' => (string)$o['id'],
                'code' => (string)($o['code'] ?? ('FH' . $o['id'])),
                'time' => (string)$o['placed_at'],
                'scheduledFor' => $hasSched ? ($o['scheduled_for'] ?? null) : null,
                'completedAt' => $o['delivered_at'] ?? null,
                'status' => strtoupper((string)$o['status']),
                'paymentMethod' => strtoupper((string)$o['payment_method']),
                'paymentStatus' => strtoupper((string)$o['payment_status']),
                'isPaid' => $o['payment_status'] === 'paid',
                'totalDishPrice' => (float)$o['subtotal'],
                'shippingFee' => (float)$o['delivery_fee'],
                'driverEarning' => (float)($o['driver_earning'] ?? 0) > 0
                    ? (float)$o['driver_earning']
                    : ShipperLedgerService::calculateDriverEarning((float)$o['delivery_fee']),
                'discountAmount' => (float)($o['discount_amount'] ?? 0),
                'totalPrice' => (float)$o['total_amount'],
                'distanceKm' => $distKm,
                'estimatedMinutes' => $estMins,
                'note' => $o['customer_note'] ?? '',
                'customerName' => (string)$o['receiver_name'],
                'customerPhone' => (string)$o['receiver_phone'],
                'customerAddress' => (string)$o['delivery_address'],
                'customerLat' => $cLat,
                'customerLng' => $cLng,
                'restaurantId' => (string)$o['store_id'],
                'restaurantName' => (string)$o['store_name'],
                'restaurantAddress' => (string)($o['restaurant_address'] ?? ''),
                'restaurantLat' => $sLat,
                'restaurantLng' => $sLng,
                'shipperId' => '',
                'items' => [],
            ];
        }
        return $rows;
    }

    /**
     * Fetch orders (`GET /orders` or `GET /orders/{id}`) hydrated with `selectedOptions`, `scheduledFor`,
     * `paymentStatus`, `refundStatus`, `cancelReason`, and `hasReview`.
     */
    public static function fetchOrders(PDO $pdo, array $viewer, ?int $singleOrderId, int $limit = 100, int $offset = 0): mixed {
        $userId = (int)$viewer['id'];
        $role = (string)($viewer['role'] ?? 'customer');
        $hasSched = SchemaInspector::hasColumn($pdo, 'orders', 'scheduled_for');
        $hasSvcCol = SchemaInspector::hasColumn($pdo, 'orders', 'service_fee');
        $hasPrepCols = SchemaInspector::hasColumn($pdo, 'orders', 'prep_minutes')
            && SchemaInspector::hasColumn($pdo, 'orders', 'estimated_ready_at');
        $hasHandoverCols = SchemaInspector::hasColumn($pdo, 'orders', 'handover_code')
            && SchemaInspector::hasColumn($pdo, 'orders', 'handover_confirmed_at');
        $hasDistCols = SchemaInspector::hasColumn($pdo, 'deliveries', 'estimated_distance_km');
        $hasProofCols = SchemaInspector::hasColumn($pdo, 'deliveries', 'proof_image_url');
        $hasRefunds = SchemaInspector::hasTable($pdo, 'refund_requests');
        $hasReviews = SchemaInspector::hasTable($pdo, 'reviews');
        $hasDishReviews = SchemaInspector::hasTable($pdo, 'dish_reviews');
        $hasSnapshots = SchemaInspector::hasTable($pdo, 'order_financial_snapshots');
        $hasPlateCol = SchemaInspector::hasColumn($pdo, 'drivers', 'vehicle_plate');

        $needRefundReviewMeta = ($role === 'customer' || $role === 'admin');
        $needMerchantSnap = ($role === 'seller' || $role === 'admin') && $hasSnapshots;
        $extraCols = ($hasSched ? ', o.scheduled_for' : '')
            . ($hasSvcCol ? ', o.service_fee' : '')
            . ($hasPrepCols ? ', o.prep_minutes, o.estimated_ready_at' : '')
            . ($hasHandoverCols ? ', o.handover_code, o.handover_bag_count, o.handover_confirmed_at' : '')
            . ($hasDistCols ? ', de.estimated_distance_km, de.route_distance_km, de.estimated_minutes' : '')
            . ($hasProofCols ? ', de.proof_image_url, de.proof_uploaded_at' : '')
            . ($hasPlateCol ? ', dr.vehicle_plate AS driver_vehicle_plate' : '')
            . ($needMerchantSnap ? ', (SELECT ofs.merchant_payable_vnd FROM order_financial_snapshots ofs WHERE ofs.order_id = o.id LIMIT 1) AS snap_merchant_payable_vnd' : '')
            . (($needRefundReviewMeta && $hasRefunds) ? ', (SELECT rr.status FROM refund_requests rr WHERE rr.order_id = o.id ORDER BY rr.id DESC LIMIT 1) AS refund_status' : '')
            . (($needRefundReviewMeta && $hasReviews) ? ', (SELECT rv.id FROM reviews rv WHERE rv.order_id = o.id LIMIT 1) AS review_id' : '');

        $sql = "SELECT o.id, o.code, o.placed_at, o.accepted_at, o.ready_at, o.delivered_at, o.status, o.payment_method, o.payment_status,
                       o.subtotal, o.delivery_fee, o.discount_amount, o.total_amount, o.customer_id,
                       o.customer_note, o.cancel_reason,
                       o.receiver_name, o.receiver_phone, o.delivery_address, o.delivery_lat, o.delivery_lng,
                       o.store_id, s.name AS store_name, s.address_line AS restaurant_address,
                       s.latitude AS restaurant_lat, s.longitude AS restaurant_lng,
                       s.cover_url AS restaurant_cover, de.driver_earning,
                       su.firebase_uid AS shipper_uid, su.name AS driver_name, su.phone AS driver_phone,
                       cu.firebase_uid AS customer_uid,
                       COALESCE(o.delivered_at, de.delivered_at, (SELECT MAX(sl.created_at) FROM order_status_logs sl WHERE sl.order_id = o.id AND sl.status = 'completed')) AS completed_at
                       $extraCols
                FROM orders o
                JOIN stores s ON s.id = o.store_id
                JOIN users cu ON cu.id = o.customer_id
                LEFT JOIN deliveries de ON de.order_id = o.id
                LEFT JOIN drivers dr ON dr.id = de.driver_id
                LEFT JOIN users su ON su.id = dr.user_id";

        $params = [];
        if ($role === 'customer') {
            $sql .= ' WHERE o.customer_id = ?';
            $params[] = $userId;
        } elseif ($role === 'seller') {
            if (SchemaInspector::hasTable($pdo, 'store_staff')) {
                $sql .= ' LEFT JOIN merchants m ON m.id = s.merchant_id
                          WHERE (m.owner_user_id = ? OR EXISTS (SELECT 1 FROM store_staff ss WHERE ss.store_id = s.id AND ss.user_id = ? AND ss.is_active = 1))';
                $params[] = $userId;
                $params[] = $userId;
            } else {
                $sql .= ' JOIN merchants m ON m.id = s.merchant_id WHERE m.owner_user_id = ?';
                $params[] = $userId;
            }
        } elseif ($role === 'driver') {
            if ($singleOrderId !== null) {
                $sql .= " WHERE (dr.user_id = ? OR (o.status = 'accepted' AND de.driver_id IS NULL))";
            } else {
                $sql .= ' WHERE dr.user_id = ?';
            }
            $params[] = $userId;
        }

        if ($singleOrderId !== null) {
            $sql .= ($params ? ' AND' : ' WHERE') . ' o.id = ?';
            $params[] = $singleOrderId;
        }

        $sql .= ' ORDER BY o.placed_at DESC, o.id DESC';
        if ($singleOrderId !== null) {
            $sql .= ' LIMIT 1';
            $stmt = $pdo->prepare($sql);
            $stmt->execute($params);
        } else {
            $sql .= ' LIMIT ? OFFSET ?';
            $stmt = $pdo->prepare($sql);
            foreach ($params as $i => $p) {
                $stmt->bindValue($i + 1, $p, is_int($p) ? PDO::PARAM_INT : PDO::PARAM_STR);
            }
            $stmt->bindValue(count($params) + 1, $limit, PDO::PARAM_INT);
            $stmt->bindValue(count($params) + 2, $offset, PDO::PARAM_INT);
            $stmt->execute();
        }

        $orders = $stmt->fetchAll(PDO::FETCH_ASSOC);
        if (!$orders) {
            return $singleOrderId !== null ? null : [];
        }

        $itemsByOrder = [];
        $orderItemIds = [];
        $itemIndexMap = []; // order_item_id => [order_id, idx]

        foreach (array_chunk(array_column($orders, 'id'), 500) as $ids) {
            $marks = implode(',', array_fill(0, count($ids), '?'));
            $iStmt = $pdo->prepare(
                "SELECT oi.id, oi.order_id, oi.dish_id, oi.dish_name, oi.quantity, oi.unit_price, oi.note,
                        d.image_url AS dish_image_url
                 FROM order_items oi
                 LEFT JOIN dishes d ON d.id = oi.dish_id
                 WHERE oi.order_id IN ($marks)
                 ORDER BY oi.order_id ASC, oi.id ASC"
            );
            $iStmt->execute($ids);
            foreach ($iStmt->fetchAll(PDO::FETCH_ASSOC) as $i) {
                $oid = (int)$i['order_id'];
                $itemId = (int)$i['id'];
                $idx = count($itemsByOrder[$oid] ?? []);
                $itemsByOrder[$oid][$idx] = [
                    'dishId' => (string)($i['dish_id'] ?? ''),
                    'name' => (string)$i['dish_name'],
                    'quantity' => (int)$i['quantity'],
                    'price' => (float)$i['unit_price'],
                    'imageUrl' => (string)($i['dish_image_url'] ?? ''),
                    'note' => (string)($i['note'] ?? ''),
                    'selectedOptions' => [],
                    'optionsSummary' => '',
                ];
                $orderItemIds[] = $itemId;
                $itemIndexMap[$itemId] = [$oid, $idx];
            }
        }

        if ($orderItemIds && SchemaInspector::hasTable($pdo, 'order_item_options')) {
            foreach (array_chunk($orderItemIds, 500) as $chunk) {
                $marks = implode(',', array_fill(0, count($chunk), '?'));
                $oStmt = $pdo->prepare(
                    "SELECT order_item_id, option_id, option_name, extra_price
                     FROM order_item_options
                     WHERE order_item_id IN ($marks)
                     ORDER BY id ASC"
                );
                $oStmt->execute($chunk);
                foreach ($oStmt->fetchAll(PDO::FETCH_ASSOC) as $opt) {
                    $itemId = (int)$opt['order_item_id'];
                    if (!isset($itemIndexMap[$itemId])) continue;
                    [$oid, $idx] = $itemIndexMap[$itemId];
                    $itemsByOrder[$oid][$idx]['selectedOptions'][] = [
                        'optionId' => $opt['option_id'] !== null ? (string)$opt['option_id'] : '',
                        'name' => (string)$opt['option_name'],
                        'extraPrice' => (float)$opt['extra_price'],
                    ];
                }
            }
            foreach ($itemsByOrder as $oid => &$orderItems) {
                foreach ($orderItems as &$itemDto) {
                    if (!empty($itemDto['selectedOptions'])) {
                        $names = array_map(static fn($so) => $so['name'], $itemDto['selectedOptions']);
                        $itemDto['optionsSummary'] = implode(', ', $names);
                    }
                }
            }
            unset($orderItems, $itemDto);
        }

        $dishRatingsByOrderDish = [];
        if ($hasDishReviews && ($role === 'customer' || $role === 'admin')) {
            foreach (array_chunk(array_column($orders, 'id'), 500) as $chunk) {
                $marks = implode(',', array_fill(0, count($chunk), '?'));
                $drSt = $pdo->prepare("SELECT order_id, dish_id, rating, comment FROM dish_reviews WHERE order_id IN ($marks)");
                $drSt->execute($chunk);
                foreach ($drSt->fetchAll(PDO::FETCH_ASSOC) as $dr) {
                    $dishRatingsByOrderDish[(int)$dr['order_id'] . ':' . (int)$dr['dish_id']] = [
                        'rating' => (int)$dr['rating'],
                        'comment' => (string)($dr['comment'] ?? ''),
                    ];
                }
            }
        }

        $rows = [];
        foreach ($orders as $o) {
            $oid = (int)$o['id'];
            $fee = (float)$o['delivery_fee'];
            $svcFee = $hasSvcCol ? (float)($o['service_fee'] ?? 0) : 0.0;
            $drvEarn = (float)($o['driver_earning'] ?? 0) > 0
                ? (float)$o['driver_earning']
                : ShipperLedgerService::calculateDriverEarning($fee);

            $orderItemsHydrated = $itemsByOrder[$oid] ?? [];
            foreach ($orderItemsHydrated as &$itemEntry) {
                $dKey = $oid . ':' . (int)($itemEntry['dishId'] ?? 0);
                $itemEntry['userRating'] = $dishRatingsByOrderDish[$dKey]['rating'] ?? null;
                $itemEntry['userReviewComment'] = $dishRatingsByOrderDish[$dKey]['comment'] ?? null;
            }
            unset($itemEntry);

            $sLat = $o['restaurant_lat'] === null ? null : (float)$o['restaurant_lat'];
            $sLng = $o['restaurant_lng'] === null ? null : (float)$o['restaurant_lng'];
            $cLat = $o['delivery_lat'] === null ? null : (float)$o['delivery_lat'];
            $cLng = $o['delivery_lng'] === null ? null : (float)$o['delivery_lng'];
            $distKm = null;
            if ($hasDistCols && $o['route_distance_km'] !== null && (float)$o['route_distance_km'] > 0) {
                $distKm = round((float)$o['route_distance_km'], 2);
            } elseif ($hasDistCols && $o['estimated_distance_km'] !== null && (float)$o['estimated_distance_km'] > 0) {
                $distKm = round((float)$o['estimated_distance_km'], 2);
            } elseif ($sLat !== null && $sLng !== null && $cLat !== null && $cLng !== null) {
                $airKm = function_exists('foodhubDistanceKm')
                    ? foodhubDistanceKm($sLat, $sLng, $cLat, $cLng)
                    : null;
                if ($airKm !== null) {
                    $distKm = round(max($airKm, $airKm * 1.25), 2);
                }
            }
            $estMins = ($hasDistCols && $o['estimated_minutes'] !== null && (int)$o['estimated_minutes'] > 0)
                ? (int)$o['estimated_minutes']
                : ($distKm !== null ? max(5, (int)ceil(($distKm / 24.0) * 60.0)) : null);

            $orderCodeVal = (string)($o['code'] ?? ('FH' . $oid));
            $handoverCodeVal = ($hasHandoverCols && !empty($o['handover_code']))
                ? (string)$o['handover_code']
                : (in_array(strtolower((string)$o['status']), ['accepted', 'shipping'], true)
                    ? ('BH-' . strtoupper(substr(preg_replace('/[^A-Za-z0-9]/', '', $orderCodeVal) ?: (string)$oid, -4)))
                    : null);
            $snapMerchantPayable = ($needMerchantSnap && isset($o['snap_merchant_payable_vnd']) && $o['snap_merchant_payable_vnd'] !== null)
                ? (int)$o['snap_merchant_payable_vnd']
                : null;

            $rows[] = [
                'id' => (string)$oid,
                'code' => $orderCodeVal,
                'time' => (string)$o['placed_at'],
                'acceptedAt' => $o['accepted_at'] ?? null,
                'readyAt' => $o['ready_at'] ?? null,
                'scheduledFor' => $hasSched ? ($o['scheduled_for'] ?? null) : null,
                'prepMinutes' => ($hasPrepCols && $o['prep_minutes'] !== null) ? (int)$o['prep_minutes'] : null,
                'estimatedReadyAt' => $hasPrepCols ? ($o['estimated_ready_at'] ?? null) : null,
                'handoverCode' => $handoverCodeVal,
                'handoverBagCount' => ($hasHandoverCols && $o['handover_bag_count'] !== null) ? (int)$o['handover_bag_count'] : 1,
                'handoverConfirmedAt' => $hasHandoverCols ? ($o['handover_confirmed_at'] ?? null) : null,
                'proofImageUrl' => $hasProofCols ? ($o['proof_image_url'] ?? null) : null,
                'proofUploadedAt' => $hasProofCols ? ($o['proof_uploaded_at'] ?? null) : null,
                'completedAt' => $o['completed_at'] ?? $o['delivered_at'] ?? null,
                'status' => strtoupper((string)$o['status']),
                'paymentMethod' => strtoupper((string)$o['payment_method']),
                'paymentStatus' => strtoupper((string)$o['payment_status']),
                'refundStatus' => ($hasRefunds && !empty($o['refund_status'])) ? strtoupper((string)$o['refund_status']) : null,
                'isPaid' => $o['payment_status'] === 'paid',
                'totalDishPrice' => (float)$o['subtotal'],
                'shippingFee' => $fee,
                'serviceFee' => $svcFee,
                'driverEarning' => $drvEarn,
                'merchantNetPayableVnd' => $snapMerchantPayable,
                'discountAmount' => (float)($o['discount_amount'] ?? 0),
                'totalPrice' => (float)$o['total_amount'],
                'distanceKm' => $distKm,
                'estimatedMinutes' => $estMins,
                'note' => (string)($o['customer_note'] ?? ''),
                'cancelReason' => $o['cancel_reason'] ?? null,
                'hasReview' => $hasReviews ? !empty($o['review_id']) : false,
                'userId' => (string)$o['customer_uid'],
                'customerName' => (string)$o['receiver_name'],
                'customerPhone' => (string)$o['receiver_phone'],
                'customerAddress' => (string)$o['delivery_address'],
                'customerLat' => $cLat,
                'customerLng' => $cLng,
                'restaurantId' => (string)$o['store_id'],
                'restaurantName' => (string)$o['store_name'],
                'restaurantAddress' => (string)($o['restaurant_address'] ?? ''),
                'restaurantLat' => $sLat,
                'restaurantLng' => $sLng,
                'restaurantCoverImage' => (string)($o['restaurant_cover'] ?? ''),
                'shipperId' => (string)($o['shipper_uid'] ?? ''),
                'driverName' => (string)($o['driver_name'] ?? ''),
                'driverPhone' => (string)($o['driver_phone'] ?? ''),
                'driverVehiclePlate' => $hasPlateCol ? (string)($o['driver_vehicle_plate'] ?? '') : '',
                'items' => $orderItemsHydrated,
            ];
        }

        return $singleOrderId !== null ? ($rows[0] ?? null) : $rows;
    }

    /**
     * Live server-side reorder validation for a past customer order (`POST|GET /orders/{id}/reorder-preview`).
     * Verifies customer ownership, live store operational status, live dish availability/price/pause/hidden,
     * and live option availability/extraPrice so the client never blindly re-adds stale prices or discontinued dishes.
     */
    public static function previewReorder(PDO $pdo, array $actor, int $orderId, ?int $nowTs = null): array {
        $nowTs ??= time();
        $stmt = $pdo->prepare('SELECT id, code, customer_id, store_id, status FROM orders WHERE id = ? LIMIT 1');
        $stmt->execute([$orderId]);
        $order = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$order) {
            throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng cũ.');
        }
        if (($actor['role'] ?? '') !== 'admin' && (int)$order['customer_id'] !== (int)$actor['id']) {
            throw new FoodHubDomainException(403, 'ORDER_OWNERSHIP_REQUIRED', 'Bạn không có quyền đặt lại đơn hàng này.');
        }

        $storeId = (int)$order['store_id'];
        $hasClosedCols = SchemaInspector::hasColumn($pdo, 'stores', 'closed_until');
        $sStmt = $pdo->prepare(
            'SELECT id, name, status, deleted_at, is_open, open_time, close_time, avg_prep_minutes'
            . ($hasClosedCols ? ', closed_until, closure_reason' : '')
            . ' FROM stores WHERE id = ? LIMIT 1'
        );
        $sStmt->execute([$storeId]);
        $store = $sStmt->fetch(PDO::FETCH_ASSOC);
        $storeActive = is_array($store) && ($store['status'] ?? '') === 'active' && ($store['deleted_at'] ?? null) === null;
        $opState = $storeActive
            ? StoreHoursService::computeOperationalStatus($pdo, $store, $nowTs)
            : ['operationalStatus' => 'CLOSED', 'operationalStatusLabel' => 'Quán ngừng hoạt động', 'isAcceptingImmediate' => false];

        $hasItemNote = SchemaInspector::hasColumn($pdo, 'order_items', 'item_note');
        $oiStmt = $pdo->prepare(
            'SELECT id, dish_id, dish_name, unit_price, quantity'
            . ($hasItemNote ? ', item_note' : '')
            . ' FROM order_items WHERE order_id = ? ORDER BY id ASC'
        );
        $oiStmt->execute([$orderId]);
        $orderItems = $oiStmt->fetchAll(PDO::FETCH_ASSOC);

        $optsByOrderItem = [];
        if ($orderItems && SchemaInspector::hasTable($pdo, 'order_item_options')) {
            $oiIds = array_map(static fn($r) => (int)$r['id'], $orderItems);
            $marks = implode(',', array_fill(0, count($oiIds), '?'));
            $oio = $pdo->prepare("SELECT order_item_id, option_id, option_name, extra_price FROM order_item_options WHERE order_item_id IN ($marks) ORDER BY id ASC");
            $oio->execute($oiIds);
            foreach ($oio->fetchAll(PDO::FETCH_ASSOC) as $optRow) {
                $optsByOrderItem[(int)$optRow['order_item_id']][] = $optRow;
            }
        }

        $dishIds = array_values(array_unique(array_filter(array_map(static fn($r) => (int)($r['dish_id'] ?? 0), $orderItems), static fn($v) => $v > 0)));
        $liveDishes = [];
        $liveGroupsByDish = [];
        if ($dishIds) {
            $hasPauseCol = SchemaInspector::hasColumn($pdo, 'dishes', 'paused_until');
            $hasHiddenCol = SchemaInspector::hasColumn($pdo, 'dishes', 'is_hidden');
            $marks = implode(',', array_fill(0, count($dishIds), '?'));
            $dSql = 'SELECT d.id, d.store_id, d.name, d.price, d.image_url, d.is_available, d.deleted_at, mc.name AS category_name'
                . ($hasPauseCol ? ', d.paused_until' : '')
                . ($hasHiddenCol ? ', d.is_hidden' : '')
                . " FROM dishes d LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id WHERE d.id IN ($marks)";
            $dStmt = $pdo->prepare($dSql);
            $dStmt->execute($dishIds);
            foreach ($dStmt->fetchAll(PDO::FETCH_ASSOC) as $dr) {
                $liveDishes[(int)$dr['id']] = $dr;
            }
            $liveGroupsByDish = DishOptionService::getOptionGroupsForDishes($pdo, $dishIds, false);
        }

        $itemsOut = [];
        $unavailableNotices = [];
        $priceChangeNotices = [];
        $validCount = 0;

        foreach ($orderItems as $oi) {
            $oiId = (int)$oi['id'];
            $did = (int)($oi['dish_id'] ?? 0);
            $oldName = (string)$oi['dish_name'];
            $oldUnitPrice = (float)$oi['unit_price'];
            $qty = max(1, (int)$oi['quantity']);
            $note = $hasItemNote ? (string)($oi['item_note'] ?? '') : '';
            $oldOpts = $optsByOrderItem[$oiId] ?? [];

            $liveDish = $did > 0 ? ($liveDishes[$did] ?? null) : null;
            $dishPaused = $liveDish && !empty($liveDish['paused_until']) && strtotime((string)$liveDish['paused_until']) > $nowTs;
            $dishHidden = $liveDish && !empty($liveDish['is_hidden']);
            $dishOk = $liveDish !== null
                && ($liveDish['deleted_at'] ?? null) === null
                && (int)$liveDish['store_id'] === $storeId
                && (bool)$liveDish['is_available']
                && !$dishPaused
                && !$dishHidden;

            if (!$dishOk) {
                $reason = $liveDish === null ? 'Món không còn trong thực đơn' : ($dishPaused ? 'Món đang tạm ngưng bán' : 'Món hiện tạm hết');
                $unavailableNotices[] = $oldName . ' (' . $reason . ')';
                $itemsOut[] = [
                    'dishId' => (string)$did,
                    'name' => $oldName,
                    'imageUrl' => $liveDish ? (string)($liveDish['image_url'] ?? '') : '',
                    'category' => $liveDish ? (string)($liveDish['category_name'] ?? '') : '',
                    'quantity' => $qty,
                    'oldUnitPrice' => $oldUnitPrice,
                    'liveBasePrice' => $liveDish ? (float)$liveDish['price'] : $oldUnitPrice,
                    'liveUnitPrice' => $liveDish ? (float)$liveDish['price'] : $oldUnitPrice,
                    'available' => false,
                    'reason' => $reason,
                    'selectedOptions' => [],
                    'note' => $note,
                    'hasMissingRequiredOptions' => false,
                ];
                continue;
            }

            $liveGroups = $liveGroupsByDish[$did] ?? [];
            $liveOptById = [];
            foreach ($liveGroups as $g) {
                foreach (($g['options'] ?? []) as $o) {
                    $liveOptById[(string)$o['id']] = $o;
                }
            }

            $resolvedOpts = [];
            $missingOptNames = [];
            $liveExtra = 0.0;
            foreach ($oldOpts as $oldOpt) {
                $oidKey = $oldOpt['option_id'] !== null ? (string)$oldOpt['option_id'] : '';
                if ($oidKey !== '' && isset($liveOptById[$oidKey]) && !empty($liveOptById[$oidKey]['available'])) {
                    $lo = $liveOptById[$oidKey];
                    $ep = (float)$lo['extraPrice'];
                    $liveExtra += $ep;
                    $resolvedOpts[] = [
                        'optionId' => $oidKey,
                        'name' => (string)$lo['name'],
                        'extraPrice' => $ep,
                    ];
                } else {
                    $missingOptNames[] = (string)$oldOpt['option_name'];
                }
            }

            $selectedIds = array_column($resolvedOpts, 'optionId');
            $missingRequired = false;
            foreach ($liveGroups as $g) {
                $minSel = (int)($g['minSelect'] ?? 0);
                if ($minSel <= 0) continue;
                $matched = 0;
                foreach (($g['options'] ?? []) as $o) {
                    if (in_array((string)$o['id'], $selectedIds, true)) $matched++;
                }
                if ($matched < $minSel) {
                    $missingRequired = true;
                }
            }

            $liveBase = (float)$liveDish['price'];
            $liveUnit = $liveBase + $liveExtra;
            if (abs($liveUnit - $oldUnitPrice) >= 1.0) {
                $priceChangeNotices[] = $liveDish['name'] . ': '
                    . number_format($oldUnitPrice, 0, ',', '.') . 'đ -> '
                    . number_format($liveUnit, 0, ',', '.') . 'đ';
            }
            $itemReason = null;
            if ($missingOptNames) {
                $itemReason = 'Một số tùy chọn cũ đã hết: ' . implode(', ', $missingOptNames);
                $priceChangeNotices[] = $liveDish['name'] . ' (' . $itemReason . ')';
            }
            if ($missingRequired) {
                $itemReason = 'Món cần chọn lại tùy chọn bắt buộc trước khi đặt.';
                $unavailableNotices[] = $liveDish['name'] . ' (cần chọn lại tùy chọn bắt buộc)';
            } else {
                $validCount++;
            }

            $itemsOut[] = [
                'dishId' => (string)$did,
                'name' => (string)$liveDish['name'],
                'imageUrl' => (string)($liveDish['image_url'] ?? ''),
                'category' => (string)($liveDish['category_name'] ?? ''),
                'quantity' => $qty,
                'oldUnitPrice' => $oldUnitPrice,
                'liveBasePrice' => $liveBase,
                'liveUnitPrice' => $liveUnit,
                'available' => !$missingRequired,
                'reason' => $itemReason,
                'selectedOptions' => $resolvedOpts,
                'note' => $note,
                'hasMissingRequiredOptions' => $missingRequired,
            ];
        }

        return [
            'orderId' => (string)$orderId,
            'orderCode' => (string)($order['code'] ?? ('FH' . $orderId)),
            'restaurantId' => (string)$storeId,
            'restaurantName' => $store ? (string)$store['name'] : 'Cửa hàng đối tác',
            'restaurantOpen' => $storeActive && (bool)$opState['isAcceptingImmediate'],
            'operationalStatus' => $opState['operationalStatus'],
            'operationalStatusLabel' => $opState['operationalStatusLabel'],
            'isAcceptingImmediate' => (bool)$opState['isAcceptingImmediate'],
            'items' => $itemsOut,
            'unavailableItems' => $unavailableNotices,
            'priceChanges' => $priceChangeNotices,
            'canReorder' => $validCount > 0,
        ];
    }
}

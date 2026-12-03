<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';
require_once __DIR__ . '/StoreHoursService.php';
require_once __DIR__ . '/PaymentRefundService.php';
require_once __DIR__ . '/ShipperLedgerService.php';
require_once __DIR__ . '/FinancialEngineService.php';

/**
 * Stage 1 (3.1), Stage 2 (4), and Stage 6 (8.3) Shared Order State Machine & Driver Dispatch Service.
 *
 * Canonical DB statuses (unchanged semantics):
 *   pending_payment -> pending -> processing -> accepted -> shipping -> completed | cancelled
 */
final class OrderLifecycleService {
    public const ALL_STATUSES = [
        'pending_payment',
        'pending',
        'processing',
        'accepted',
        'shipping',
        'completed',
        'cancelled',
    ];

    /**
     * Explicit role-based transition table: role => [fromStatus => [allowedToStatuses...]]
     */
    private const ROLE_TRANSITIONS = [
        'customer' => [
            'pending_payment' => ['cancelled'],
            'pending' => ['cancelled'],
        ],
        'seller' => [
            'pending' => ['processing', 'cancelled'],
            'processing' => ['accepted', 'cancelled'],
        ],
        'driver' => [
            'accepted' => ['shipping'],
            'shipping' => ['completed'],
        ],
        'admin' => [
            'pending_payment' => ['cancelled'],
            'pending' => ['processing', 'cancelled'],
            'processing' => ['accepted', 'cancelled'],
            'accepted' => ['shipping', 'cancelled'],
            'shipping' => ['completed', 'cancelled'],
        ],
    ];

    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    /**
     * Driver atomically accepts an unassigned `accepted` order (`POST /deliveries/{orderId}/accept`).
     * Locks `drivers`, `orders`, and `deliveries` in deterministic order so 2 drivers racing only let 1 win.
     */
    public static function acceptDelivery(
        PDO $pdo,
        array $config,
        array $actor,
        int $orderId,
        ?int $nowTs = null
    ): array {
        if (($actor['role'] ?? '') !== 'driver') {
            throw new FoodHubDomainException(403, 'DRIVER_ONLY', 'Chỉ tài khoản shipper được nhận chuyến giao hàng.');
        }
        if ($orderId <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_ORDER_ID', 'Mã đơn hàng không hợp lệ.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);
        $actorId = (int)$actor['id'];
        $hasSched = SchemaInspector::hasColumn($pdo, 'orders', 'scheduled_for');
        $notifyCustomer = null;

        $pdo->beginTransaction();
        try {
            // 1. Lock driver row (supports Batch Delivery: up to 2 nearby compatible orders!)
            $dStmt = $pdo->prepare('SELECT id, work_status FROM drivers WHERE user_id = ?' . $lock);
            $dStmt->execute([$actorId]);
            $driver = $dStmt->fetch(PDO::FETCH_ASSOC);
            if (!$driver || !in_array((string)$driver['work_status'], ['available', 'busy'], true)) {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'DRIVER_NOT_AVAILABLE',
                    'Hãy bật trạng thái Sẵn sàng nhận chuyến trước khi nhận đơn mới.'
                );
            }
            $driverId = (int)$driver['id'];

            // Inspect driver's existing active deliveries (max 2 batched orders)
            $actStmt = $pdo->prepare(
                "SELECT o.id, o.store_id, o.delivery_lat, o.delivery_lng, s.latitude AS store_lat, s.longitude AS store_lng
                 FROM deliveries de
                 JOIN orders o ON o.id = de.order_id
                 JOIN stores s ON s.id = o.store_id
                 WHERE de.driver_id = ?
                   AND de.status IN ('assigned', 'accepted', 'picked_up')
                   AND o.status IN ('accepted', 'shipping')" . $lock
            );
            $actStmt->execute([$driverId]);
            $existingActive = $actStmt->fetchAll(PDO::FETCH_ASSOC);

            // 2. Lock order + store + delivery row
            $schedCol = $hasSched ? ', o.scheduled_for' : '';
            $oStmt = $pdo->prepare(
                "SELECT o.id, o.code, o.status, o.store_id, o.payment_method, o.payment_status, o.customer_id,
                        o.delivery_lat, o.delivery_lng, s.latitude AS store_lat, s.longitude AS store_lng,
                        s.avg_prep_minutes, de.id AS delivery_id, de.driver_id $schedCol
                 FROM orders o
                 JOIN stores s ON s.id = o.store_id
                 JOIN deliveries de ON de.order_id = o.id
                 WHERE o.id = ?" . $lock
            );
            $oStmt->execute([$orderId]);
            $ord = $oStmt->fetch(PDO::FETCH_ASSOC);

            if (!$ord) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
            }

            // Idempotent replay if the SAME driver already holds this assignment
            if ($ord['driver_id'] !== null && (int)$ord['driver_id'] === $driverId) {
                $pdo->commit();
                return ['ok' => true, 'noop' => true, 'activeBatchCount' => count($existingActive)];
            }

            if (count($existingActive) >= 2) {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'DRIVER_BATCH_LIMIT_REACHED',
                    'Bạn đang giữ tối đa 2 đơn ghép. Hãy hoàn tất ít nhất 1 đơn trước khi nhận thêm.'
                );
            }

            // If driver already has 1 active order, validate nearby route compatibility for Batch Delivery (2.2)
            if (count($existingActive) === 1) {
                $cur = $existingActive[0];
                $sameStore = ((int)$cur['store_id'] === (int)$ord['store_id']);
                $pickupDistKm = self::haversineKm(
                    $cur['store_lat'] !== null ? (float)$cur['store_lat'] : null,
                    $cur['store_lng'] !== null ? (float)$cur['store_lng'] : null,
                    $ord['store_lat'] !== null ? (float)$ord['store_lat'] : null,
                    $ord['store_lng'] !== null ? (float)$ord['store_lng'] : null
                );
                $dropoffDistKm = self::haversineKm(
                    $cur['delivery_lat'] !== null ? (float)$cur['delivery_lat'] : null,
                    $cur['delivery_lng'] !== null ? (float)$cur['delivery_lng'] : null,
                    $ord['delivery_lat'] !== null ? (float)$ord['delivery_lat'] : null,
                    $ord['delivery_lng'] !== null ? (float)$ord['delivery_lng'] : null
                );
                $pickupOk = $sameStore || $pickupDistKm === null || $pickupDistKm <= 2.5;
                $dropoffOk = $dropoffDistKm === null || $dropoffDistKm <= 4.0;
                if (!$pickupOk || !$dropoffOk) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(
                        409,
                        'BATCH_ROUTE_TOO_FAR',
                        'Đơn này cách quá xa tuyến chuyến đang giao (> 2,5 km lấy món hoặc > 4 km điểm giao), không thể ghép đơn.'
                    );
                }
            }

            if ($ord['driver_id'] !== null || $ord['status'] !== 'accepted') {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'ORDER_ALREADY_TAKEN_OR_UNAVAILABLE',
                    'Đơn hàng này vừa được tài xế khác nhận trước đó. Danh sách đơn đang được cập nhật.'
                );
            }

            if ($ord['payment_method'] === 'payos' && $ord['payment_status'] !== 'paid') {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'ONLINE_PAYMENT_UNPAID',
                    'Đơn thanh toán trực tuyến chưa hoàn tất thanh toán nên chưa thể nhận giao.'
                );
            }

            if ($hasSched && !empty($ord['scheduled_for'])) {
                $schedTs = strtotime((string)$ord['scheduled_for']);
                $windowMins = StoreHoursService::dispatchWindowMinutes(
                    $ord['avg_prep_minutes'] !== null ? (int)$ord['avg_prep_minutes'] : 20
                );
                if ($schedTs !== false && $schedTs > ($now + $windowMins * 60)) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(
                        409,
                        'SCHEDULED_ORDER_NOT_DUE',
                        'Đơn hẹn giờ lúc ' . date('H:i d/m/Y', $schedTs) . ' chưa đến khung giờ mở điều phối tài xế.'
                    );
                }
            }

            $updDel = $pdo->prepare(
                "UPDATE deliveries
                 SET driver_id = ?, status = 'assigned', assigned_at = ?, accepted_at = ?, updated_at = ?
                 WHERE order_id = ? AND driver_id IS NULL"
            );
            $updDel->execute([$driverId, $nowStr, $nowStr, $nowStr, $orderId]);
            if ($updDel->rowCount() === 0) {
                $pdo->rollBack();
                throw new FoodHubDomainException(409, 'ORDER_ALREADY_TAKEN', 'Đơn hàng vừa được tài xế khác nhận.');
            }

            $pdo->prepare("UPDATE drivers SET work_status = 'busy', updated_at = ? WHERE id = ?")
                ->execute([$nowStr, $driverId]);

            $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, \'accepted\', ?, ?, ?)')
                ->execute([$orderId, 'Tài xế đã nhận chuyến và đang đến quán lấy món', $actorId, $nowStr]);

            $notifyCustomer = [
                'userId' => (int)$ord['customer_id'],
                'orderId' => $orderId,
                'code' => (string)$ord['code'],
            ];

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if ($notifyCustomer !== null && function_exists('notifyUser')) {
            notifyUser(
                $pdo,
                $config,
                $notifyCustomer['userId'],
                $notifyCustomer['orderId'],
                'order_status',
                'Đã tìm thấy tài xế',
                'Tài xế đã nhận đơn #' . $notifyCustomer['code'] . ' và đang di chuyển tới quán.'
            );
        }

        return ['ok' => true];
    }

    /**
     * Authoritative Order State Machine Transition (`PATCH /orders/{id}`).
     */
    public static function transitionOrder(
        PDO $pdo,
        array $config,
        array $actor,
        int $orderId,
        array $input,
        ?int $nowTs = null
    ): array {
        $targetStatus = strtolower(trim((string)($input['status'] ?? '')));
        // Normalize common Android enum aliases safely without changing DB meanings
        if ($targetStatus === 'delivering') {
            $targetStatus = 'shipping';
        } elseif ($targetStatus === 'delivered') {
            $targetStatus = 'completed';
        }

        if (!in_array($targetStatus, self::ALL_STATUSES, true) || $targetStatus === 'pending_payment') {
            throw new FoodHubDomainException(422, 'INVALID_TARGET_STATUS', 'Trạng thái đơn hàng đích không hợp lệ.');
        }

        $actorId = (int)($actor['id'] ?? 0);
        $role = (string)($actor['role'] ?? 'customer');
        if (!isset(self::ROLE_TRANSITIONS[$role])) {
            throw new FoodHubDomainException(403, 'INVALID_ROLE', 'Vai trò tài khoản không được phép cập nhật trạng thái đơn.');
        }

        $rawReason = trim((string)($input['cancelReason'] ?? $input['reason'] ?? ''));
        $rawNote = trim((string)($input['note'] ?? ''));
        $effectiveReason = $rawReason !== '' ? $rawReason : $rawNote;

        // Mandatory Admin intervention reason (Requirement 3.1)
        if ($role === 'admin' && mb_strlen($effectiveReason) < 3) {
            throw new FoodHubDomainException(
                422,
                'ADMIN_REASON_REQUIRED',
                'Quản trị viên bắt buộc nhập lý do can thiệp (tối thiểu 3 ký tự) để lưu nhật ký kiểm toán.'
            );
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);
        $notifications = [];
        $refundRequestId = null;

        $pdo->beginTransaction();
        try {
            // 1. Lock order + delivery row
            $oStmt = $pdo->prepare(
                'SELECT o.id, o.code, o.customer_id, o.store_id, o.status, o.payment_method, o.payment_status,
                        o.subtotal, o.delivery_fee, o.total_amount,
                        s.name AS store_name, s.avg_prep_minutes, m.owner_user_id AS seller_user_id,
                        de.id AS delivery_id, de.driver_id, de.status AS delivery_status,
                        dr.user_id AS driver_user_id
                 FROM orders o
                 JOIN stores s ON s.id = o.store_id
                 JOIN merchants m ON m.id = s.merchant_id
                 LEFT JOIN deliveries de ON de.order_id = o.id
                 LEFT JOIN drivers dr ON dr.id = de.driver_id
                 WHERE o.id = ?' . $lock
            );
            $oStmt->execute([$orderId]);
            $ord = $oStmt->fetch(PDO::FETCH_ASSOC);

            if (!$ord) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
            }

            $fromStatus = (string)$ord['status'];

            // 2. Verify Ownership BEFORE returning idempotent no-op (so unauthorized users never probe or touch foreign orders!)
            self::assertOwnership($pdo, $actor, $ord);

            // 3. Idempotent repeat handling: same status -> safe 200 no-op, NEVER double-counting trips or money!
            if ($fromStatus === $targetStatus) {
                $pdo->commit();
                return [
                    'ok' => true,
                    'noop' => true,
                    'status' => strtoupper($fromStatus),
                    'paymentStatus' => strtoupper((string)$ord['payment_status']),
                ];
            }

            // 4. Terminal states (`completed` / `cancelled`) cannot transition anywhere!
            if (in_array($fromStatus, ['completed', 'cancelled'], true)) {
                $pdo->rollBack();
                $msg = $fromStatus === 'completed'
                    ? 'Đơn hàng đã hoàn tất nên không thể hủy hoặc chuyển sang trạng thái khác.'
                    : 'Đơn hàng đã hủy nên không thể cập nhật sang trạng thái khác.';
                throw new FoodHubDomainException(409, 'ORDER_ALREADY_FINALIZED', $msg, [
                    'fromStatus' => strtoupper($fromStatus),
                    'toStatus' => strtoupper($targetStatus),
                ]);
            }

            // 5. Enforce Online Payment Gate FIRST (`payos` unpaid can ONLY be cancelled, never processed/shipped/completed!)
            if ($targetStatus !== 'cancelled' && $ord['payment_method'] === 'payos' && $ord['payment_status'] !== 'paid') {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'ONLINE_PAYMENT_UNPAID',
                    'Đơn thanh toán trực tuyến chưa được xác nhận trả tiền nên không thể chuyển sang bước xử lý tiếp theo.'
                );
            }

            // 6. Enforce Role + Step Matrix (no skipping steps!)
            $allowedTargets = self::ROLE_TRANSITIONS[$role][$fromStatus] ?? [];
            if (!in_array($targetStatus, $allowedTargets, true)) {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'INVALID_STATE_TRANSITION',
                    self::explainBlockedTransition($role, $fromStatus, $targetStatus),
                    [
                        'role' => $role,
                        'fromStatus' => strtoupper($fromStatus),
                        'toStatus' => strtoupper($targetStatus),
                    ]
                );
            }

            // 7. Enforce Driver Assignment for `shipping` & `completed`
            $assignedDriverId = $ord['driver_id'] !== null ? (int)$ord['driver_id'] : 0;
            if (in_array($targetStatus, ['shipping', 'completed'], true) && $assignedDriverId <= 0) {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'DRIVER_NOT_ASSIGNED',
                    'Đơn hàng chưa có tài xế nhận chuyến nên không thể chuyển sang trạng thái giao hàng.'
                );
            }

            // Seller cancelling an already-accepted cooking order requires a reason
            if ($role === 'seller' && $targetStatus === 'cancelled' && $fromStatus === 'processing' && mb_strlen($effectiveReason) < 3) {
                $pdo->rollBack();
                throw new FoodHubDomainException(422, 'CANCEL_REASON_REQUIRED', 'Nhà hàng vui lòng nhập lý do hủy đơn đang chế biến.');
            }

            // 8. Apply State-Specific Mutations & Side Effects
            $logPrefix = $role === 'admin' ? '[Admin can thiệp] ' : '';
            $logNote = $logPrefix . ($effectiveReason !== '' ? $effectiveReason : self::defaultStatusNote($targetStatus));

            $computedPrepMinutes = null;
            $computedEstimatedReadyAt = null;
            $computedHandoverCode = null;
            $hasPrepCols = SchemaInspector::hasColumn($pdo, 'orders', 'prep_minutes')
                && SchemaInspector::hasColumn($pdo, 'orders', 'estimated_ready_at');
            $hasHandoverCols = SchemaInspector::hasColumn($pdo, 'orders', 'handover_code');

            if ($targetStatus === 'processing') {
                $defaultPrep = max(5, min(120, (int)($ord['avg_prep_minutes'] ?? 20)));
                $prepMinutes = (isset($input['prepMinutes']) && is_numeric($input['prepMinutes']))
                    ? max(5, min(120, (int)$input['prepMinutes']))
                    : $defaultPrep;
                $estReadyStr = date('Y-m-d H:i:s', $now + ($prepMinutes * 60));
                $computedPrepMinutes = $prepMinutes;
                $computedEstimatedReadyAt = $estReadyStr;

                if ($hasPrepCols) {
                    $pdo->prepare(
                        'UPDATE orders SET status = \'processing\', accepted_at = COALESCE(accepted_at, ?), prep_minutes = ?, estimated_ready_at = ?, updated_at = ? WHERE id = ?'
                    )->execute([$nowStr, $prepMinutes, $estReadyStr, $nowStr, $orderId]);
                } else {
                    $pdo->prepare('UPDATE orders SET status = \'processing\', accepted_at = COALESCE(accepted_at, ?), updated_at = ? WHERE id = ?')
                        ->execute([$nowStr, $nowStr, $orderId]);
                }
                if ($effectiveReason === '') {
                    $logNote = $logPrefix . "Nhà hàng đã nhận đơn (dự kiến chuẩn bị $prepMinutes phút, xong lúc " . date('H:i', $now + ($prepMinutes * 60)) . ')';
                }
                $notifications[] = [
                    'userId' => (int)$ord['customer_id'],
                    'type' => 'order_status',
                    'title' => 'Nhà hàng đã nhận đơn #' . $ord['code'],
                    'body' => 'Quán "' . $ord['store_name'] . '" đang chuẩn bị món (dự kiến xong lúc ' . date('H:i', $now + ($prepMinutes * 60)) . ').',
                ];
            } elseif ($targetStatus === 'accepted') {
                $handoverCode = 'BH-' . strtoupper(substr(preg_replace('/[^A-Za-z0-9]/', '', (string)$ord['code']) ?: (string)$orderId, -4));
                $computedHandoverCode = $handoverCode;
                if ($hasHandoverCols) {
                    $pdo->prepare('UPDATE orders SET status = \'accepted\', ready_at = ?, handover_code = COALESCE(handover_code, ?), updated_at = ? WHERE id = ?')
                        ->execute([$nowStr, $handoverCode, $nowStr, $orderId]);
                } else {
                    $pdo->prepare('UPDATE orders SET status = \'accepted\', ready_at = ?, updated_at = ? WHERE id = ?')
                        ->execute([$nowStr, $nowStr, $orderId]);
                }
                $notifications[] = [
                    'userId' => (int)$ord['customer_id'],
                    'type' => 'order_status',
                    'title' => 'Món ăn đã chuẩn bị xong',
                    'body' => 'Đơn #' . $ord['code'] . ' đã chuẩn bị xong và đang chờ bàn giao cho tài xế.',
                ];
                if ($assignedDriverId <= 0 && SchemaInspector::hasTable($pdo, 'drivers')) {
                    $drvStmt = $pdo->query(
                        "SELECT u.id FROM drivers d
                         JOIN users u ON u.id = d.user_id
                         WHERE d.work_status = 'available' AND u.status = 'active' AND u.deleted_at IS NULL
                         LIMIT 50"
                    );
                    if ($drvStmt) {
                        foreach ($drvStmt->fetchAll(PDO::FETCH_COLUMN) as $drvUid) {
                            $dUid = (int)$drvUid;
                            if ($dUid > 0 && $dUid !== (int)$ord['customer_id']) {
                                $notifications[] = [
                                    'userId' => $dUid,
                                    'type' => 'driver_available_order',
                                    'title' => 'Đơn mới sẵn sàng giao • #' . $ord['code'],
                                    'body' => 'Quán vừa chuẩn bị xong đơn mới. Mở ứng dụng FoodHub để xem lộ trình và nhận chuyến.',
                                ];
                            }
                        }
                    }
                }
            } elseif ($targetStatus === 'shipping') {
                $pdo->prepare('UPDATE orders SET status = \'shipping\', picked_up_at = ?, updated_at = ? WHERE id = ?')
                    ->execute([$nowStr, $nowStr, $orderId]);
                $pdo->prepare("UPDATE deliveries SET status = 'picked_up', picked_up_at = ?, updated_at = ? WHERE order_id = ?")
                    ->execute([$nowStr, $nowStr, $orderId]);
                $notifications[] = [
                    'userId' => (int)$ord['customer_id'],
                    'type' => 'order_status',
                    'title' => 'Tài xế đang giao hàng',
                    'body' => 'Tài xế đã lấy món tại quán và đang trên đường giao đơn #' . $ord['code'] . ' đến bạn.',
                ];
            } elseif ($targetStatus === 'completed') {
                // Verify Delivery OTP if an OTP challenge was issued for this order
                $otpAuditNote = ShipperLedgerService::verifyDeliveryOtpIfRequired(
                    $pdo,
                    $config,
                    $orderId,
                    $actorId,
                    isset($input['otpCode']) ? (string)$input['otpCode'] : null,
                    isset($input['otpOverrideReason']) ? (string)$input['otpOverrideReason'] : null,
                    $now
                );
                if ($otpAuditNote !== null) {
                    $logNote = trim($logNote . ' ' . $otpAuditNote);
                }

                // Update order -> completed (guarded by `status <> 'completed'` so race can never double-complete!)
                $updOrd = $pdo->prepare(
                    "UPDATE orders
                     SET status = 'completed',
                         delivered_at = ?,
                         payment_status = CASE WHEN payment_method = 'cash' THEN 'paid' ELSE payment_status END,
                         updated_at = ?
                     WHERE id = ? AND status <> 'completed'"
                );
                $updOrd->execute([$nowStr, $nowStr, $orderId]);
                if ($updOrd->rowCount() === 0) {
                    $pdo->commit();
                    return ['ok' => true, 'noop' => true, 'status' => 'COMPLETED'];
                }

                $proofUrl = trim((string)($input['proofImageUrl'] ?? ''));
                if ($proofUrl !== '' && (!preg_match('#^https?://#i', $proofUrl) || strlen($proofUrl) > 1024)) {
                    throw new FoodHubDomainException(422, 'INVALID_PROOF_IMAGE', 'URL ảnh bằng chứng giao hàng không hợp lệ.');
                }
                if ($proofUrl !== '' && SchemaInspector::hasColumn($pdo, 'deliveries', 'proof_image_url')) {
                    $pdo->prepare("UPDATE deliveries SET status = 'delivered', delivered_at = ?, proof_image_url = ?, proof_uploaded_at = ?, updated_at = ? WHERE order_id = ?")
                        ->execute([$nowStr, $proofUrl, $nowStr, $nowStr, $orderId]);
                } else {
                    $pdo->prepare("UPDATE deliveries SET status = 'delivered', delivered_at = ?, updated_at = ? WHERE order_id = ?")
                        ->execute([$nowStr, $nowStr, $orderId]);
                }

                if ($ord['payment_method'] === 'cash') {
                    $pdo->prepare("UPDATE payments SET status = 'paid', paid_at = COALESCE(paid_at, ?), updated_at = ? WHERE order_id = ? AND status <> 'paid'")
                        ->execute([$nowStr, $nowStr, $orderId]);
                }

                // Increment completed_trips ONCE & only free driver to available if no other batched order remains active
                $remStmt = $pdo->prepare(
                    "SELECT COUNT(*) FROM deliveries de JOIN orders o ON o.id = de.order_id
                     WHERE de.driver_id = ? AND de.order_id <> ?
                       AND de.status IN ('assigned', 'accepted', 'picked_up')
                       AND o.status IN ('accepted', 'shipping')"
                );
                $remStmt->execute([$assignedDriverId, $orderId]);
                $remainingBatched = (int)$remStmt->fetchColumn();
                $nextWorkStatus = $remainingBatched > 0 ? 'busy' : 'available';
                $pdo->prepare('UPDATE drivers SET completed_trips = completed_trips + 1, work_status = ?, updated_at = ? WHERE id = ?')
                    ->execute([$nextWorkStatus, $nowStr, $assignedDriverId]);

                // Recognize Platform Fee Revenue & Merchant Receivable ONCE from locked snapshot!
                $recognizedSnap = FinancialEngineService::recognizeCompletedOrderOnce(
                    $pdo,
                    $orderId,
                    (string)$ord['code'],
                    $assignedDriverId,
                    $actorId,
                    $now
                );
                $lockedDrvPayable = ($recognizedSnap !== null && isset($recognizedSnap['driver_payable_vnd']))
                    ? (float)$recognizedSnap['driver_payable_vnd']
                    : null;

                // Record Shipper Ledger (Delivery Earning + COD Cash Collected) idempotently using locked driver_payable_vnd
                ShipperLedgerService::recordOrderCompletedOnce(
                    $pdo,
                    $config,
                    $orderId,
                    $assignedDriverId,
                    (string)$ord['code'],
                    (float)$ord['delivery_fee'],
                    (float)$ord['total_amount'],
                    (string)$ord['payment_method'],
                    $actorId,
                    $now,
                    $lockedDrvPayable
                );

                $notifications[] = [
                    'userId' => (int)$ord['customer_id'],
                    'type' => 'order_status',
                    'title' => 'Giao hàng thành công!',
                    'body' => 'Đơn #' . $ord['code'] . ' đã giao hoàn tất. Chúc bạn ngon miệng và đừng quên đánh giá món nhé!',
                ];
            } elseif ($targetStatus === 'cancelled') {
                $cleanCancelReason = mb_substr(
                    $effectiveReason !== '' ? $effectiveReason : self::defaultCancelReason($role),
                    0,
                    500,
                    'UTF-8'
                );

                $updCancel = $pdo->prepare(
                    "UPDATE orders
                     SET status = 'cancelled', cancelled_at = ?, cancel_reason = ?, updated_at = ?
                     WHERE id = ? AND status NOT IN ('completed', 'cancelled')"
                );
                $updCancel->execute([$nowStr, $cleanCancelReason, $nowStr, $orderId]);
                if ($updCancel->rowCount() === 0) {
                    $pdo->commit();
                    return ['ok' => true, 'noop' => true, 'status' => 'CANCELLED'];
                }

                $pdo->prepare("UPDATE deliveries SET status = 'cancelled', updated_at = ? WHERE order_id = ?")
                    ->execute([$nowStr, $orderId]);

                // Free assigned driver if they were holding this order and have no other active delivery
                if ($assignedDriverId > 0) {
                    $otherActive = $pdo->prepare(
                        "SELECT 1 FROM deliveries d
                         JOIN orders o ON o.id = d.order_id
                         WHERE d.driver_id = ? AND d.order_id <> ? AND o.status IN ('accepted', 'shipping')
                         LIMIT 1"
                    );
                    $otherActive->execute([$assignedDriverId, $orderId]);
                    if (!$otherActive->fetchColumn()) {
                        $pdo->prepare("UPDATE drivers SET work_status = 'available', updated_at = ? WHERE id = ? AND work_status = 'busy'")
                            ->execute([$nowStr, $assignedDriverId]);
                    }
                }

                // Void financial obligation snapshot since order was cancelled before completion!
                FinancialEngineService::voidSnapshotOnCancelBeforeCompletion($pdo, $orderId, $now);

                // Restore voucher slot AT MOST ONCE & restore tracked dish stock
                $voucherRestored = PaymentRefundService::restoreOrderVoucherOnce($pdo, $orderId, $fromStatus, $now);
                if ($voucherRestored) {
                    $logNote .= ' [Hoàn lượt voucher]';
                }
                PaymentRefundService::restoreTrackedStockOnCancel($pdo, $orderId, $fromStatus);

                // Stage 2 CRITICAL RULE: Separate Order Cancel vs Payment Cancel vs Refund Request!
                if ($ord['payment_status'] === 'paid') {
                    $pFind = $pdo->prepare("SELECT id, amount FROM payments WHERE order_id = ? AND status = 'paid' ORDER BY id DESC LIMIT 1");
                    $pFind->execute([$orderId]);
                    $paidRow = $pFind->fetch(PDO::FETCH_ASSOC);
                    $triggerSrc = match ($role) {
                        'customer' => 'customer_cancel',
                        'seller' => 'seller_cancel',
                        default => 'admin_cancel',
                    };
                    $refundRequestId = PaymentRefundService::ensureRefundRequest(
                        $pdo,
                        $orderId,
                        $paidRow ? (int)$paidRow['id'] : null,
                        (int)$ord['customer_id'],
                        $actorId,
                        $paidRow ? (float)$paidRow['amount'] : (float)$ord['total_amount'],
                        $cleanCancelReason,
                        $triggerSrc,
                        $now
                    );
                    $logNote .= ' [Mở yêu cầu đối soát hoàn tiền #' . ($refundRequestId ?? 0) . ']';
                } else {
                    // Cancel unpaid payment link/session cleanly
                    $pdo->prepare("UPDATE payments SET status = 'cancelled', updated_at = ? WHERE order_id = ? AND status IN ('pending', 'processing')")
                        ->execute([$nowStr, $orderId]);
                }

                if ((int)$ord['customer_id'] !== $actorId) {
                    $refundHint = $ord['payment_status'] === 'paid'
                        ? ' Hệ thống đã tạo yêu cầu hoàn tiền để bộ phận đối soát xử lý.'
                        : '';
                    $notifications[] = [
                        'userId' => (int)$ord['customer_id'],
                        'type' => 'order_status',
                        'title' => 'Đơn hàng #' . $ord['code'] . ' đã hủy',
                        'body' => 'Lý do: ' . $cleanCancelReason . '.' . $refundHint,
                    ];
                }
                if (!empty($ord['seller_user_id']) && (int)$ord['seller_user_id'] !== $actorId && $fromStatus !== 'pending_payment') {
                    $notifications[] = [
                        'userId' => (int)$ord['seller_user_id'],
                        'type' => 'order_status',
                        'title' => 'Đơn #' . $ord['code'] . ' đã bị hủy',
                        'body' => 'Lý do: ' . $cleanCancelReason,
                    ];
                }
                if (!empty($ord['driver_user_id']) && (int)$ord['driver_user_id'] !== $actorId) {
                    $notifications[] = [
                        'userId' => (int)$ord['driver_user_id'],
                        'type' => 'order_status',
                        'title' => 'Chuyến giao #' . $ord['code'] . ' đã hủy',
                        'body' => 'Đơn hàng đã hủy (' . $cleanCancelReason . '). Trạng thái của bạn đã chuyển lại Sẵn sàng.',
                    ];
                }
            }

            // 9. Write order_status_logs & Admin activity_logs
            $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, ?, ?, ?, ?)')
                ->execute([$orderId, $targetStatus, mb_substr($logNote, 0, 500, 'UTF-8'), $actorId, $nowStr]);

            if ($role === 'admin' && SchemaInspector::hasTable($pdo, 'activity_logs')) {
                $pdo->prepare(
                    'INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, details, created_at)
                     VALUES (?, ?, \'admin_order_intervention\', ?, ?, ?, ?)'
                )->execute([
                    $actorId,
                    (int)$ord['store_id'],
                    'Admin can thiệp đơn #' . $ord['code'] . ': ' . strtoupper($fromStatus) . ' → ' . strtoupper($targetStatus),
                    $effectiveReason,
                    json_encode([
                        'orderId' => $orderId,
                        'orderCode' => $ord['code'],
                        'fromStatus' => $fromStatus,
                        'toStatus' => $targetStatus,
                        'refundRequestId' => $refundRequestId,
                    ], JSON_UNESCAPED_UNICODE),
                    $nowStr,
                ]);
            }

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if (function_exists('notifyUser')) {
            foreach ($notifications as $n) {
                notifyUser($pdo, $config, $n['userId'], $orderId, $n['type'], $n['title'], $n['body']);
            }
        }

        $finalPaymentStatus = ($targetStatus === 'completed' && $ord['payment_method'] === 'cash')
            ? 'PAID'
            : strtoupper((string)$ord['payment_status']);

        return [
            'ok' => true,
            'noop' => false,
            'status' => strtoupper($targetStatus),
            'paymentStatus' => $finalPaymentStatus,
            'prepMinutes' => $computedPrepMinutes,
            'estimatedReadyAt' => $computedEstimatedReadyAt,
            'handoverCode' => $computedHandoverCode,
            'refundRequestId' => $refundRequestId !== null ? (string)$refundRequestId : null,
        ];
    }

    /**
     * Update preparation time while order is in `processing` (`PATCH /orders/{id}/prep-time`).
     * Enforces store order permission, writes audit log, and NEVER changes order fees or totals.
     */
    public static function updateOrderPrepTime(
        PDO $pdo,
        array $config,
        array $actor,
        int $orderId,
        array $input,
        ?int $nowTs = null
    ): array {
        if (!isset($input['prepMinutes']) || !is_numeric($input['prepMinutes'])) {
            throw new FoodHubDomainException(422, 'INVALID_PREP_MINUTES', 'Vui lòng chọn thời gian chuẩn bị hợp lệ (5–120 phút).');
        }
        $prepMinutes = (int)$input['prepMinutes'];
        if ($prepMinutes < 5 || $prepMinutes > 120) {
            throw new FoodHubDomainException(422, 'INVALID_PREP_MINUTES', 'Thời gian chuẩn bị phải nằm trong khoảng 5 đến 120 phút.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);
        $actorId = (int)($actor['id'] ?? 0);
        $reason = mb_substr(trim((string)($input['reason'] ?? '')), 0, 255, 'UTF-8');

        $pdo->beginTransaction();
        try {
            $oStmt = $pdo->prepare(
                'SELECT o.id, o.code, o.customer_id, o.store_id, o.status, o.accepted_at,
                        de.driver_id, dr.user_id AS driver_user_id
                 FROM orders o
                 LEFT JOIN deliveries de ON de.order_id = o.id
                 LEFT JOIN drivers dr ON dr.id = de.driver_id
                 WHERE o.id = ?' . $lock
            );
            $oStmt->execute([$orderId]);
            $ord = $oStmt->fetch(PDO::FETCH_ASSOC);
            if (!$ord) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
            }
            if (($actor['role'] ?? '') !== 'admin' && !StoreHoursService::hasCapability($pdo, $actor, (int)$ord['store_id'], 'canManageOrders')) {
                $pdo->rollBack();
                throw new FoodHubDomainException(403, 'STORE_OWNERSHIP_REQUIRED', 'Bạn không có quyền điều chỉnh thời gian chuẩn bị đơn hàng này.');
            }
            if ((string)$ord['status'] !== 'processing') {
                $pdo->rollBack();
                throw new FoodHubDomainException(409, 'ORDER_NOT_PROCESSING', 'Chỉ điều chỉnh thời gian chuẩn bị khi đơn đang làm.');
            }

            $estTs = $now + ($prepMinutes * 60);
            $estReadyStr = date('Y-m-d H:i:s', $estTs);
            if (SchemaInspector::hasColumn($pdo, 'orders', 'prep_minutes') && SchemaInspector::hasColumn($pdo, 'orders', 'estimated_ready_at')) {
                $pdo->prepare('UPDATE orders SET prep_minutes = ?, estimated_ready_at = ?, updated_at = ? WHERE id = ?')
                    ->execute([$prepMinutes, $estReadyStr, $nowStr, $orderId]);
            }

            $note = "Quán điều chỉnh thời gian chuẩn bị thêm/còn $prepMinutes phút (dự kiến xong lúc " . date('H:i', $estTs) . ')' . ($reason !== '' ? ": $reason" : '');
            $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, \'processing\', ?, ?, ?)')
                ->execute([$orderId, mb_substr($note, 0, 500, 'UTF-8'), $actorId, $nowStr]);

            if (SchemaInspector::hasTable($pdo, 'activity_logs')) {
                $pdo->prepare('INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, created_at) VALUES (?, ?, \'order\', ?, ?, ?)')
                    ->execute([$actorId, (int)$ord['store_id'], 'Đổi giờ chuẩn bị đơn #' . $ord['code'], $note, $nowStr]);
            }

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if (function_exists('notifyUser')) {
            notifyUser(
                $pdo,
                $config,
                (int)$ord['customer_id'],
                $orderId,
                'order_status',
                'Cập nhật thời gian chuẩn bị đơn #' . $ord['code'],
                'Quán dự kiến hoàn tất món lúc ' . date('H:i', $estTs) . '.'
            );
        }

        return [
            'ok' => true,
            'orderId' => (string)$orderId,
            'prepMinutes' => $prepMinutes,
            'estimatedReadyAt' => $estReadyStr,
        ];
    }

    /**
     * Merchant confirms handing over packaged bags to the assigned driver (`POST /orders/{id}/handover`).
     * CRITICAL RULES:
     * - Strictly verifies order ownership & assigned driver.
     * - Uses merchant-driver `handover_code` (NEVER reads or reveals customer `delivery_otps`!).
     * - NEVER marks the order as `completed` (customer delivery remains driver's step).
     */
    public static function confirmMerchantHandover(
        PDO $pdo,
        array $config,
        array $actor,
        int $orderId,
        array $input,
        ?int $nowTs = null
    ): array {
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);
        $actorId = (int)($actor['id'] ?? 0);
        $bagCount = isset($input['bagCount']) && is_numeric($input['bagCount']) ? max(1, min(20, (int)$input['bagCount'])) : 1;
        $checklist = is_array($input['checklist'] ?? null) ? array_values($input['checklist']) : [];
        $submittedCode = strtoupper(trim((string)($input['handoverCode'] ?? '')));

        $hasHandoverCols = SchemaInspector::hasColumn($pdo, 'orders', 'handover_confirmed_at');

        $pdo->beginTransaction();
        try {
            $extraCols = $hasHandoverCols
                ? ', o.handover_code, o.handover_bag_count, o.handover_confirmed_at, o.handover_confirmed_by_user_id'
                : '';
            $oStmt = $pdo->prepare(
                "SELECT o.id, o.code, o.store_id, o.status,
                        de.driver_id, dr.user_id AS driver_user_id, du.name AS driver_name $extraCols
                 FROM orders o
                 LEFT JOIN deliveries de ON de.order_id = o.id
                 LEFT JOIN drivers dr ON dr.id = de.driver_id
                 LEFT JOIN users du ON du.id = dr.user_id
                 WHERE o.id = ?" . $lock
            );
            $oStmt->execute([$orderId]);
            $ord = $oStmt->fetch(PDO::FETCH_ASSOC);
            if (!$ord) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
            }
            if (($actor['role'] ?? '') !== 'admin' && !StoreHoursService::hasCapability($pdo, $actor, (int)$ord['store_id'], 'canManageOrders')) {
                $pdo->rollBack();
                throw new FoodHubDomainException(403, 'STORE_OWNERSHIP_REQUIRED', 'Bạn không có quyền xác nhận bàn giao đơn hàng này.');
            }
            $st = (string)$ord['status'];
            if (!in_array($st, ['accepted', 'shipping'], true)) {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'HANDOVER_INVALID_STATUS',
                    'Chỉ xác nhận bàn giao khi đơn đã sẵn sàng giao hoặc đang bàn giao cho tài xế.'
                );
            }
            if (empty($ord['driver_id'])) {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    409,
                    'DRIVER_NOT_ASSIGNED',
                    'Đơn hàng chưa có tài xế nhận chuyến nên chưa thể xác nhận bàn giao.'
                );
            }

            $expectedCode = $hasHandoverCols && !empty($ord['handover_code'])
                ? strtoupper((string)$ord['handover_code'])
                : ('BH-' . strtoupper(substr(preg_replace('/[^A-Za-z0-9]/', '', (string)$ord['code']) ?: (string)$orderId, -4)));

            if ($submittedCode !== '' && $submittedCode !== $expectedCode) {
                $pdo->rollBack();
                throw new FoodHubDomainException(
                    422,
                    'HANDOVER_CODE_MISMATCH',
                    'Mã bàn giao quán–tài xế không khớp. Vui lòng đối chiếu lại mã ' . $expectedCode . '.'
                );
            }

            // Idempotent if already confirmed
            if ($hasHandoverCols && !empty($ord['handover_confirmed_at'])) {
                $pdo->commit();
                return [
                    'ok' => true,
                    'noop' => true,
                    'orderId' => (string)$orderId,
                    'status' => strtoupper($st),
                    'handoverCode' => $expectedCode,
                    'handoverBagCount' => (int)($ord['handover_bag_count'] ?? 1),
                    'handoverConfirmedAt' => (string)$ord['handover_confirmed_at'],
                    'driverName' => (string)($ord['driver_name'] ?? ''),
                ];
            }

            if ($hasHandoverCols) {
                $pdo->prepare(
                    'UPDATE orders
                     SET handover_code = ?, handover_bag_count = ?, handover_confirmed_at = ?,
                         handover_confirmed_by_user_id = ?, handover_checklist_json = ?, updated_at = ?
                     WHERE id = ?'
                )->execute([
                    $expectedCode,
                    $bagCount,
                    $nowStr,
                    $actorId,
                    $checklist ? json_encode($checklist, JSON_UNESCAPED_UNICODE) : null,
                    $nowStr,
                    $orderId,
                ]);
            }

            $driverName = trim((string)($ord['driver_name'] ?? 'Tài xế'));
            $note = "Quán đã xác nhận bàn giao $bagCount túi cho tài xế $driverName (Mã bàn giao $expectedCode)";
            $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, ?, ?, ?, ?)')
                ->execute([$orderId, $st, mb_substr($note, 0, 500, 'UTF-8'), $actorId, $nowStr]);

            if (SchemaInspector::hasTable($pdo, 'activity_logs')) {
                $pdo->prepare('INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, created_at) VALUES (?, ?, \'order\', ?, ?, ?)')
                    ->execute([$actorId, (int)$ord['store_id'], 'Bàn giao đơn #' . $ord['code'], $note, $nowStr]);
            }

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        return [
            'ok' => true,
            'noop' => false,
            'orderId' => (string)$orderId,
            'status' => strtoupper($st),
            'handoverCode' => $expectedCode,
            'handoverBagCount' => $bagCount,
            'handoverConfirmedAt' => $nowStr,
            'driverName' => (string)($ord['driver_name'] ?? ''),
        ];
    }

    private static function assertOwnership(PDO $pdo, array $actor, array $ord): void {
        $role = (string)($actor['role'] ?? '');
        $actorId = (int)($actor['id'] ?? 0);

        if ($role === 'admin') {
            return;
        }
        if ($role === 'customer') {
            if ((int)$ord['customer_id'] !== $actorId) {
                throw new FoodHubDomainException(403, 'ORDER_OWNERSHIP_REQUIRED', 'Bạn chỉ có thể thao tác trên đơn hàng của chính mình.');
            }
            return;
        }
        if ($role === 'seller') {
            if (!StoreHoursService::hasCapability($pdo, $actor, (int)$ord['store_id'], 'canManageOrders')) {
                throw new FoodHubDomainException(403, 'STORE_OWNERSHIP_REQUIRED', 'Nhà hàng không có quyền cập nhật đơn hàng của cửa hàng này.');
            }
            return;
        }
        if ($role === 'driver') {
            if (empty($ord['driver_user_id']) || (int)$ord['driver_user_id'] !== $actorId) {
                throw new FoodHubDomainException(403, 'DRIVER_OWNERSHIP_REQUIRED', 'Bạn không phải là tài xế đang phụ trách đơn hàng này.');
            }
            return;
        }

        throw new FoodHubDomainException(403, 'FORBIDDEN', 'Không có quyền cập nhật đơn hàng.');
    }

    private static function explainBlockedTransition(string $role, string $from, string $to): string {
        if ($role === 'customer' && $to === 'cancelled') {
            return 'Quán đã bắt đầu chế biến hoặc tài xế đang giao hàng nên bạn không thể tự hủy đơn lúc này. Vui lòng gửi khiếu nại/hỗ trợ nếu cần trợ giúp.';
        }
        if ($role === 'customer') {
            return 'Khách hàng chỉ được phép hủy đơn khi quán chưa bắt đầu chế biến.';
        }
        if ($role === 'seller') {
            if ($from === 'pending_payment') {
                return 'Đơn thanh toán trực tuyến chưa trả tiền nên cửa hàng chưa thể nhận chế biến.';
            }
            return 'Nhà hàng cần chuyển trạng thái tuần tự: Chờ xác nhận → Đang chế biến → Sẵn sàng giao (hoặc Từ chối/Hủy).';
        }
        if ($role === 'driver') {
            return 'Tài xế cần chuyển trạng thái tuần tự: Nhận món tại quán (SHIPPING) → Giao hàng hoàn tất (COMPLETED).';
        }
        return 'Không thể chuyển trạng thái đơn hàng từ ' . strtoupper($from) . ' sang ' . strtoupper($to) . '.';
    }

    private static function defaultStatusNote(string $to): string {
        return match ($to) {
            'processing' => 'Nhà hàng tiếp nhận và bắt đầu chế biến',
            'accepted' => 'Nhà hàng đã chuẩn bị xong món, sẵn sàng bàn giao tài xế',
            'shipping' => 'Tài xế đã lấy món tại quán và bắt đầu giao',
            'completed' => 'Tài xế đã giao hàng hoàn tất cho khách',
            'cancelled' => 'Đơn hàng đã hủy',
            default => 'Cập nhật trạng thái đơn hàng',
        };
    }

    /**
     * Attach or update Proof of Delivery photo (`POST /deliveries/{orderId}/proof`).
     * Only the assigned driver or admin can attach proof on SHIPPING / COMPLETED orders.
     */
    public static function attachDeliveryProof(PDO $pdo, array $actor, int $orderId, array $input): array {
        $proofUrl = trim((string)($input['proofImageUrl'] ?? ''));
        if ($proofUrl === '' || !preg_match('#^https?://#i', $proofUrl) || strlen($proofUrl) > 1024) {
            throw new FoodHubDomainException(422, 'INVALID_PROOF_IMAGE', 'Vui lòng cung cấp URL ảnh bằng chứng giao hàng hợp lệ.');
        }
        if (!SchemaInspector::hasColumn($pdo, 'deliveries', 'proof_image_url')) {
            throw new FoodHubDomainException(503, 'POD_MIGRATION_REQUIRED', 'Hệ thống chưa bật cột ảnh bằng chứng giao hàng.');
        }

        $role = (string)($actor['role'] ?? '');
        $actorId = (int)($actor['id'] ?? 0);
        $stmt = $pdo->prepare(
            'SELECT o.id, o.status, dr.user_id AS driver_user_id
             FROM orders o
             JOIN deliveries de ON de.order_id = o.id
             LEFT JOIN drivers dr ON dr.id = de.driver_id
             WHERE o.id = ? LIMIT 1'
        );
        $stmt->execute([$orderId]);
        $row = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$row) {
            throw new FoodHubDomainException(404, 'DELIVERY_NOT_FOUND', 'Không tìm thấy chuyến giao hàng.');
        }
        $isAssignedDriver = ($role === 'driver' && (int)($row['driver_user_id'] ?? 0) === $actorId);
        if ($role !== 'admin' && !$isAssignedDriver) {
            throw new FoodHubDomainException(403, 'DRIVER_OWNERSHIP_REQUIRED', 'Chỉ tài xế phụ trách đơn hàng này mới được gửi ảnh giao hàng.');
        }
        if (!in_array(strtolower((string)$row['status']), ['shipping', 'completed'], true)) {
            throw new FoodHubDomainException(409, 'INVALID_ORDER_STATE', 'Chỉ có thể đính kèm ảnh khi đơn đang giao hoặc đã giao xong.');
        }

        $nowStr = date('Y-m-d H:i:s');
        $pdo->prepare('UPDATE deliveries SET proof_image_url = ?, proof_uploaded_at = ?, updated_at = ? WHERE order_id = ?')
            ->execute([$proofUrl, $nowStr, $nowStr, $orderId]);
        return ['ok' => true, 'orderId' => (string)$orderId, 'proofImageUrl' => $proofUrl, 'proofUploadedAt' => $nowStr];
    }

    private static function haversineKm(?float $lat1, ?float $lng1, ?float $lat2, ?float $lng2): ?float {
        if ($lat1 === null || $lng1 === null || $lat2 === null || $lng2 === null) return null;
        if ((abs($lat1) < 0.0001 && abs($lng1) < 0.0001) || (abs($lat2) < 0.0001 && abs($lng2) < 0.0001)) return null;
        $r = 6371.0;
        $dLat = deg2rad($lat2 - $lat1);
        $dLng = deg2rad($lng2 - $lng1);
        $a = sin($dLat / 2) ** 2 + cos(deg2rad($lat1)) * cos(deg2rad($lat2)) * sin($dLng / 2) ** 2;
        return 2 * $r * atan2(sqrt($a), sqrt(max(0.0, 1.0 - $a)));
    }

    private static function defaultCancelReason(string $role): string {
        return match ($role) {
            'customer' => 'Khách hàng chủ động hủy đơn',
            'seller' => 'Nhà hàng từ chối/hủy đơn',
            'admin' => 'Quản trị viên hủy đơn',
            default => 'Đơn hàng đã hủy',
        };
    }
}

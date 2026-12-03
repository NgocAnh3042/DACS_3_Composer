<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';

/**
 * Stage 2 Service: Payment Lifecycle, Hardened PayOS Link & Webhook Handling,
 * Single-Restore Voucher Accounting, and Auditable Manual Refund Requests.
 */
final class PaymentRefundService {
    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    /**
     * Restore a voucher's used_count AT MOST ONCE when an uncompleted order is cancelled.
     * Completed orders NEVER restore vouchers.
     */
    public static function restoreOrderVoucherOnce(PDO $pdo, int $orderId, string $previousOrderStatus, ?int $nowTs = null): bool {
        if ($previousOrderStatus === 'completed' || !SchemaInspector::hasTable($pdo, 'order_vouchers')) {
            return false;
        }
        $lock = self::forUpdate($pdo);
        $hasVoucherState = SchemaInspector::hasColumn($pdo, 'order_vouchers', 'voucher_state');
        $hasRestoredAt = SchemaInspector::hasColumn($pdo, 'order_vouchers', 'restored_at');

        $sql = 'SELECT order_id, voucher_id' . ($hasVoucherState ? ', voucher_state' : '') . ' FROM order_vouchers WHERE order_id = ?' . $lock;
        $stmt = $pdo->prepare($sql);
        $stmt->execute([$orderId]);
        $ov = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$ov) {
            return false;
        }

        if ($hasVoucherState && ($ov['voucher_state'] ?? 'applied') === 'restored') {
            return false;
        }

        $voucherId = (int)$ov['voucher_id'];
        if ($hasVoucherState) {
            $updSql = "UPDATE order_vouchers SET voucher_state = 'restored'"
                . ($hasRestoredAt ? ', restored_at = ?' : '')
                . " WHERE order_id = ? AND voucher_id = ? AND voucher_state = 'applied'";
            $params = $hasRestoredAt ? [self::nowStr($nowTs), $orderId, $voucherId] : [$orderId, $voucherId];
            $upd = $pdo->prepare($updSql);
            $upd->execute($params);
            if ($upd->rowCount() === 0) {
                return false;
            }
        } else {
            // Fallback guard via order_status_logs if migration column hasn't been applied on an isolated test DB
            $chk = $pdo->prepare("SELECT 1 FROM order_status_logs WHERE order_id = ? AND note LIKE '%[Hoàn lượt voucher]%' LIMIT 1");
            $chk->execute([$orderId]);
            if ($chk->fetchColumn()) {
                return false;
            }
        }

        $vLock = $pdo->prepare('SELECT id, used_count FROM vouchers WHERE id = ?' . $lock);
        $vLock->execute([$voucherId]);
        if ($vLock->fetch(PDO::FETCH_ASSOC)) {
            $pdo->prepare('UPDATE vouchers SET used_count = CASE WHEN used_count > 0 THEN used_count - 1 ELSE 0 END WHERE id = ?')
                ->execute([$voucherId]);
        }

        if (function_exists('foodhubInvalidateJsonCache')) {
            foodhubInvalidateJsonCache('catalog-vouchers.json');
        }
        return true;
    }

    /**
     * Restore tracked dish stock once when an order is cancelled before pickup/shipping.
     */
    public static function restoreTrackedStockOnCancel(PDO $pdo, int $orderId, string $previousOrderStatus): void {
        if (!in_array($previousOrderStatus, ['pending_payment', 'pending', 'processing'], true)) {
            return;
        }
        if (!SchemaInspector::hasColumn($pdo, 'dishes', 'stock_quantity')) {
            return;
        }
        $lock = self::forUpdate($pdo);
        $itemsStmt = $pdo->prepare('SELECT dish_id, quantity FROM order_items WHERE order_id = ? AND dish_id IS NOT NULL');
        $itemsStmt->execute([$orderId]);
        $rows = $itemsStmt->fetchAll(PDO::FETCH_ASSOC);
        foreach ($rows as $r) {
            $dishId = (int)$r['dish_id'];
            $qty = max(0, (int)$r['quantity']);
            if ($dishId <= 0 || $qty <= 0) continue;
            $dLock = $pdo->prepare('SELECT id, stock_quantity FROM dishes WHERE id = ?' . $lock);
            $dLock->execute([$dishId]);
            $dRow = $dLock->fetch(PDO::FETCH_ASSOC);
            if ($dRow && $dRow['stock_quantity'] !== null) {
                $pdo->prepare('UPDATE dishes SET stock_quantity = stock_quantity + ? WHERE id = ? AND stock_quantity IS NOT NULL')
                    ->execute([$qty, $dishId]);
            }
        }
    }

    /**
     * Create (or idempotently reuse) a structured refund request WITHOUT falsely marking the order/payment as refunded.
     */
    public static function ensureRefundRequest(
        PDO $pdo,
        int $orderId,
        ?int $paymentId,
        int $customerId,
        ?int $requestedByUserId,
        float $amount,
        string $reason,
        string $triggerSource,
        ?int $nowTs = null
    ): ?int {
        if (!SchemaInspector::hasTable($pdo, 'refund_requests')) {
            return null;
        }
        $nowStr = self::nowStr($nowTs);
        $lock = self::forUpdate($pdo);

        $find = $pdo->prepare('SELECT id, status FROM refund_requests WHERE order_id = ? ORDER BY id DESC LIMIT 1' . $lock);
        $find->execute([$orderId]);
        $existing = $find->fetch(PDO::FETCH_ASSOC);
        if ($existing) {
            return (int)$existing['id'];
        }

        $cleanReason = mb_substr(trim($reason) !== '' ? trim($reason) : 'Đơn đã thanh toán bị hủy — chờ đối soát hoàn tiền', 0, 500, 'UTF-8');
        $allowedSources = ['customer_cancel', 'seller_cancel', 'admin_cancel', 'late_webhook_after_cancel', 'manual_admin', 'customer_request'];
        $src = in_array($triggerSource, $allowedSources, true) ? $triggerSource : 'manual_admin';

        $ins = $pdo->prepare(
            'INSERT INTO refund_requests
             (order_id, payment_id, customer_id, requested_by_user_id, amount, reason, trigger_source, status, created_at, updated_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, \'pending_review\', ?, ?)'
        );
        $ins->execute([
            $orderId,
            $paymentId,
            $customerId,
            $requestedByUserId,
            round(max(0.0, $amount), 2),
            $cleanReason,
            $src,
            $nowStr,
            $nowStr,
        ]);
        $reqId = (int)$pdo->lastInsertId();

        if (SchemaInspector::hasTable($pdo, 'refund_request_logs')) {
            $pdo->prepare(
                'INSERT INTO refund_request_logs (refund_request_id, actor_user_id, from_status, to_status, note, created_at)
                 VALUES (?, ?, NULL, \'pending_review\', ?, ?)'
            )->execute([$reqId, $requestedByUserId, '[' . $src . '] ' . $cleanReason, $nowStr]);
        }

        return $reqId;
    }

    /**
     * Create or reuse an active PayOS checkout link safely when customer opens/re-opens PaymentScreen.
     */
    public static function createOrReusePayosLink(
        PDO $pdo,
        array $config,
        array $actor,
        int $orderId,
        bool $forceNew = false,
        ?callable $payosTransport = null,
        ?int $nowTs = null
    ): array {
        if ($orderId <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_ORDER_ID', 'Mã đơn hàng không hợp lệ.');
        }
        $checksum = trim((string)($config['payos']['checksum_key'] ?? ''));
        if ($checksum === '') {
            throw new FoodHubDomainException(503, 'PAYOS_UNCONFIGURED', 'PayOS Checksum Key chưa được cấu hình.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $q = $pdo->prepare(
            'SELECT p.id, p.amount, p.status, p.payment_link_id, p.checkout_url, p.updated_at,
                    o.total_amount, o.status AS order_status, o.payment_status, o.customer_id, o.payment_method
             FROM payments p
             JOIN orders o ON o.id = p.order_id
             WHERE p.order_id = ?
             ORDER BY p.id DESC
             LIMIT 1'
        );
        $q->execute([$orderId]);
        $payment = $q->fetch(PDO::FETCH_ASSOC);
        if (!$payment || (int)$payment['customer_id'] !== (int)$actor['id'] || $payment['payment_method'] !== 'payos') {
            throw new FoodHubDomainException(404, 'PAYMENT_ORDER_NOT_FOUND', 'Không tìm thấy đơn thanh toán trực tuyến PayOS của bạn.');
        }

        if ($payment['order_status'] === 'cancelled' || $payment['status'] === 'cancelled') {
            throw new FoodHubDomainException(409, 'ORDER_CANCELLED', 'Đơn hàng đã hủy nên không thể tạo liên kết thanh toán.');
        }
        if ($payment['status'] === 'paid' || $payment['payment_status'] === 'paid') {
            throw new FoodHubDomainException(409, 'ORDER_ALREADY_PAID', 'Đơn hàng này đã được xác nhận thanh toán.');
        }
        if ($payment['status'] === 'refunded' || $payment['payment_status'] === 'refunded') {
            throw new FoodHubDomainException(409, 'ORDER_REFUNDED', 'Đơn hàng này đã hoàn tiền.');
        }
        if (abs((float)$payment['amount'] - (float)$payment['total_amount']) > 0.01) {
            throw new FoodHubDomainException(409, 'PAYMENT_AMOUNT_MISMATCH', 'Số tiền phiên thanh toán không khớp tổng đơn hàng.');
        }

        // Reuse active PayOS link if customer navigated away from QR and came back within 25 minutes
        $linkAgeSeconds = !empty($payment['updated_at']) ? ($now - (int)strtotime((string)$payment['updated_at'])) : 999999;
        if (!$forceNew
            && $payment['status'] === 'processing'
            && !empty($payment['checkout_url'])
            && !empty($payment['payment_link_id'])
            && $linkAgeSeconds < (25 * 60)
        ) {
            return [
                'checkoutUrl' => (string)$payment['checkout_url'],
                'paymentLinkId' => (string)$payment['payment_link_id'],
                'qrCode' => '',
                'reused' => true,
            ];
        }

        $amount = (int)round((float)$payment['amount']);
        $orderCode = random_int(100000000, 2147483647);
        $description = 'FH' . (string)$orderId;
        $returnUrl = 'dacs3://payment_callback?orderId=' . $orderId . '&status=PAID';
        $cancelUrl = 'dacs3://payment_callback?orderId=' . $orderId . '&status=CANCELLED';
        $signed = "amount=$amount&cancelUrl=$cancelUrl&description=$description&orderCode=$orderCode&returnUrl=$returnUrl";
        $signature = hash_hmac('sha256', $signed, $checksum);
        $payload = [
            'orderCode' => $orderCode,
            'amount' => $amount,
            'description' => $description,
            'cancelUrl' => $cancelUrl,
            'returnUrl' => $returnUrl,
            'signature' => $signature,
        ];

        $response = $payosTransport !== null
            ? $payosTransport('/v2/payment-requests', 'POST', $payload)
            : payosRequest($config, '/v2/payment-requests', 'POST', $payload);

        $result = $response['data'] ?? null;
        if (($response['code'] ?? '') !== '00' || !is_array($result) || empty($result['checkoutUrl']) || empty($result['paymentLinkId'])) {
            error_log('PayOS create-link rejected: ' . ($response['desc'] ?? 'unknown'));
            throw new FoodHubDomainException(502, 'PAYOS_CREATE_LINK_FAILED', 'PayOS tạm thời chưa tạo được liên kết thanh toán. Vui lòng thử lại.');
        }

        $pdo->beginTransaction();
        try {
            $lockOrder = $pdo->prepare('SELECT status, payment_status FROM orders WHERE id = ?' . $lock);
            $lockOrder->execute([$orderId]);
            $ordNow = $lockOrder->fetch(PDO::FETCH_ASSOC);
            if (!$ordNow || $ordNow['status'] === 'cancelled') {
                $pdo->rollBack();
                throw new FoodHubDomainException(409, 'ORDER_CANCELLED', 'Đơn hàng vừa bị hủy trước khi lưu liên kết thanh toán.');
            }
            if ($ordNow['payment_status'] === 'paid') {
                $pdo->rollBack();
                throw new FoodHubDomainException(409, 'ORDER_ALREADY_PAID', 'Đơn hàng vừa được xác nhận thanh toán.');
            }
            $pdo->prepare(
                "UPDATE payments SET payos_order_code = ?, payment_link_id = ?, checkout_url = ?, status = 'processing', updated_at = ?
                 WHERE id = ? AND status NOT IN ('paid', 'refunded')"
            )->execute([$orderCode, $result['paymentLinkId'], $result['checkoutUrl'], $nowStr, $payment['id']]);
            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        return [
            'checkoutUrl' => (string)$result['checkoutUrl'],
            'paymentLinkId' => (string)$result['paymentLinkId'],
            'qrCode' => (string)($result['qrCode'] ?? ''),
            'reused' => false,
        ];
    }

    /**
     * Verify PayOS HMAC signature using constant-time comparison.
     */
    public static function verifyPayosWebhookSignature(array $payload, string $checksumKey): bool {
        if (!is_array($payload['data'] ?? null) || !is_string($payload['signature'] ?? null) || $checksumKey === '') {
            return false;
        }
        $data = $payload['data'];
        ksort($data, SORT_STRING);
        $pairs = [];
        foreach ($data as $key => $value) {
            if ($value === null || $value === 'null' || $value === 'undefined') {
                $value = '';
            } elseif (is_bool($value)) {
                $value = $value ? 'true' : 'false';
            } elseif (is_array($value)) {
                $value = json_encode($value, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
            }
            $pairs[] = $key . '=' . $value;
        }
        $expected = hash_hmac('sha256', implode('&', $pairs), $checksumKey);
        return hash_equals($expected, $payload['signature']);
    }

    /**
     * Process PayOS webhook safely under row locks:
     * - Verifies HMAC signature & exact order/payment amount.
     * - Deduplicates repeated webhooks via `payment_webhook_events` + `payments.status`.
     * - NEVER re-opens an already-cancelled order: instead records payment & creates a reconciliation refund request!
     */
    public static function handlePayosWebhook(PDO $pdo, array $config, array $payload, ?int $nowTs = null): array {
        $checksum = trim((string)($config['payos']['checksum_key'] ?? ''));
        if ($checksum === '') {
            throw new FoodHubDomainException(503, 'PAYOS_UNCONFIGURED', 'PayOS checksum key chưa được cấu hình.');
        }
        if (!is_array($payload['data'] ?? null) || !is_string($payload['signature'] ?? null)) {
            throw new FoodHubDomainException(400, 'INVALID_WEBHOOK_PAYLOAD', 'PayOS webhook payload không hợp lệ.');
        }
        if (!self::verifyPayosWebhookSignature($payload, $checksum)) {
            throw new FoodHubDomainException(401, 'INVALID_WEBHOOK_SIGNATURE', 'PayOS signature không hợp lệ.');
        }

        $data = $payload['data'];
        if (($payload['success'] ?? false) !== true || ($data['code'] ?? '') !== '00') {
            return ['ok' => true, 'ignored' => true];
        }

        $linkId = trim((string)($data['paymentLinkId'] ?? ''));
        $payosOrderCode = isset($data['orderCode']) && is_numeric($data['orderCode']) ? (int)$data['orderCode'] : null;
        $amount = (float)($data['amount'] ?? 0);
        $reference = trim((string)($data['reference'] ?? ''));

        if ($linkId === '' && $payosOrderCode === null) {
            throw new FoodHubDomainException(422, 'MISSING_PAYMENT_IDENTIFIER', 'Webhook thiếu paymentLinkId hoặc orderCode.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);
        $payloadHash = hash('sha256', json_encode($payload, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES));
        $eventId = $reference !== '' ? ('payos-ref-' . $reference) : ('payos-' . ($linkId !== '' ? $linkId : (string)$payosOrderCode) . '-' . $payloadHash);

        // Locate target payment first
        if ($linkId !== '') {
            $find = $pdo->prepare("SELECT id, order_id FROM payments WHERE payment_link_id = ? AND provider = 'payos' LIMIT 1");
            $find->execute([$linkId]);
        } else {
            $find = $pdo->prepare("SELECT id, order_id FROM payments WHERE payos_order_code = ? AND provider = 'payos' LIMIT 1");
            $find->execute([$payosOrderCode]);
        }
        $target = $find->fetch(PDO::FETCH_ASSOC);
        if (!$target) {
            return ['ok' => true, 'ignored' => true, 'reason' => 'unknown_payment_link'];
        }

        $orderId = (int)$target['order_id'];
        $paymentId = (int)$target['id'];
        $notifyQueue = [];

        $pdo->beginTransaction();
        try {
            // Lock order first, then payment (matches OrderLifecycleService lock order to prevent deadlocks!)
            $oStmt = $pdo->prepare(
                'SELECT o.id, o.code, o.status, o.payment_status, o.total_amount, o.customer_id, o.store_id, m.owner_user_id
                 FROM orders o
                 JOIN stores s ON s.id = o.store_id
                 JOIN merchants m ON m.id = s.merchant_id
                 WHERE o.id = ?' . $lock
            );
            $oStmt->execute([$orderId]);
            $order = $oStmt->fetch(PDO::FETCH_ASSOC);

            $pStmt = $pdo->prepare('SELECT id, amount, status, gateway_txn_id FROM payments WHERE id = ?' . $lock);
            $pStmt->execute([$paymentId]);
            $payment = $pStmt->fetch(PDO::FETCH_ASSOC);

            if (!$order || !$payment) {
                $pdo->rollBack();
                return ['ok' => true, 'ignored' => true];
            }

            // Check duplicate webhook event first
            $evCheck = $pdo->prepare('SELECT id, process_status FROM payment_webhook_events WHERE provider_event_id = ? LIMIT 1');
            $evCheck->execute([$eventId]);
            $existingEv = $evCheck->fetch(PDO::FETCH_ASSOC);
            if ($existingEv && $existingEv['process_status'] === 'processed') {
                $pdo->commit();
                return ['ok' => true, 'duplicate' => true];
            }

            // Strict amount verification against BOTH payment and order!
            if (abs((float)$payment['amount'] - $amount) > 0.01 || abs((float)$order['total_amount'] - $amount) > 0.01) {
                if (!$existingEv) {
                    $pdo->prepare(
                        'INSERT INTO payment_webhook_events (payment_id, provider_event_id, payload_hash, event_type, received_at, processed_at, process_status)
                         VALUES (?, ?, ?, \'payment.amount_mismatch\', ?, ?, \'failed\')'
                    )->execute([$paymentId, $eventId, $payloadHash, $nowStr, $nowStr]);
                }
                if (SchemaInspector::hasTable($pdo, 'activity_logs')) {
                    $pdo->prepare(
                        'INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, details)
                         VALUES (NULL, ?, \'payment_reconciliation\', \'Lệch số tiền webhook PayOS\', ?, ?)'
                    )->execute([
                        (int)$order['store_id'],
                        'Đơn #' . $order['code'] . ' nhận webhook số tiền ' . $amount . ' khác ' . $order['total_amount'],
                        json_encode(['orderId' => $orderId, 'paymentId' => $paymentId, 'webhookAmount' => $amount, 'expectedAmount' => (float)$order['total_amount']], JSON_UNESCAPED_UNICODE),
                    ]);
                }
                $pdo->commit();
                throw new FoodHubDomainException(422, 'WEBHOOK_AMOUNT_MISMATCH', 'Số tiền webhook không khớp đơn hàng.');
            }

            // Already paid/refunded -> idempotent no-op
            if (in_array($payment['status'], ['paid', 'refunded'], true)) {
                if (!$existingEv) {
                    $pdo->prepare(
                        'INSERT INTO payment_webhook_events (payment_id, provider_event_id, payload_hash, event_type, received_at, processed_at, process_status)
                         VALUES (?, ?, ?, \'payment.duplicate\', ?, ?, \'ignored\')'
                    )->execute([$paymentId, $eventId, $payloadHash, $nowStr, $nowStr]);
                }
                $pdo->commit();
                return ['ok' => true, 'duplicate' => true];
            }

            $isLateAfterCancel = ($order['status'] === 'cancelled');
            $eventType = $isLateAfterCancel ? 'payment.late_after_cancel' : 'payment.succeeded';

            if (!$existingEv) {
                $pdo->prepare(
                    'INSERT INTO payment_webhook_events (payment_id, provider_event_id, payload_hash, event_type, received_at, processed_at, process_status)
                     VALUES (?, ?, ?, ?, ?, ?, \'processed\')'
                )->execute([$paymentId, $eventId, $payloadHash, $eventType, $nowStr, $nowStr]);
            } else {
                $pdo->prepare("UPDATE payment_webhook_events SET process_status = 'processed', processed_at = ? WHERE id = ?")
                    ->execute([$nowStr, $existingEv['id']]);
            }

            $pdo->prepare("UPDATE payments SET status = 'paid', gateway_txn_id = ?, paid_at = ?, updated_at = ? WHERE id = ?")
                ->execute([$reference !== '' ? $reference : null, $nowStr, $nowStr, $paymentId]);

            // Record actual online cash collection in Platform Financial Ledger (does NOT mark order completed!)
            require_once __DIR__ . '/FinancialEngineService.php';
            FinancialEngineService::recordOnlineCashCollectedOnce(
                $pdo,
                $orderId,
                (int)$order['store_id'],
                (int)round((float)$payment['amount']),
                $reference !== '' ? $reference : $linkId,
                $now
            );

            if ($isLateAfterCancel) {
                // CRITICAL RULE: NEVER automatically reopen a cancelled order!
                // Record payment_status = 'paid' and immediately open a reconciliation/refund request.
                $pdo->prepare("UPDATE orders SET payment_status = 'paid', updated_at = ? WHERE id = ?")
                    ->execute([$nowStr, $orderId]);
                $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, created_at) VALUES (?, \'cancelled\', ?, ?)')
                    ->execute([$orderId, 'Nhận thanh toán PayOS sau khi đơn đã hủy — chuyển đối soát hoàn tiền', $nowStr]);

                $refundReqId = self::ensureRefundRequest(
                    $pdo,
                    $orderId,
                    $paymentId,
                    (int)$order['customer_id'],
                    null,
                    (float)$payment['amount'],
                    'Giao dịch PayOS (' . ($reference ?: $linkId) . ') thanh toán thành công sau khi đơn đã bị hủy. Cần đối soát hoàn tiền.',
                    'late_webhook_after_cancel',
                    $now
                );

                if (SchemaInspector::hasTable($pdo, 'activity_logs')) {
                    $pdo->prepare(
                        'INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, details)
                         VALUES (NULL, ?, \'payment_reconciliation\', \'Thanh toán đến sau khi đơn đã hủy\', ?, ?)'
                    )->execute([
                        (int)$order['store_id'],
                        'Đơn #' . $order['code'] . ' đã hủy nhưng nhận tiền PayOS — đã mở yêu cầu hoàn tiền #' . ($refundReqId ?? 0),
                        json_encode(['orderId' => $orderId, 'paymentId' => $paymentId, 'refundRequestId' => $refundReqId, 'reference' => $reference], JSON_UNESCAPED_UNICODE),
                    ]);
                }

                $notifyQueue[] = [
                    'userId' => (int)$order['customer_id'],
                    'orderId' => $orderId,
                    'type' => 'payment',
                    'title' => 'Ghi nhận thanh toán cho đơn đã hủy',
                    'body' => 'Hệ thống nhận được thanh toán cho đơn #' . $order['code'] . ' đã hủy trước đó và đã tự động tạo yêu cầu đối soát hoàn tiền.',
                ];
            } else {
                $promotedToPending = ($order['status'] === 'pending_payment');
                $nextOrderStatus = $promotedToPending ? 'pending' : (string)$order['status'];
                $pdo->prepare("UPDATE orders SET payment_status = 'paid', status = ?, updated_at = ? WHERE id = ?")
                    ->execute([$nextOrderStatus, $nowStr, $orderId]);

                if ($promotedToPending) {
                    $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, created_at) VALUES (?, \'pending\', ?, ?)')
                        ->execute([$orderId, 'PayOS đã xác nhận thanh toán (' . ($reference ?: 'OK') . ')', $nowStr]);
                }

                $notifyQueue[] = [
                    'userId' => (int)$order['customer_id'],
                    'orderId' => $orderId,
                    'type' => 'payment',
                    'title' => 'Thanh toán thành công',
                    'body' => 'Thanh toán đơn #' . $order['code'] . ' đã được PayOS xác nhận.',
                ];
                if (!empty($order['owner_user_id'])) {
                    $notifyQueue[] = [
                        'userId' => (int)$order['owner_user_id'],
                        'orderId' => $orderId,
                        'type' => 'new_order',
                        'title' => 'Có đơn hàng mới đã thanh toán',
                        'body' => 'Đơn hàng #' . $order['code'] . ' đã xác nhận thanh toán trực tuyến.',
                    ];
                }
            }

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if (function_exists('notifyUser')) {
            foreach ($notifyQueue as $n) {
                notifyUser($pdo, $config, $n['userId'], $n['orderId'], $n['type'], $n['title'], $n['body']);
            }
        }

        return [
            'ok' => true,
            'reconciliationRequired' => $isLateAfterCancel ?? false,
        ];
    }

    /**
     * List payments:
     * - Customer sees own payments.
     * - Admin sees all payments with rich filtering (`status`, `method`, `dateFrom`, `dateTo`, `q`) + refund state!
     */
    public static function listPayments(PDO $pdo, array $viewer, string $viewerUid, array $query): array {
        $isAdmin = ($viewer['role'] ?? '') === 'admin';
        $hasRefundTable = SchemaInspector::hasTable($pdo, 'refund_requests');

        if (!$isAdmin) {
            $sql = 'SELECT p.*, o.code AS order_code, o.status AS order_status, o.payment_status AS order_payment_status,
                           s.name AS store_name'
                . ($hasRefundTable ? ', rr.id AS refund_id, rr.status AS refund_status, rr.refund_reference' : '')
                . ' FROM payments p
                    JOIN orders o ON o.id = p.order_id
                    JOIN stores s ON s.id = o.store_id'
                . ($hasRefundTable ? ' LEFT JOIN refund_requests rr ON rr.order_id = o.id' : '')
                . ' WHERE o.customer_id = ?
                    ORDER BY p.created_at DESC, p.id DESC
                    LIMIT 200';
            $stmt = $pdo->prepare($sql);
            $stmt->execute([(int)$viewer['id']]);
            $rows = [];
            foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $rows[] = self::mapPaymentDto($r, $viewerUid);
            }
            return $rows;
        }

        $where = ['1=1'];
        $params = [];

        $statusFilter = strtolower(trim((string)($query['status'] ?? '')));
        if ($statusFilter !== '' && $statusFilter !== 'all') {
            if ($statusFilter === 'refund_pending' && $hasRefundTable) {
                $where[] = "rr.status IN ('pending_review', 'approved')";
            } else {
                $where[] = 'p.status = ?';
                $params[] = $statusFilter;
            }
        }

        $methodFilter = strtolower(trim((string)($query['method'] ?? '')));
        if ($methodFilter !== '' && $methodFilter !== 'all') {
            $normMethod = $methodFilter === 'online' ? 'payos' : $methodFilter;
            $where[] = 'p.method = ?';
            $params[] = $normMethod;
        }

        $dateFrom = trim((string)($query['dateFrom'] ?? ''));
        if ($dateFrom !== '' && preg_match('/^\d{4}-\d{2}-\d{2}$/', $dateFrom)) {
            $where[] = 'p.created_at >= ?';
            $params[] = $dateFrom . ' 00:00:00';
        }

        $dateTo = trim((string)($query['dateTo'] ?? ''));
        if ($dateTo !== '' && preg_match('/^\d{4}-\d{2}-\d{2}$/', $dateTo)) {
            $where[] = 'p.created_at <= ?';
            $params[] = $dateTo . ' 23:59:59';
        }

        $search = trim((string)($query['q'] ?? ''));
        if ($search !== '') {
            $where[] = '(CAST(p.order_id AS CHAR) LIKE ? OR o.code LIKE ? OR p.gateway_txn_id LIKE ? OR p.payment_link_id LIKE ? OR u.name LIKE ? OR s.name LIKE ?)';
            $like = '%' . $search . '%';
            array_push($params, $like, $like, $like, $like, $like, $like);
        }

        $sql = 'SELECT p.*, o.code AS order_code, o.status AS order_status, o.payment_status AS order_payment_status,
                       o.total_amount, o.subtotal, o.delivery_fee, o.discount_amount, o.cancel_reason,
                       u.firebase_uid AS customer_uid, u.name AS customer_name, u.phone AS customer_phone,
                       s.name AS store_name'
            . ($hasRefundTable ? ', rr.id AS refund_id, rr.status AS refund_status, rr.reason AS refund_reason, rr.trigger_source AS refund_trigger, rr.refund_reference, rr.resolution_note, rr.updated_at AS refund_updated_at' : '')
            . ' FROM payments p
                JOIN orders o ON o.id = p.order_id
                JOIN users u ON u.id = o.customer_id
                JOIN stores s ON s.id = o.store_id'
            . ($hasRefundTable ? ' LEFT JOIN refund_requests rr ON rr.order_id = o.id' : '')
            . ' WHERE ' . implode(' AND ', $where)
            . ' ORDER BY p.created_at DESC, p.id DESC
                LIMIT 200';

        $stmt = $pdo->prepare($sql);
        $stmt->execute($params);
        $rows = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $rows[] = self::mapPaymentDto($r, (string)($r['customer_uid'] ?? ''));
        }
        return $rows;
    }

    private static function mapPaymentDto(array $r, string $userUid): array {
        $createdMs = !empty($r['created_at']) ? ((int)strtotime((string)$r['created_at']) * 1000) : 0;
        $updatedMs = !empty($r['updated_at']) ? ((int)strtotime((string)$r['updated_at']) * 1000) : $createdMs;
        return [
            'id' => (string)$r['id'],
            'userId' => $userUid,
            'orderId' => (string)$r['order_id'],
            'orderCode' => (string)($r['order_code'] ?? ('FH' . $r['order_id'])),
            'orderStatus' => strtoupper((string)($r['order_status'] ?? '')),
            'orderPaymentStatus' => strtoupper((string)($r['order_payment_status'] ?? '')),
            'storeName' => (string)($r['store_name'] ?? ''),
            'customerName' => (string)($r['customer_name'] ?? ''),
            'customerPhone' => (string)($r['customer_phone'] ?? ''),
            'amount' => (float)$r['amount'],
            'paymentLinkId' => (string)($r['payment_link_id'] ?? ''),
            'transactionId' => $r['gateway_txn_id'] ?? null,
            'paymentMethod' => strtoupper((string)$r['method']),
            'description' => 'Thanh toán đơn #' . ($r['order_code'] ?? $r['order_id']),
            'paymentStatus' => strtoupper((string)$r['status']),
            'cancelReason' => $r['cancel_reason'] ?? null,
            'refundRequestId' => isset($r['refund_id']) && $r['refund_id'] !== null ? (string)$r['refund_id'] : null,
            'refundStatus' => isset($r['refund_status']) && $r['refund_status'] !== null ? strtoupper((string)$r['refund_status']) : null,
            'refundReason' => $r['refund_reason'] ?? null,
            'refundTrigger' => $r['refund_trigger'] ?? null,
            'refundReference' => $r['refund_reference'] ?? null,
            'refundResolutionNote' => $r['resolution_note'] ?? null,
            'createdAt' => $createdMs,
            'updatedAt' => $updatedMs,
        ];
    }

    /**
     * List refund requests (Admin sees all; Customer sees own) with full audit log history.
     */
    public static function listRefundRequests(PDO $pdo, array $viewer, array $query = []): array {
        if (!SchemaInspector::hasTable($pdo, 'refund_requests')) {
            return [];
        }
        $isAdmin = ($viewer['role'] ?? '') === 'admin';
        if (!$isAdmin && ($viewer['role'] ?? '') !== 'customer') {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không có quyền xem danh sách yêu cầu hoàn tiền.');
        }

        $where = ['1=1'];
        $params = [];
        if (!$isAdmin) {
            $where[] = 'rr.customer_id = ?';
            $params[] = (int)$viewer['id'];
        }
        $status = strtolower(trim((string)($query['status'] ?? '')));
        if ($status !== '' && $status !== 'all') {
            $where[] = 'rr.status = ?';
            $params[] = $status;
        }
        if (!empty($query['orderId']) && ctype_digit((string)$query['orderId'])) {
            $where[] = 'rr.order_id = ?';
            $params[] = (int)$query['orderId'];
        }

        $sql = 'SELECT rr.*, o.code AS order_code, o.status AS order_status, o.payment_method, o.payment_status,
                       p.gateway_txn_id, p.payment_link_id, u.name AS customer_name, u.phone AS customer_phone,
                       s.name AS store_name, proc.name AS processed_by_name
                FROM refund_requests rr
                JOIN orders o ON o.id = rr.order_id
                LEFT JOIN payments p ON p.id = rr.payment_id
                JOIN users u ON u.id = rr.customer_id
                JOIN stores s ON s.id = o.store_id
                LEFT JOIN users proc ON proc.id = rr.processed_by_user_id
                WHERE ' . implode(' AND ', $where) . '
                ORDER BY FIELD(rr.status, \'pending_review\', \'approved\', \'refunded\', \'rejected\'), rr.created_at DESC
                LIMIT 200';

        if ($pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite') {
            $sql = str_replace(
                "ORDER BY FIELD(rr.status, 'pending_review', 'approved', 'refunded', 'rejected'), rr.created_at DESC",
                'ORDER BY rr.created_at DESC, rr.id DESC',
                $sql
            );
        }

        $stmt = $pdo->prepare($sql);
        $stmt->execute($params);
        $reqs = $stmt->fetchAll(PDO::FETCH_ASSOC);
        if (!$reqs) return [];

        $logsByReq = [];
        if (SchemaInspector::hasTable($pdo, 'refund_request_logs')) {
            $ids = array_map(static fn($r) => (int)$r['id'], $reqs);
            $marks = implode(',', array_fill(0, count($ids), '?'));
            $lStmt = $pdo->prepare(
                "SELECT rl.*, u.name AS actor_name
                 FROM refund_request_logs rl
                 LEFT JOIN users u ON u.id = rl.actor_user_id
                 WHERE rl.refund_request_id IN ($marks)
                 ORDER BY rl.created_at ASC, rl.id ASC"
            );
            $lStmt->execute($ids);
            foreach ($lStmt->fetchAll(PDO::FETCH_ASSOC) as $l) {
                $logsByReq[(int)$l['refund_request_id']][] = [
                    'id' => (string)$l['id'],
                    'actorName' => (string)($l['actor_name'] ?? 'Hệ thống'),
                    'fromStatus' => $l['from_status'] !== null ? strtoupper((string)$l['from_status']) : null,
                    'toStatus' => strtoupper((string)$l['to_status']),
                    'note' => (string)($l['note'] ?? ''),
                    'referenceCode' => $l['reference_code'] ?? null,
                    'createdAt' => (string)$l['created_at'],
                ];
            }
        }

        $out = [];
        foreach ($reqs as $r) {
            $rid = (int)$r['id'];
            $out[] = [
                'id' => (string)$rid,
                'orderId' => (string)$r['order_id'],
                'orderCode' => (string)$r['order_code'],
                'orderStatus' => strtoupper((string)$r['order_status']),
                'paymentId' => $r['payment_id'] !== null ? (string)$r['payment_id'] : null,
                'paymentMethod' => strtoupper((string)$r['payment_method']),
                'paymentStatus' => strtoupper((string)$r['payment_status']),
                'gatewayTxnId' => $r['gateway_txn_id'] ?? null,
                'paymentLinkId' => $r['payment_link_id'] ?? null,
                'customerName' => (string)$r['customer_name'],
                'customerPhone' => (string)($r['customer_phone'] ?? ''),
                'storeName' => (string)$r['store_name'],
                'amount' => (float)$r['amount'],
                'reason' => (string)$r['reason'],
                'triggerSource' => (string)$r['trigger_source'],
                'status' => strtoupper((string)$r['status']),
                'refundReference' => $r['refund_reference'] ?? null,
                'resolutionNote' => $r['resolution_note'] ?? null,
                'processedByName' => $r['processed_by_name'] ?? null,
                'processedAt' => $r['processed_at'] ?? null,
                'createdAt' => (string)$r['created_at'],
                'updatedAt' => (string)$r['updated_at'],
                'logs' => $logsByReq[$rid] ?? [],
            ];
        }
        return $out;
    }

    /**
     * Customer or Admin manually opens a refund request for a paid order.
     */
    public static function createManualRefundRequest(PDO $pdo, array $actor, array $input, ?int $nowTs = null): array {
        if (!SchemaInspector::hasTable($pdo, 'refund_requests')) {
            throw new FoodHubDomainException(503, 'REFUND_SCHEMA_MISSING', 'Bảng yêu cầu hoàn tiền chưa sẵn sàng trên cơ sở dữ liệu.');
        }
        $orderId = (int)($input['orderId'] ?? 0);
        $reason = trim((string)($input['reason'] ?? ''));
        if ($orderId <= 0 || mb_strlen($reason) < 5) {
            throw new FoodHubDomainException(422, 'INVALID_REFUND_REQUEST', 'Vui lòng cung cấp mã đơn hàng và lý do yêu cầu hoàn tiền (tối thiểu 5 ký tự).');
        }

        $oStmt = $pdo->prepare(
            'SELECT o.id, o.customer_id, o.status, o.payment_status, o.total_amount, p.id AS payment_id, p.status AS p_status
             FROM orders o
             LEFT JOIN payments p ON p.order_id = o.id
             WHERE o.id = ?
             ORDER BY p.id DESC
             LIMIT 1'
        );
        $oStmt->execute([$orderId]);
        $ord = $oStmt->fetch(PDO::FETCH_ASSOC);
        if (!$ord) {
            throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
        }

        $isAdmin = ($actor['role'] ?? '') === 'admin';
        if (!$isAdmin && ((string)($actor['role'] ?? '') !== 'customer' || (int)$ord['customer_id'] !== (int)$actor['id'])) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn chỉ có thể tạo yêu cầu hoàn tiền cho đơn hàng của chính mình.');
        }
        if ($ord['payment_status'] === 'refunded' || ($ord['p_status'] ?? '') === 'refunded') {
            throw new FoodHubDomainException(409, 'ALREADY_REFUNDED', 'Đơn hàng này đã được ghi nhận hoàn tiền trước đó.');
        }
        if ($ord['payment_status'] !== 'paid' && ($ord['p_status'] ?? '') !== 'paid') {
            throw new FoodHubDomainException(422, 'ORDER_NOT_PAID', 'Đơn hàng chưa có giao dịch thanh toán thành công để yêu cầu hoàn tiền.');
        }

        $requestedAmount = isset($input['amount']) && is_numeric($input['amount'])
            ? round((float)$input['amount'], 2)
            : (float)$ord['total_amount'];

        // Verify requestedAmount > 0 and does not exceed remaining refundable amount
        $prevStmt = $pdo->prepare("SELECT COALESCE(SUM(amount), 0) AS ref_sum, COUNT(*) AS cnt FROM refund_requests WHERE order_id = ? AND status IN ('pending_review', 'approved', 'refunded')");
        $prevStmt->execute([$orderId]);
        $prevInfo = $prevStmt->fetch(PDO::FETCH_ASSOC) ?: ['ref_sum' => 0, 'cnt' => 0];
        $maxRemaining = round((float)$ord['total_amount'] - (float)$prevInfo['ref_sum'], 2);
        if ($requestedAmount <= 0 || $requestedAmount > $maxRemaining + 0.01) {
            throw new FoodHubDomainException(
                422,
                'REFUND_EXCEEDS_PAID_AMOUNT',
                'Số tiền yêu cầu hoàn (' . number_format($requestedAmount, 0, ',', '.') . 'đ) vượt quá mức tối đa còn lại (' . number_format(max(0.0, $maxRemaining), 0, ',', '.') . 'đ).'
            );
        }

        $pdo->beginTransaction();
        try {
            if ((int)$prevInfo['cnt'] > 0 && $requestedAmount <= $maxRemaining + 0.01) {
                // Additional partial refund request on an order that already had an earlier partial refund
                $nowStr = self::nowStr($nowTs);
                $src = $isAdmin ? 'manual_admin' : 'customer_request';
                $pdo->prepare(
                    'INSERT INTO refund_requests
                     (order_id, payment_id, customer_id, requested_by_user_id, amount, reason, trigger_source, status, created_at, updated_at)
                     VALUES (?, NULL, ?, ?, ?, ?, ?, \'pending_review\', ?, ?)'
                )->execute([$orderId, (int)$ord['customer_id'], (int)$actor['id'], $requestedAmount, mb_substr($reason, 0, 500, 'UTF-8'), $src, $nowStr, $nowStr]);
                $reqId = (int)$pdo->lastInsertId();
                if (SchemaInspector::hasTable($pdo, 'refund_request_logs')) {
                    $pdo->prepare('INSERT INTO refund_request_logs (refund_request_id, actor_user_id, from_status, to_status, note, created_at) VALUES (?, ?, NULL, \'pending_review\', ?, ?)')
                        ->execute([$reqId, (int)$actor['id'], '[' . $src . '] ' . mb_substr($reason, 0, 480, 'UTF-8'), $nowStr]);
                }
            } else {
                $reqId = self::ensureRefundRequest(
                    $pdo,
                    $orderId,
                    $ord['payment_id'] !== null ? (int)$ord['payment_id'] : null,
                    (int)$ord['customer_id'],
                    (int)$actor['id'],
                    $requestedAmount,
                    $reason,
                    $isAdmin ? 'manual_admin' : 'customer_request',
                    $nowTs
                );
            }
            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        return ['id' => (string)$reqId, 'status' => 'PENDING_REVIEW', 'amount' => $requestedAmount];
    }

    /**
     * Admin processes a refund request (`approved`, `refunded`, or `rejected`).
     * CRITICAL RULE: Marking `refunded` requires concrete `refundReference` evidence + `note`,
     * allocates financial reversals/costs accurately, and marks `orders.payment_status = 'refunded'`
     * when cumulative refunds equal the full paid amount (keeping `'paid'` on partial refunds so remaining can still be tracked!).
     */
    public static function processRefundRequest(
        PDO $pdo,
        array $config,
        array $actor,
        int $refundRequestId,
        array $input,
        ?int $nowTs = null
    ): array {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được phép duyệt và xác nhận hoàn tiền.');
        }
        if (!SchemaInspector::hasTable($pdo, 'refund_requests')) {
            throw new FoodHubDomainException(503, 'REFUND_SCHEMA_MISSING', 'Bảng yêu cầu hoàn tiền chưa sẵn sàng.');
        }

        $targetStatus = strtolower(trim((string)($input['status'] ?? '')));
        if (!in_array($targetStatus, ['approved', 'refunded', 'rejected'], true)) {
            throw new FoodHubDomainException(422, 'INVALID_REFUND_STATUS', 'Trạng thái xử lý hoàn tiền không hợp lệ (chỉ nhận APPROVED, REFUNDED hoặc REJECTED).');
        }

        $note = mb_substr(trim((string)($input['note'] ?? '')), 0, 500, 'UTF-8');
        $reference = mb_substr(trim((string)($input['refundReference'] ?? '')), 0, 180, 'UTF-8');

        if ($note === '' || mb_strlen($note) < 3) {
            throw new FoodHubDomainException(422, 'NOTE_REQUIRED', 'Quản trị viên bắt buộc nhập ghi chú xử lý hoàn tiền.');
        }
        if ($targetStatus === 'refunded' && mb_strlen($reference) < 3) {
            throw new FoodHubDomainException(
                422,
                'REFUND_PROOF_REQUIRED',
                'Chỉ được đánh dấu Hoàn tiền thành công khi nhập Mã giao dịch / Bằng chứng hoàn tiền hợp lệ.'
            );
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);
        $notifyCustomer = null;
        $allocationSummary = null;

        $pdo->beginTransaction();
        try {
            $rStmt = $pdo->prepare('SELECT * FROM refund_requests WHERE id = ?' . $lock);
            $rStmt->execute([$refundRequestId]);
            $req = $rStmt->fetch(PDO::FETCH_ASSOC);
            if (!$req) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'REFUND_REQUEST_NOT_FOUND', 'Không tìm thấy yêu cầu hoàn tiền.');
            }

            $fromStatus = (string)$req['status'];
            if ($fromStatus === $targetStatus) {
                $pdo->commit();
                return ['ok' => true, 'noop' => true, 'status' => strtoupper($targetStatus)];
            }
            if (in_array($fromStatus, ['refunded', 'rejected'], true)) {
                $pdo->rollBack();
                throw new FoodHubDomainException(409, 'REFUND_REQUEST_FINALIZED', 'Yêu cầu hoàn tiền đã kết thúc ở trạng thái ' . strtoupper($fromStatus) . ', không thể ghi đè.');
            }

            $orderId = (int)$req['order_id'];
            $oStmt = $pdo->prepare('SELECT id, code, status, payment_status, store_id, total_amount FROM orders WHERE id = ?' . $lock);
            $oStmt->execute([$orderId]);
            $order = $oStmt->fetch(PDO::FETCH_ASSOC);
            if (!$order) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng liên quan.');
            }

            $refundAmountVnd = isset($input['amountVnd']) && is_numeric($input['amountVnd'])
                ? (int)$input['amountVnd']
                : (int)round((float)$req['amount']);

            if ($targetStatus === 'refunded') {
                if ($order['payment_status'] !== 'paid') {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(409, 'ORDER_NOT_PAID', 'Đơn hàng chưa ở trạng thái Đã thanh toán nên không thể xác nhận hoàn tiền.');
                }

                require_once __DIR__ . '/FinancialEngineService.php';
                $allocationSummary = FinancialEngineService::recordVerifiedRefundAllocation(
                    $pdo,
                    $refundRequestId,
                    $orderId,
                    (string)$order['code'],
                    (int)$order['store_id'],
                    $refundAmountVnd,
                    (string)$order['status'],
                    $input,
                    $reference,
                    (int)$actor['id'],
                    $now
                );

                // Only transition order/payment to terminal 'refunded' when 100% of total_amount has been refunded!
                if (($allocationSummary['refundScope'] ?? 'FULL') === 'FULL') {
                    $pdo->prepare("UPDATE orders SET payment_status = 'refunded', updated_at = ? WHERE id = ?")
                        ->execute([$nowStr, $orderId]);
                    if ($req['payment_id'] !== null) {
                        $pdo->prepare("UPDATE payments SET status = 'refunded', updated_at = ? WHERE id = ?")
                            ->execute([$nowStr, (int)$req['payment_id']]);
                    } else {
                        $pdo->prepare("UPDATE payments SET status = 'refunded', updated_at = ? WHERE order_id = ? AND status = 'paid'")
                            ->execute([$nowStr, $orderId]);
                    }
                }
                $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, \'refunded\', ?, ?, ?)')
                    ->execute([$orderId, '[Admin hoàn tiền ' . number_format($refundAmountVnd, 0, ',', '.') . 'đ] Mã tham chiếu: ' . $reference . ' — ' . $note, (int)$actor['id'], $nowStr]);
            }

            $pdo->prepare(
                'UPDATE refund_requests
                 SET amount = ?, status = ?, refund_reference = COALESCE(NULLIF(?, \'\'), refund_reference),
                     resolution_note = ?, processed_by_user_id = ?, processed_at = ?, updated_at = ?
                 WHERE id = ?'
            )->execute([$refundAmountVnd, $targetStatus, $reference, $note, (int)$actor['id'], $nowStr, $nowStr, $refundRequestId]);

            if (SchemaInspector::hasTable($pdo, 'refund_request_logs')) {
                $pdo->prepare(
                    'INSERT INTO refund_request_logs (refund_request_id, actor_user_id, from_status, to_status, note, reference_code, created_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?)'
                )->execute([$refundRequestId, (int)$actor['id'], $fromStatus, $targetStatus, $note, $reference !== '' ? $reference : null, $nowStr]);
            }

            if (SchemaInspector::hasTable($pdo, 'activity_logs')) {
                $pdo->prepare(
                    'INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, details)
                     VALUES (?, ?, \'refund_processing\', ?, ?, ?)'
                )->execute([
                    (int)$actor['id'],
                    (int)$order['store_id'],
                    'Cập nhật hoàn tiền đơn #' . $order['code'] . ' → ' . strtoupper($targetStatus),
                    $note,
                    json_encode(['refundRequestId' => $refundRequestId, 'orderId' => $orderId, 'from' => $fromStatus, 'to' => $targetStatus, 'reference' => $reference], JSON_UNESCAPED_UNICODE),
                ]);
            }

            if ($targetStatus === 'refunded') {
                $notifyCustomer = [
                    'userId' => (int)$req['customer_id'],
                    'orderId' => $orderId,
                    'title' => 'Đã hoàn tiền đơn hàng #' . $order['code'],
                    'body' => 'Yêu cầu hoàn tiền đơn #' . $order['code'] . ' đã hoàn tất (Mã GD: ' . $reference . ').',
                ];
            } elseif ($targetStatus === 'rejected') {
                $notifyCustomer = [
                    'userId' => (int)$req['customer_id'],
                    'orderId' => $orderId,
                    'title' => 'Kết quả kiểm tra hoàn tiền đơn #' . $order['code'],
                    'body' => 'Yêu cầu hoàn tiền đơn #' . $order['code'] . ' đã được phản hồi: ' . $note,
                ];
            }

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if ($notifyCustomer !== null && function_exists('notifyUser')) {
            notifyUser($pdo, $config, $notifyCustomer['userId'], $notifyCustomer['orderId'], 'payment', $notifyCustomer['title'], $notifyCustomer['body']);
        }

        return [
            'ok' => true,
            'status' => strtoupper($targetStatus),
            'refundReference' => $reference !== '' ? $reference : null,
        ];
    }
}

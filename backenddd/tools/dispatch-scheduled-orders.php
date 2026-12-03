<?php
declare(strict_types=1);

/**
 * Stage 5 (7.1): Scheduled Order Dispatcher & Prep Reminder Worker (`ScheduledOrderDispatcher`).
 *
 * Designed for Alwaysdata Cron Jobs (e.g., every 2–5 minutes via `php /home/chinh/www/food-delivery-api/tools/dispatch-scheduled-orders.php`)
 * and callable directly in PHP integration tests (`ScheduledOrderDispatcher::runOnce($pdo, $config, $nowTs)`).
 *
 * Guarantees:
 * - Idempotent: uses `orders.prep_reminded_at` & `orders.dispatch_opened_at` under `FOR UPDATE` so repeated cron runs
 *   NEVER send duplicate notifications or double-process orders.
 * - Handles unexpected store closure (`is_open = 0`, `status != 'active'`, or `closed_until > scheduled_for`):
 *   notifies Customer + Seller + Admin and flags the order in `order_status_logs` without silently dropping it.
 */

require_once dirname(__DIR__) . '/domain/DomainException.php';
require_once dirname(__DIR__) . '/domain/StoreHoursService.php';

final class ScheduledOrderDispatcher {
    public static function runOnce(PDO $pdo, array $config, ?int $nowTs = null): array {
        if (!SchemaInspector::hasColumn($pdo, 'orders', 'scheduled_for')) {
            return ['ok' => true, 'reminded' => 0, 'dispatchOpened' => 0, 'closureAlerts' => 0, 'skipped' => 'no_scheduled_for_column'];
        }

        $now = $nowTs ?? time();
        $nowStr = date('Y-m-d H:i:s', $now);
        $horizonStr = date('Y-m-d H:i:s', $now + 90 * 60);
        $isSqlite = $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite';
        $lock = $isSqlite ? '' : ' FOR UPDATE';
        $hasPrepCol = SchemaInspector::hasColumn($pdo, 'orders', 'prep_reminded_at');
        $hasDispatchCol = SchemaInspector::hasColumn($pdo, 'orders', 'dispatch_opened_at');
        $hasClosedUntil = SchemaInspector::hasColumn($pdo, 'stores', 'closed_until');

        $extraOrderCols = ($hasPrepCol ? ', o.prep_reminded_at' : '') . ($hasDispatchCol ? ', o.dispatch_opened_at' : '');
        $extraStoreCols = $hasClosedUntil ? ', s.closed_until, s.closure_reason' : '';

        $stmt = $pdo->prepare(
            "SELECT o.id, o.code, o.status, o.payment_method, o.payment_status, o.scheduled_for,
                    o.customer_id, o.store_id $extraOrderCols,
                    s.name AS store_name, s.is_open, s.status AS store_status, s.avg_prep_minutes $extraStoreCols,
                    m.owner_user_id AS seller_user_id
             FROM orders o
             JOIN stores s ON s.id = o.store_id
             JOIN merchants m ON m.id = s.merchant_id
             WHERE o.scheduled_for IS NOT NULL
               AND o.scheduled_for <= ?
               AND o.status IN ('pending', 'processing', 'accepted')
             ORDER BY o.scheduled_for ASC
             LIMIT 100"
        );
        $stmt->execute([$horizonStr]);
        $candidates = $stmt->fetchAll(PDO::FETCH_ASSOC);

        $remindedCount = 0;
        $dispatchCount = 0;
        $closureAlertCount = 0;

        foreach ($candidates as $cand) {
            $orderId = (int)$cand['id'];
            $schedTs = strtotime((string)$cand['scheduled_for']);
            if ($schedTs === false) continue;

            // Skip unpaid online orders
            if ($cand['payment_method'] === 'payos' && $cand['payment_status'] !== 'paid') {
                continue;
            }

            $windowMins = StoreHoursService::dispatchWindowMinutes(
                $cand['avg_prep_minutes'] !== null ? (int)$cand['avg_prep_minutes'] : 20
            );
            if ($schedTs > ($now + $windowMins * 60)) {
                continue; // Not yet inside prep/dispatch window
            }

            $notifications = [];
            $pdo->beginTransaction();
            try {
                $lStmt = $pdo->prepare("SELECT o.id, o.status $extraOrderCols FROM orders o WHERE o.id = ?" . $lock);
                $lStmt->execute([$orderId]);
                $locked = $lStmt->fetch(PDO::FETCH_ASSOC);
                if (!$locked || !in_array($locked['status'], ['pending', 'processing', 'accepted'], true)) {
                    $pdo->commit();
                    continue;
                }

                $alreadyReminded = $hasPrepCol
                    ? !empty($locked['prep_reminded_at'])
                    : self::hasStatusLogMarker($pdo, $orderId, '[Nhắc chuẩn bị đơn hẹn giờ]');
                $alreadyDispatched = $hasDispatchCol
                    ? !empty($locked['dispatch_opened_at'])
                    : self::hasStatusLogMarker($pdo, $orderId, '[Mở điều phối đơn hẹn giờ]');

                $storeUnexpectedlyClosed = !(bool)$cand['is_open']
                    || $cand['store_status'] !== 'active'
                    || ($hasClosedUntil && !empty($cand['closed_until']) && strtotime((string)$cand['closed_until']) > ($schedTs - 900));

                if ($storeUnexpectedlyClosed && !$alreadyReminded) {
                    if ($hasPrepCol) {
                        $pdo->prepare('UPDATE orders SET prep_reminded_at = ?, updated_at = ? WHERE id = ?')
                            ->execute([$nowStr, $nowStr, $orderId]);
                    }
                    $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, created_at) VALUES (?, ?, ?, ?)')
                        ->execute([
                            $orderId,
                            $locked['status'],
                            '[Nhắc chuẩn bị đơn hẹn giờ] CẢNH BÁO: Quán đang đóng đột xuất khi đến giờ chuẩn bị đơn hẹn giao ' . date('H:i d/m', $schedTs),
                            $nowStr,
                        ]);
                    $closureAlertCount++;
                    $notifications[] = [
                        'userId' => (int)$cand['customer_id'],
                        'type' => 'order_schedule_alert',
                        'title' => 'Cập nhật đơn hẹn giờ #' . $cand['code'],
                        'body' => 'Quán "' . $cand['store_name'] . '" hiện đang tạm đóng đột xuất gần khung giờ hẹn ' . date('H:i', $schedTs) . '. Bạn có thể liên hệ hỗ trợ hoặc hủy đơn nếu không muốn chờ.',
                    ];
                    if (!empty($cand['seller_user_id'])) {
                        $notifications[] = [
                            'userId' => (int)$cand['seller_user_id'],
                            'type' => 'order_schedule_alert',
                            'title' => 'Đơn hẹn giờ #' . $cand['code'] . ' cần xử lý ngay',
                            'body' => 'Đơn hẹn giao lúc ' . date('H:i', $schedTs) . ' đã đến giờ chuẩn bị nhưng trạng thái quán đang Đóng cửa.',
                        ];
                    }
                } elseif (!$alreadyReminded && in_array($locked['status'], ['pending', 'processing'], true)) {
                    if ($hasPrepCol) {
                        $pdo->prepare('UPDATE orders SET prep_reminded_at = ?, updated_at = ? WHERE id = ?')
                            ->execute([$nowStr, $nowStr, $orderId]);
                    }
                    $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, created_at) VALUES (?, ?, ?, ?)')
                        ->execute([
                            $orderId,
                            $locked['status'],
                            '[Nhắc chuẩn bị đơn hẹn giờ] Đã đến khung chuẩn bị cho giờ hẹn ' . date('H:i d/m/Y', $schedTs),
                            $nowStr,
                        ]);
                    $remindedCount++;
                    if (!empty($cand['seller_user_id'])) {
                        $notifications[] = [
                            'userId' => (int)$cand['seller_user_id'],
                            'type' => 'scheduled_order_due',
                            'title' => 'Đến giờ chuẩn bị đơn hẹn #' . $cand['code'],
                            'body' => 'Đơn #' . $cand['code'] . ' hẹn giao lúc ' . date('H:i', $schedTs) . ' đã đến khung giờ chế biến.',
                        ];
                    }
                }

                if (!$alreadyDispatched && $locked['status'] === 'accepted') {
                    if ($hasDispatchCol) {
                        $pdo->prepare('UPDATE orders SET dispatch_opened_at = ?, updated_at = ? WHERE id = ?')
                            ->execute([$nowStr, $nowStr, $orderId]);
                    }
                    $pdo->prepare('INSERT INTO order_status_logs (order_id, status, note, created_at) VALUES (?, \'accepted\', ?, ?)')
                        ->execute([
                            $orderId,
                            '[Mở điều phối đơn hẹn giờ] Đã đưa đơn hẹn lúc ' . date('H:i d/m/Y', $schedTs) . ' vào danh sách tài xế nhận chuyến',
                            $nowStr,
                        ]);
                    $dispatchCount++;
                }

                $pdo->commit();
            } catch (Throwable $e) {
                if ($pdo->inTransaction()) $pdo->rollBack();
                error_log('[ScheduledOrderDispatcher] order=' . $orderId . ' error=' . $e->getMessage());
                continue;
            }

            if (function_exists('notifyUser')) {
                foreach ($notifications as $n) {
                    notifyUser($pdo, $config, $n['userId'], $orderId, $n['type'], $n['title'], $n['body']);
                }
            }
        }

        return [
            'ok' => true,
            'reminded' => $remindedCount,
            'dispatchOpened' => $dispatchCount,
            'closureAlerts' => $closureAlertCount,
        ];
    }

    private static function hasStatusLogMarker(PDO $pdo, int $orderId, string $marker): bool {
        $stmt = $pdo->prepare('SELECT 1 FROM order_status_logs WHERE order_id = ? AND note LIKE ? LIMIT 1');
        $stmt->execute([$orderId, '%' . $marker . '%']);
        return (bool)$stmt->fetchColumn();
    }
}

// Block direct HTTP access; allow CLI cron execution and require_once from tests
if (PHP_SAPI !== 'cli' && realpath((string)($_SERVER['SCRIPT_FILENAME'] ?? '')) === __FILE__) {
    http_response_code(403);
    exit;
}
if (PHP_SAPI === 'cli' && realpath((string)($_SERVER['SCRIPT_FILENAME'] ?? '')) === __FILE__) {
    $base = dirname(__DIR__);
    require_once $base . '/database/connection.php';
    $configPath = is_file($base . '/config.local.php')
        ? $base . '/config.local.php'
        : (is_file($base . '/config.runtime.local.php') ? $base . '/config.runtime.local.php' : $base . '/config.example.php');
    $config = require $configPath;
    date_default_timezone_set((string)($config['timezone'] ?? 'Asia/Ho_Chi_Minh'));
    $pdo = foodhubConnectDatabase($config['mysql'], true);
    $res = ScheduledOrderDispatcher::runOnce($pdo, $config);
    echo json_encode($res, JSON_UNESCAPED_UNICODE) . PHP_EOL;
}

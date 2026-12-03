<?php
declare(strict_types=1);

/**
 * FoodHub Alwaysdata Automated Cron Maintenance Worker (Phase 2.3).
 *
 * Recommended Alwaysdata Scheduled Task (every 5 minutes):
 *   php /home/chinh/www/food-delivery-api/tools/cron-maintenance.php
 *
 * Tasks executed safely & idempotently in one pass:
 *   1. Scheduled Order Dispatch (`ScheduledOrderDispatcher::runOnce`)
 *   2. Auto-expire unpaid PayOS `pending_payment` orders older than 30 minutes + restore voucher usage count
 *   3. Auto-clear expired temporary pauses on `dishes.paused_until` and `stores.closed_until`
 */

require_once dirname(__DIR__) . '/domain/DomainException.php';
require_once dirname(__DIR__) . '/domain/StoreHoursService.php';
require_once dirname(__DIR__) . '/tools/dispatch-scheduled-orders.php';

final class FoodHubCronMaintenance
{
    public static function runAll(PDO $pdo, array $config, ?int $nowTs = null, int $paymentTimeoutMinutes = 30): array
    {
        $now = $nowTs ?? time();
        $nowStr = date('Y-m-d H:i:s', $now);

        // 1. Scheduled Orders Dispatch & Prep Reminder
        $scheduledSummary = ScheduledOrderDispatcher::runOnce($pdo, $config, $now);

        // 2. Auto-cancel stale unpaid online orders (`pending_payment` > $paymentTimeoutMinutes)
        $expiredOrders = self::expireStalePendingPayments($pdo, $config, $now, $paymentTimeoutMinutes);

        // 3. Auto-clear expired dish & store temporary pauses
        $resumedPauses = self::clearExpiredTemporaryPauses($pdo, $nowStr);

        return [
            'ok' => true,
            'executedAt' => $nowStr,
            'scheduledDispatch' => $scheduledSummary,
            'expiredPendingPayments' => $expiredOrders,
            'resumedPauses' => $resumedPauses,
        ];
    }

    public static function expireStalePendingPayments(PDO $pdo, array $config, int $now, int $timeoutMinutes = 30): array
    {
        $cutoffStr = date('Y-m-d H:i:s', $now - max(5, $timeoutMinutes) * 60);
        $nowStr = date('Y-m-d H:i:s', $now);
        $isSqlite = $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite';
        $lock = $isSqlite ? '' : ' FOR UPDATE';
        $hasVoucherState = SchemaInspector::hasTable($pdo, 'order_vouchers')
            && SchemaInspector::hasColumn($pdo, 'order_vouchers', 'voucher_state');

        $candStmt = $pdo->prepare(
            "SELECT id, code, customer_id
             FROM orders
             WHERE status = 'pending_payment' AND placed_at <= ?
             ORDER BY placed_at ASC
             LIMIT 100"
        );
        $candStmt->execute([$cutoffStr]);
        $candidates = $candStmt->fetchAll(PDO::FETCH_ASSOC);

        $expiredCount = 0;
        $vouchersRestored = 0;

        foreach ($candidates as $cand) {
            $orderId = (int)$cand['id'];
            $pdo->beginTransaction();
            try {
                $lStmt = $pdo->prepare('SELECT id, status, payment_status FROM orders WHERE id = ?' . $lock);
                $lStmt->execute([$orderId]);
                $locked = $lStmt->fetch(PDO::FETCH_ASSOC);
                if (!$locked || $locked['status'] !== 'pending_payment' || $locked['payment_status'] === 'paid') {
                    $pdo->commit();
                    continue;
                }

                $reason = "Hệ thống tự hủy do quá hạn thanh toán {$timeoutMinutes} phút";
                $pdo->prepare(
                    "UPDATE orders SET status = 'cancelled', cancel_reason = ?, cancelled_at = ?, updated_at = ?
                     WHERE id = ? AND status = 'pending_payment'"
                )->execute([$reason, $nowStr, $nowStr, $orderId]);

                if (SchemaInspector::hasTable($pdo, 'payments')) {
                    $pdo->prepare(
                        "UPDATE payments SET status = 'cancelled', updated_at = ?
                         WHERE order_id = ? AND status IN ('pending', 'processing')"
                    )->execute([$nowStr, $orderId]);
                }

                if (SchemaInspector::hasTable($pdo, 'deliveries')) {
                    $pdo->prepare(
                        "UPDATE deliveries SET status = 'cancelled', updated_at = ?
                         WHERE order_id = ? AND status <> 'cancelled'"
                    )->execute([$nowStr, $orderId]);
                }

                // Restore voucher usage count idempotently
                if ($hasVoucherState) {
                    $ovStmt = $pdo->prepare(
                        "SELECT id, voucher_id FROM order_vouchers WHERE order_id = ? AND voucher_state = 'applied'" . $lock
                    );
                    $ovStmt->execute([$orderId]);
                    foreach ($ovStmt->fetchAll(PDO::FETCH_ASSOC) as $ov) {
                        $pdo->prepare(
                            "UPDATE order_vouchers SET voucher_state = 'restored', restored_at = ? WHERE id = ? AND voucher_state = 'applied'"
                        )->execute([$nowStr, (int)$ov['id']]);
                        $pdo->prepare(
                            'UPDATE vouchers SET used_count = CASE WHEN used_count > 0 THEN used_count - 1 ELSE 0 END WHERE id = ?'
                        )->execute([(int)$ov['voucher_id']]);
                        $vouchersRestored++;
                    }
                }

                if (SchemaInspector::hasTable($pdo, 'order_status_logs')) {
                    $pdo->prepare(
                        "INSERT INTO order_status_logs (order_id, status, note, created_at) VALUES (?, 'cancelled', ?, ?)"
                    )->execute([$orderId, '[Cron tự động] ' . $reason, $nowStr]);
                }

                $pdo->commit();
                $expiredCount++;
            } catch (Throwable $e) {
                if ($pdo->inTransaction()) $pdo->rollBack();
                error_log('[FoodHubCron] expire order #' . $orderId . ' failed: ' . $e->getMessage());
            }
        }

        return ['expiredCount' => $expiredCount, 'vouchersRestored' => $vouchersRestored];
    }

    public static function dryRunSummary(PDO $pdo, ?int $nowTs = null, int $paymentTimeoutMinutes = 30): array
    {
        $now = $nowTs ?? time();
        $nowStr = date('Y-m-d H:i:s', $now);
        $cutoffStr = date('Y-m-d H:i:s', $now - max(5, $paymentTimeoutMinutes) * 60);

        $scheduledCandidates = 0;
        if (SchemaInspector::hasColumn($pdo, 'orders', 'scheduled_for')) {
            $st = $pdo->prepare(
                "SELECT COUNT(*) FROM orders
                 WHERE scheduled_for IS NOT NULL AND scheduled_for <= ? AND status IN ('pending', 'processing', 'accepted')"
            );
            $st->execute([date('Y-m-d H:i:s', $now + 90 * 60)]);
            $scheduledCandidates = (int)$st->fetchColumn();
        }

        $epStmt = $pdo->prepare(
            "SELECT COUNT(*) FROM orders WHERE status = 'pending_payment' AND placed_at <= ?"
        );
        $epStmt->execute([$cutoffStr]);
        $stalePaymentCandidates = (int)$epStmt->fetchColumn();

        $dishPauseCandidates = 0;
        if (SchemaInspector::hasColumn($pdo, 'dishes', 'paused_until')) {
            $dp = $pdo->prepare('SELECT COUNT(*) FROM dishes WHERE paused_until IS NOT NULL AND paused_until <= ?');
            $dp->execute([$nowStr]);
            $dishPauseCandidates = (int)$dp->fetchColumn();
        }
        $storePauseCandidates = 0;
        if (SchemaInspector::hasColumn($pdo, 'stores', 'closed_until')) {
            $sp = $pdo->prepare('SELECT COUNT(*) FROM stores WHERE closed_until IS NOT NULL AND closed_until <= ?');
            $sp->execute([$nowStr]);
            $storePauseCandidates = (int)$sp->fetchColumn();
        }

        return [
            'ok' => true,
            'dryRun' => true,
            'executedAt' => $nowStr,
            'paymentTimeoutMinutes' => max(5, min(1440, $paymentTimeoutMinutes)),
            'candidates' => [
                'scheduledOrdersInWindow' => $scheduledCandidates,
                'stalePendingPayments' => $stalePaymentCandidates,
                'expiredDishPauses' => $dishPauseCandidates,
                'expiredStorePauses' => $storePauseCandidates,
            ],
        ];
    }

    public static function clearExpiredTemporaryPauses(PDO $pdo, string $nowStr): array
    {
        $dishesCleared = 0;
        $storesCleared = 0;

        if (SchemaInspector::hasColumn($pdo, 'dishes', 'paused_until')) {
            $dStmt = $pdo->prepare('UPDATE dishes SET paused_until = NULL, is_available = 1 WHERE paused_until IS NOT NULL AND paused_until <= ?');
            $dStmt->execute([$nowStr]);
            $dishesCleared = $dStmt->rowCount();
        }
        if (SchemaInspector::hasColumn($pdo, 'stores', 'closed_until')) {
            $sStmt = $pdo->prepare('UPDATE stores SET closed_until = NULL, closure_reason = NULL WHERE closed_until IS NOT NULL AND closed_until <= ?');
            $sStmt->execute([$nowStr]);
            $storesCleared = $sStmt->rowCount();
        }

        return ['dishesResumed' => $dishesCleared, 'storesResumed' => $storesCleared];
    }
}

// CLI execution entry point (refuses HTTP execution!)
if (PHP_SAPI === 'cli' && realpath((string)($_SERVER['SCRIPT_FILENAME'] ?? '')) === __FILE__) {
    $base = dirname(__DIR__);
    require_once $base . '/database/connection.php';
    $configPath = is_file($base . '/config.local.php')
        ? $base . '/config.local.php'
        : (is_file($base . '/config.runtime.local.php') ? $base . '/config.runtime.local.php' : $base . '/config.example.php');
    $config = require $configPath;
    date_default_timezone_set((string)($config['timezone'] ?? 'Asia/Ho_Chi_Minh'));

    $args = array_slice($_SERVER['argv'] ?? [], 1);
    $dryRun = in_array('--dry-run', $args, true);
    $expireMinutes = 30;
    foreach ($args as $arg) {
        if (str_starts_with((string)$arg, '--expire-minutes=')) {
            $val = (int)substr((string)$arg, strlen('--expire-minutes='));
            if ($val >= 5 && $val <= 1440) {
                $expireMinutes = $val;
            }
        }
    }

    $pdo = foodhubConnectDatabase($config['mysql'], true);
    $summary = $dryRun
        ? FoodHubCronMaintenance::dryRunSummary($pdo, null, $expireMinutes)
        : FoodHubCronMaintenance::runAll($pdo, $config, null, $expireMinutes);
    echo json_encode($summary, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) . PHP_EOL;
    exit(0);
} elseif (PHP_SAPI !== 'cli' && realpath((string)($_SERVER['SCRIPT_FILENAME'] ?? '')) === __FILE__) {
    http_response_code(403);
    header('Content-Type: application/json; charset=utf-8');
    echo json_encode(['error' => 'Cron worker chỉ được phép chạy từ dòng lệnh (CLI).']);
    exit(1);
}

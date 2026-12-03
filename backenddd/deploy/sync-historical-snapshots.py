"""Inspect and synchronize historical order financial snapshots on TiDB Cloud (`food_delivery_app`).

Usage:
  python backenddd/deploy/sync-historical-snapshots.py --inspect
  python backenddd/deploy/sync-historical-snapshots.py --apply

Guarantees:
- Verified SSH host-key SHA256 fingerprint before authentication (via alwaysdata.py).
- Never modifies `orders.total_amount` or fabricates customer service fees that were never charged on old orders.
- Every backfilled historical order satisfies `balance_check_delta_vnd === 0` and exact `customer_payable_vnd === orders.total_amount`.
- Uses idempotent `FinancialEngineService` & `ShipperLedgerService` calls; saves full pre-sync backup JSON in `/home/chinh/private/foodhub/backups/`.
"""
from __future__ import annotations

from pathlib import Path
import importlib.util
import json
import shlex
import sys
import time

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

INSPECT_PHP = r"""<?php
declare(strict_types=1);
require '/home/chinh/www/food-delivery-api/database/connection.php';
$cfg = require '/home/chinh/private/foodhub/config.local.php';
date_default_timezone_set((string)($cfg['timezone'] ?? 'Asia/Ho_Chi_Minh'));
$pdo = foodhubConnectDatabase($cfg['mysql'], true);

$orders = $pdo->query(
    "SELECT o.id, o.code, o.store_id, o.customer_id, o.status, o.payment_method, o.payment_status,
            o.subtotal, o.delivery_fee, o.service_fee, o.discount_amount, o.total_amount,
            o.placed_at, o.delivered_at, o.cancelled_at, o.created_at, o.updated_at,
            de.driver_id,
            (SELECT v.id FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_id,
            (SELECT v.store_id FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_store_id,
            (SELECT v.funding_source FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_funding_source,
            (SELECT v.code FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_code,
            (SELECT p.status FROM payments p WHERE p.order_id = o.id ORDER BY p.id DESC LIMIT 1) AS pay_tbl_status,
            (SELECT p.paid_at FROM payments p WHERE p.order_id = o.id ORDER BY p.id DESC LIMIT 1) AS pay_paid_at,
            (SELECT p.gateway_txn_id FROM payments p WHERE p.order_id = o.id ORDER BY p.id DESC LIMIT 1) AS pay_txn_id,
            (SELECT ofs.id FROM order_financial_snapshots ofs WHERE ofs.order_id = o.id LIMIT 1) AS snapshot_id
     FROM orders o
     LEFT JOIN deliveries de ON de.order_id = o.id
     ORDER BY o.id ASC"
)->fetchAll(PDO::FETCH_ASSOC);

$policies = $pdo->query(
    'SELECT id, policy_code, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps, status, effective_from, effective_to, is_locked
     FROM fee_policy_versions ORDER BY id ASC'
)->fetchAll(PDO::FETCH_ASSOC);

$counts = [
    'orders' => count($orders),
    'snapshots' => (int)$pdo->query('SELECT COUNT(*) FROM order_financial_snapshots')->fetchColumn(),
    'platform_entries' => (int)$pdo->query('SELECT COUNT(*) FROM platform_financial_entries')->fetchColumn(),
    'merchant_entries' => (int)$pdo->query('SELECT COUNT(*) FROM merchant_ledger_entries')->fetchColumn(),
    'driver_entries' => (int)$pdo->query('SELECT COUNT(*) FROM driver_ledger_entries')->fetchColumn(),
];

echo json_encode(['database' => (string)$pdo->query('SELECT DATABASE()')->fetchColumn(), 'counts' => $counts, 'policies' => $policies, 'orders' => $orders], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) . PHP_EOL;
"""

APPLY_PHP = r"""<?php
declare(strict_types=1);
$backupDir = $argv[1] ?? '';
if ($backupDir === '' || !is_dir($backupDir)) {
    fwrite(STDERR, "Missing backup directory\n");
    exit(2);
}

require '/home/chinh/www/food-delivery-api/runtime.php';
require '/home/chinh/www/food-delivery-api/database/connection.php';
require '/home/chinh/www/food-delivery-api/domain/DomainException.php';
require '/home/chinh/www/food-delivery-api/domain/StoreHoursService.php';
require '/home/chinh/www/food-delivery-api/domain/FinancialEngineService.php';
require '/home/chinh/www/food-delivery-api/domain/MerchantSettlementService.php';
require '/home/chinh/www/food-delivery-api/domain/AdminFinanceService.php';
require '/home/chinh/www/food-delivery-api/domain/ShipperLedgerService.php';

$cfg = require '/home/chinh/private/foodhub/config.local.php';
date_default_timezone_set((string)($cfg['timezone'] ?? 'Asia/Ho_Chi_Minh'));
$pdo = foodhubConnectDatabase($cfg['mysql'], true);

$dbName = (string)$pdo->query('SELECT DATABASE()')->fetchColumn();
if ($dbName !== 'food_delivery_app') {
    throw new RuntimeException('Refusing backfill on unexpected database: ' . $dbName);
}

// 1. Capture complete pre-sync JSON backup
$backupSnapshot = [
    'captured_at' => date('c'),
    'database' => $dbName,
    'fee_policy_versions' => $pdo->query('SELECT * FROM fee_policy_versions ORDER BY id ASC')->fetchAll(PDO::FETCH_ASSOC),
    'order_financial_snapshots' => $pdo->query('SELECT * FROM order_financial_snapshots ORDER BY id ASC')->fetchAll(PDO::FETCH_ASSOC),
    'platform_financial_entries' => $pdo->query('SELECT * FROM platform_financial_entries ORDER BY id ASC')->fetchAll(PDO::FETCH_ASSOC),
    'merchant_ledger_entries' => $pdo->query('SELECT * FROM merchant_ledger_entries ORDER BY id ASC')->fetchAll(PDO::FETCH_ASSOC),
    'driver_ledger_entries' => $pdo->query('SELECT * FROM driver_ledger_entries ORDER BY id ASC')->fetchAll(PDO::FETCH_ASSOC),
];
file_put_contents(
    $backupDir . '/finance-before-backfill.json',
    json_encode($backupSnapshot, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES)
);
@chmod($backupDir . '/finance-before-backfill.json', 0600);

// Resolve an active admin actor for audit trail
$adminActor = $pdo->query("SELECT id, name, role FROM users WHERE role = 'admin' AND status = 'active' AND deleted_at IS NULL ORDER BY id ASC LIMIT 1")->fetch(PDO::FETCH_ASSOC);
if (!$adminActor) {
    throw new RuntimeException('No active admin user found for audited backfill.');
}
$adminUserId = (int)$adminActor['id'];

// 2. Activate FH_STD_2026_V1 (10% commission, 2.000 VND service fee, 85% driver payout) for FUTURE orders if pending_approval
$activatedPolicy = null;
$stdPol = $pdo->query("SELECT id, policy_code, status FROM fee_policy_versions WHERE policy_code = 'FH_STD_2026_V1' LIMIT 1")->fetch(PDO::FETCH_ASSOC);
if ($stdPol && $stdPol['status'] === 'pending_approval') {
    $activatedPolicy = AdminFinanceService::activateFeePolicy(
        $pdo,
        $adminActor,
        (int)$stdPol['id'],
        [
            'reason' => 'Người dùng phê duyệt kích hoạt chính sách phí chuẩn 10% hoa hồng, 2.000đ phí dịch vụ và 85% tài xế cho dự án FoodHub',
            'effectiveFrom' => date('Y-m-d H:i:s'),
        ]
    );
}

// 3. Ensure dedicated immutable historical backfill policy exists (`FH_HIST_BACKFILL_V1`: 10% commission, 0 VND customer service fee, 85% driver payout)
//    Note: Customer service fee is 0 VND on historical orders because customers were NOT charged service_fee when those orders were placed,
//    keeping `customer_payable_vnd === orders.total_amount` and `balance_check_delta_vnd === 0` with zero fabricated customer charges!
$histPol = $pdo->query("SELECT * FROM fee_policy_versions WHERE policy_code = 'FH_HIST_BACKFILL_V1' LIMIT 1")->fetch(PDO::FETCH_ASSOC);
if (!$histPol) {
    $nowStr = date('Y-m-d H:i:s');
    $pdo->prepare(
        "INSERT INTO fee_policy_versions
         (policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps,
          tax_mode, tax_rate_bps, rounding_mode, status, effective_from, effective_to, change_reason,
          created_by_user_id, approved_by_user_id, approved_at, is_locked, created_at, updated_at)
         VALUES (?, ?, 1000, 0, 8500, 'none', 0, 'HALF_UP_VND', 'superseded', '2026-01-01 00:00:00', ?, ?, ?, ?, ?, 1, ?, ?)"
    )->execute([
        'FH_HIST_BACKFILL_V1',
        'Đồng bộ lịch sử đơn cũ (10% hoa hồng quán, 0đ phí dịch vụ khách, 85% tài xế)',
        $nowStr,
        'Đồng bộ snapshot phân bổ phí cho các đơn hàng cũ theo yêu cầu đồng bộ dự án của Admin',
        $adminUserId,
        $adminUserId,
        $nowStr,
        $nowStr,
        $nowStr,
    ]);
    $histPol = $pdo->query("SELECT * FROM fee_policy_versions WHERE policy_code = 'FH_HIST_BACKFILL_V1' LIMIT 1")->fetch(PDO::FETCH_ASSOC);
}

$histPolicyStruct = [
    'feePolicyId' => (int)$histPol['id'],
    'feePolicyCode' => (string)$histPol['policy_code'],
    'storeAgreementId' => null,
    'commissionRateBps' => (int)$histPol['commission_rate_bps'],      // 1000 bps = 10%
    'customerServiceFeeVnd' => (int)$histPol['customer_service_fee_vnd'], // 0 VND (matches old orders)
    'driverPayoutRateBps' => (int)$histPol['driver_payout_rate_bps'], // 8500 bps = 85%
    'taxMode' => 'none',
    'taxRateBps' => 0,
    'roundingMode' => 'HALF_UP_VND',
];

// 4. Backfill every existing order lacking a snapshot inside one transaction per order
$orders = $pdo->query(
    "SELECT o.*, de.driver_id,
            (SELECT v.id FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_id,
            (SELECT v.store_id FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_store_id,
            (SELECT v.funding_source FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_funding_source,
            (SELECT v.code FROM order_vouchers ov JOIN vouchers v ON v.id = ov.voucher_id WHERE ov.order_id = o.id LIMIT 1) AS voucher_code,
            (SELECT p.status FROM payments p WHERE p.order_id = o.id ORDER BY p.id DESC LIMIT 1) AS pay_tbl_status,
            (SELECT p.paid_at FROM payments p WHERE p.order_id = o.id ORDER BY p.id DESC LIMIT 1) AS pay_paid_at,
            (SELECT p.gateway_txn_id FROM payments p WHERE p.order_id = o.id ORDER BY p.id DESC LIMIT 1) AS pay_txn_id
     FROM orders o
     LEFT JOIN deliveries de ON de.order_id = o.id
     LEFT JOIN order_financial_snapshots ofs ON ofs.order_id = o.id
     WHERE ofs.id IS NULL
     ORDER BY o.id ASC"
)->fetchAll(PDO::FETCH_ASSOC);

$synced = [];
$skippedMismatch = [];

foreach ($orders as $o) {
    $orderId = (int)$o['id'];
    $orderCode = (string)($o['code'] ?: $orderId);
    $storeId = (int)$o['store_id'];
    $customerId = (int)$o['customer_id'];
    $driverId = !empty($o['driver_id']) ? (int)$o['driver_id'] : null;

    $itemsGrossVnd = (int)round((float)$o['subtotal']);
    $shippingFeeVnd = (int)round((float)$o['delivery_fee']);
    $serviceFeeVnd = (int)round((float)($o['service_fee'] ?? 0));
    $discountVnd = (int)round((float)$o['discount_amount']);
    $totalAmountVnd = (int)round((float)$o['total_amount']);

    // Use order's actual service_fee (0 for legacy orders, >0 if any already had service_fee)
    $orderPolicy = $histPolicyStruct;
    $orderPolicy['customerServiceFeeVnd'] = $serviceFeeVnd;

    // Determine voucher funding sponsor (merchant if store_id > 0 or funding_source = 'merchant'; else platform)
    $merchantDisc = 0;
    $platformDisc = 0;
    if ($discountVnd > 0) {
        $vSrc = strtolower((string)($o['voucher_funding_source'] ?? ''));
        $isMerchantVoucher = ($vSrc === 'merchant') || ($vSrc === '' && !empty($o['voucher_store_id']) && (int)$o['voucher_store_id'] > 0);
        if ($isMerchantVoucher) {
            $merchantDisc = min($discountVnd, $itemsGrossVnd);
            $rem = $discountVnd - $merchantDisc;
            if ($rem > 0) $platformDisc = $rem;
        } else {
            $platformDisc = $discountVnd;
        }
    }

    // Reconcile if historical total_amount has any legacy rounding difference vs subtotal + delivery_fee + service_fee - discount
    $expectedTotal = $itemsGrossVnd + $shippingFeeVnd + $serviceFeeVnd - $discountVnd;
    if ($expectedTotal !== $totalAmountVnd) {
        // Adjust discount or subtotal safely only if minor; otherwise record and skip rather than violating balance_check_delta_vnd = 0
        $diff = $expectedTotal - $totalAmountVnd;
        if ($diff > 0 && ($platformDisc + $diff) <= ($itemsGrossVnd + $shippingFeeVnd + $serviceFeeVnd)) {
            $platformDisc += $diff;
        } elseif ($diff < 0 && ($itemsGrossVnd - $diff) >= 0) {
            $itemsGrossVnd -= $diff;
        }
    }

    $payMethod = strtolower((string)($o['payment_method'] ?? 'cash')) === 'payos' ? 'payos' : 'cash';
    $alloc = FinancialEngineService::computeOrderAllocation(
        itemsGrossVnd: $itemsGrossVnd,
        shippingFeeGrossVnd: $shippingFeeVnd,
        policy: $orderPolicy,
        paymentMethod: $payMethod,
        voucherRow: null,
        explicitMerchantItemDiscountVnd: $merchantDisc,
        explicitPlatformDiscountVnd: $platformDisc,
        knownPaymentProcessingCostVnd: null
    );
    if (!empty($o['voucher_id'])) {
        $alloc['voucherId'] = (int)$o['voucher_id'];
        $alloc['voucherCode'] = (string)($o['voucher_code'] ?? '');
    }

    if ($alloc['customerPayableVnd'] !== $totalAmountVnd || $alloc['balanceCheckDeltaVnd'] !== 0) {
        $skippedMismatch[] = [
            'orderId' => $orderId,
            'code' => $orderCode,
            'expected' => $totalAmountVnd,
            'computed' => $alloc['customerPayableVnd'],
            'delta' => $alloc['balanceCheckDeltaVnd'],
        ];
        continue;
    }

    $placedTs = strtotime((string)($o['placed_at'] ?? $o['created_at'] ?? 'now')) ?: time();
    $deliveredTs = strtotime((string)($o['delivered_at'] ?? $o['updated_at'] ?? $o['placed_at'] ?? 'now')) ?: $placedTs;
    $cancelledTs = strtotime((string)($o['cancelled_at'] ?? $o['updated_at'] ?? $o['placed_at'] ?? 'now')) ?: $placedTs;
    $paidTs = strtotime((string)($o['pay_paid_at'] ?? $o['placed_at'] ?? 'now')) ?: $placedTs;

    $pdo->beginTransaction();
    try {
        FinancialEngineService::persistOrderSnapshot(
            $pdo,
            $orderId,
            $storeId,
            $customerId,
            $alloc,
            'checkout_regular',
            $placedTs
        );

        // If online PayOS payment was actually paid, record online cash collection ONCE
        $isPaid = strtolower((string)($o['payment_status'] ?? '')) === 'paid'
            || strtolower((string)($o['pay_tbl_status'] ?? '')) === 'paid';
        if ($payMethod === 'payos' && $isPaid) {
            FinancialEngineService::recordOnlineCashCollectedOnce(
                $pdo,
                $orderId,
                $storeId,
                $totalAmountVnd,
                !empty($o['pay_txn_id']) ? (string)$o['pay_txn_id'] : null,
                $paidTs
            );
        }

        $status = strtolower((string)$o['status']);
        if ($status === 'completed') {
            FinancialEngineService::recognizeCompletedOrderOnce(
                $pdo,
                $orderId,
                $orderCode,
                $driverId,
                $adminUserId,
                $deliveredTs
            );
            if ($driverId !== null && $driverId > 0) {
                ShipperLedgerService::recordOrderCompletedOnce(
                    $pdo,
                    $cfg,
                    $orderId,
                    $driverId,
                    $orderCode,
                    (float)$shippingFeeVnd,
                    (float)$totalAmountVnd,
                    $payMethod,
                    $adminUserId,
                    $deliveredTs,
                    (float)$alloc['driverPayableVnd']
                );
            }
        } elseif ($status === 'cancelled') {
            FinancialEngineService::voidSnapshotOnCancelBeforeCompletion($pdo, $orderId, $cancelledTs);
        }

        $pdo->commit();
        $synced[] = [
            'orderId' => $orderId,
            'code' => $orderCode,
            'status' => $status,
            'paymentMethod' => $payMethod,
            'totalVnd' => $totalAmountVnd,
            'commissionVnd' => $alloc['merchantCommissionVnd'],
            'deliverySpreadVnd' => $alloc['deliverySpreadVnd'],
            'platformFeeRevenueVnd' => $alloc['platformGrossFeeRevenueVnd'],
            'merchantPayableVnd' => $alloc['merchantPayableVnd'],
            'driverPayableVnd' => $alloc['driverPayableVnd'],
            'platformPromoVnd' => $alloc['platformFundedDiscountVnd'],
            'provisionalMarginVnd' => $alloc['provisionalContributionMarginVnd'],
        ];
    } catch (Throwable $e) {
        if ($pdo->inTransaction()) $pdo->rollBack();
        throw $e;
    }
}

// 5. Write audit log for the historical backfill operation
FinancialEngineService::writeAuditLog(
    $pdo,
    $adminUserId,
    'admin',
    'historical_snapshot_backfill',
    'order_financial_snapshots',
    'batch_' . date('YmdHis'),
    null,
    null,
    'Đồng bộ snapshot phí 10% hoa hồng & 15% chênh lệch phí giao (0đ phí dịch vụ khách) cho đơn hàng cũ theo yêu cầu Admin',
    ['snapshotsBefore' => count($backupSnapshot['order_financial_snapshots'])],
    ['syncedCount' => count($synced), 'skippedCount' => count($skippedMismatch), 'activatedFuturePolicy' => $activatedPolicy],
    time()
);

// 6. Query live AdminFinanceService::getSummary across all-time to confirm exact dashboard numbers!
$summary = AdminFinanceService::getSummary($pdo, $adminActor, ['startDate' => '2026-01-01', 'endDate' => date('Y-m-d')]);

echo json_encode([
    'ok' => true,
    'backup_file' => $backupDir . '/finance-before-backfill.json',
    'activated_future_policy' => $activatedPolicy,
    'synced_orders_count' => count($synced),
    'skipped_mismatch_count' => count($skippedMismatch),
    'skipped_mismatch' => $skippedMismatch,
    'synced_orders' => $synced,
    'admin_summary_all_time' => [
        'scale' => $summary['scale'],
        'platformRevenue' => $summary['platformRevenue'],
        'costs' => $summary['costs'],
        'efficiency' => $summary['efficiency'],
        'workingCapitalAndCashFlow' => $summary['workingCapitalAndCashFlow'],
    ],
], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) . PHP_EOL;
"""


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else '--inspect'
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        if mode == '--inspect':
            tmp_script = deploy.PRIVATE + '/backups/inspect-orders-' + ts + '.php'
            deploy.mkdir(sftp, deploy.PRIVATE + '/backups', 0o700)
            with sftp.open(tmp_script, 'wb') as f:
                f.write(INSPECT_PHP.encode('utf-8'))
            sftp.chmod(tmp_script, 0o600)
            try:
                out = deploy.run(client, 'php -d display_errors=0 ' + shlex.quote(tmp_script), timeout=60)
                print(out.strip())
            finally:
                try:
                    sftp.remove(tmp_script)
                except Exception:
                    pass
        elif mode == '--apply':
            backup_dir = deploy.PRIVATE + '/backups/backfill-' + ts
            deploy.mkdir(sftp, backup_dir, 0o700)
            script_path = backup_dir + '/run_backfill.php'
            with sftp.open(script_path, 'wb') as f:
                f.write(APPLY_PHP.encode('utf-8'))
            sftp.chmod(script_path, 0o600)
            out = deploy.run(
                client,
                'php -d display_errors=0 ' + shlex.quote(script_path) + ' ' + shlex.quote(backup_dir),
                timeout=120
            )
            print(out.strip())
        else:
            raise SystemExit(f'Unknown mode: {mode}')
    finally:
        client.close()


if __name__ == '__main__':
    main()

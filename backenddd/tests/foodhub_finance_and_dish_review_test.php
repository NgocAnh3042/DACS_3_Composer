<?php
declare(strict_types=1);

/**
 * FoodHub Dish Rating & Platform Financial Governance — Automated Acceptance Suite
 * Covers:
 *   - Part A: Completed-order dish rating eligibility, duplicate guard, moderation, and store arithmetic mean rating.
 *   - Part B: Mandatory Financial Scenarios #1 through #17 (exact VND math, AI==Regular parity, policy immutability,
 *     pending_payment exclusion, COD receivable vs cash, completion & webhook idempotency, cancel voiding,
 *     full/partial/capped refunds, unknown vs known gateway cost, shipper & merchant reconciliation/reversal,
 *     legacy_unallocated isolation, RBAC 403/redaction, daily==summary equality + CSV, quote policy change, boundaries).
 *   - Scenario #18 (2-process MySQL/MariaDB InnoDB transaction concurrency) is in foodhub_mysql_concurrency_test.php.
 */

date_default_timezone_set('Asia/Ho_Chi_Minh');

require_once dirname(__DIR__) . '/runtime.php';
require_once dirname(__DIR__) . '/domain/DomainException.php';
require_once dirname(__DIR__) . '/domain/DishOptionService.php';
require_once dirname(__DIR__) . '/domain/StoreHoursService.php';
require_once dirname(__DIR__) . '/domain/FinancialEngineService.php';
require_once dirname(__DIR__) . '/domain/MerchantSettlementService.php';
require_once dirname(__DIR__) . '/domain/AdminFinanceService.php';
require_once dirname(__DIR__) . '/domain/PaymentRefundService.php';
require_once dirname(__DIR__) . '/domain/ShipperLedgerService.php';
require_once dirname(__DIR__) . '/domain/OrderDomainService.php';
require_once dirname(__DIR__) . '/domain/OrderLifecycleService.php';
require_once dirname(__DIR__) . '/domain/ComplaintService.php';
require_once dirname(__DIR__) . '/domain/ReviewFavoriteService.php';
require_once dirname(__DIR__) . '/ai/MealAdvisor.php';
require_once dirname(__DIR__) . '/ai/MenuKnowledge.php';
require_once dirname(__DIR__) . '/ai/AiOrderDraftService.php';

if (!function_exists('notifyUser')) {
    function notifyUser(PDO $pdo, array $config, int $userId, ?int $orderId, string $type, string $title, string $message): void {
        $pdo->prepare('INSERT INTO notifications (user_id, type, title, body, related_order_id) VALUES (?, ?, ?, ?, ?)')
            ->execute([$userId, $type, $title, $message, $orderId]);
    }
}
if (!function_exists('notifyUsers')) {
    function notifyUsers(PDO $pdo, array $config, array $userIds, ?int $orderId, string $type, string $title, string $message): void {
        foreach ($userIds as $uid) {
            notifyUser($pdo, $config, (int)$uid, $orderId, $type, $title, $message);
        }
    }
}

$passed = 0;
function ok(bool $cond, string $label): void {
    global $passed;
    if (!$cond) {
        throw new RuntimeException("ASSERTION FAILED: $label");
    }
    $passed++;
}

function expectErr(callable $fn, int $http, ?string $code, string $label): FoodHubDomainException {
    global $passed;
    try {
        $fn();
    } catch (FoodHubDomainException $e) {
        if ($e->httpStatus !== $http) {
            throw new RuntimeException("$label — expected HTTP $http, got {$e->httpStatus} ({$e->errorCode}: {$e->getMessage()})");
        }
        if ($code !== null && $e->errorCode !== $code) {
            throw new RuntimeException("$label — expected code $code, got {$e->errorCode} ({$e->getMessage()})");
        }
        $passed++;
        return $e;
    }
    throw new RuntimeException("$label — expected error ($http, $code) but succeeded!");
}

function signWebhook(array $data, string $checksumKey): array {
    $sorted = $data;
    ksort($sorted, SORT_STRING);
    $pairs = [];
    foreach ($sorted as $k => $v) {
        if ($v === null) $v = '';
        elseif (is_bool($v)) $v = $v ? 'true' : 'false';
        $pairs[] = $k . '=' . $v;
    }
    return [
        'code' => '00',
        'desc' => 'success',
        'success' => true,
        'data' => $data,
        'signature' => hash_hmac('sha256', implode('&', $pairs), $checksumKey),
    ];
}

function buildFinanceTestDb(): PDO {
    $pdo = new PDO('sqlite::memory:');
    $pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
    $pdo->setAttribute(PDO::ATTR_DEFAULT_FETCH_MODE, PDO::FETCH_ASSOC);
    SchemaInspector::clearCache($pdo);

    $ddl = [
        "CREATE TABLE users (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            firebase_uid TEXT NOT NULL UNIQUE,
            name TEXT NOT NULL DEFAULT '',
            email TEXT NULL,
            phone TEXT NULL,
            address_line TEXT NULL,
            role TEXT NOT NULL DEFAULT 'customer',
            avatar_url TEXT NULL,
            status TEXT NOT NULL DEFAULT 'active',
            deleted_at TEXT NULL
        )",
        "CREATE TABLE user_addresses (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            label TEXT NOT NULL DEFAULT 'Nhà riêng',
            receiver_name TEXT NOT NULL,
            receiver_phone TEXT NOT NULL,
            address_line TEXT NOT NULL,
            ward TEXT NULL,
            district TEXT NULL,
            city TEXT NULL,
            latitude REAL NULL,
            longitude REAL NULL,
            is_default INTEGER NOT NULL DEFAULT 1,
            updated_at TEXT NULL
        )",
        "CREATE TABLE merchants (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            owner_user_id INTEGER NOT NULL,
            brand_name TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'active'
        )",
        "CREATE TABLE stores (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            merchant_id INTEGER NOT NULL,
            name TEXT NOT NULL,
            description TEXT NULL,
            address_line TEXT NULL,
            latitude REAL NULL,
            longitude REAL NULL,
            is_open INTEGER NOT NULL DEFAULT 1,
            closed_until TEXT NULL,
            closure_reason TEXT NULL,
            status TEXT NOT NULL DEFAULT 'active',
            rating_avg REAL NOT NULL DEFAULT 0,
            rating_count INTEGER NOT NULL DEFAULT 0,
            avg_prep_minutes INTEGER NULL DEFAULT 20,
            open_time TEXT NULL DEFAULT '00:00',
            close_time TEXT NULL DEFAULT '23:59',
            deleted_at TEXT NULL
        )",
        "CREATE TABLE store_staff (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            user_id INTEGER NOT NULL,
            staff_role TEXT NOT NULL DEFAULT 'owner',
            is_active INTEGER NOT NULL DEFAULT 1
        )",
        "CREATE TABLE menu_categories (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            name TEXT NOT NULL,
            is_active INTEGER NOT NULL DEFAULT 1
        )",
        "CREATE TABLE dishes (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            menu_category_id INTEGER NULL,
            name TEXT NOT NULL,
            description TEXT NULL,
            image_url TEXT NULL,
            price REAL NOT NULL,
            is_available INTEGER NOT NULL DEFAULT 1,
            stock_quantity INTEGER NULL,
            prep_minutes INTEGER NULL DEFAULT 15,
            rating_avg REAL NOT NULL DEFAULT 0,
            rating_count INTEGER NOT NULL DEFAULT 0,
            deleted_at TEXT NULL
        )",
        "CREATE TABLE option_groups (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            name TEXT NOT NULL,
            min_select INTEGER NOT NULL DEFAULT 0,
            max_select INTEGER NOT NULL DEFAULT 1
        )",
        "CREATE TABLE options (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            option_group_id INTEGER NOT NULL,
            name TEXT NOT NULL,
            extra_price REAL NOT NULL DEFAULT 0,
            is_available INTEGER NOT NULL DEFAULT 1,
            sort_order INTEGER NOT NULL DEFAULT 0
        )",
        "CREATE TABLE dish_option_groups (
            dish_id INTEGER NOT NULL,
            option_group_id INTEGER NOT NULL,
            sort_order INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY (dish_id, option_group_id)
        )",
        "CREATE TABLE vouchers (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NULL,
            funding_source TEXT NULL DEFAULT NULL,
            code TEXT NOT NULL UNIQUE,
            title TEXT NOT NULL,
            description TEXT NULL,
            discount_type TEXT NOT NULL,
            discount_value REAL NOT NULL,
            max_discount REAL NULL,
            min_order_amount REAL NOT NULL DEFAULT 0,
            usage_limit INTEGER NULL,
            used_count INTEGER NOT NULL DEFAULT 0,
            starts_at TEXT NULL,
            ends_at TEXT NULL,
            is_active INTEGER NOT NULL DEFAULT 1
        )",
        "CREATE TABLE orders (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            code TEXT NOT NULL UNIQUE,
            customer_id INTEGER NOT NULL,
            store_id INTEGER NOT NULL,
            status TEXT NOT NULL DEFAULT 'pending',
            receiver_name TEXT NOT NULL,
            receiver_phone TEXT NOT NULL,
            delivery_address TEXT NOT NULL,
            delivery_lat REAL NULL,
            delivery_lng REAL NULL,
            customer_note TEXT NULL,
            subtotal REAL NOT NULL,
            delivery_fee REAL NOT NULL DEFAULT 0,
            service_fee REAL NOT NULL DEFAULT 0,
            discount_amount REAL NOT NULL DEFAULT 0,
            total_amount REAL NOT NULL,
            payment_method TEXT NOT NULL,
            payment_status TEXT NOT NULL DEFAULT 'pending',
            scheduled_for TEXT NULL,
            prep_reminded_at TEXT NULL,
            dispatch_opened_at TEXT NULL,
            placed_at TEXT NULL,
            accepted_at TEXT NULL,
            ready_at TEXT NULL,
            picked_up_at TEXT NULL,
            delivered_at TEXT NULL,
            cancelled_at TEXT NULL,
            cancel_reason TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE order_items (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL,
            dish_id INTEGER NULL,
            dish_name TEXT NOT NULL,
            unit_price REAL NOT NULL,
            quantity INTEGER NOT NULL,
            line_total REAL NOT NULL,
            note TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE order_item_options (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_item_id INTEGER NOT NULL,
            option_id INTEGER NULL,
            option_name TEXT NOT NULL,
            extra_price REAL NOT NULL DEFAULT 0
        )",
        "CREATE TABLE order_status_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL,
            status TEXT NOT NULL,
            note TEXT NULL,
            actor_user_id INTEGER NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE order_vouchers (
            order_id INTEGER NOT NULL,
            voucher_id INTEGER NOT NULL,
            discount_amount REAL NOT NULL,
            voucher_state TEXT NOT NULL DEFAULT 'applied',
            restored_at TEXT NULL,
            PRIMARY KEY (order_id, voucher_id)
        )",
        "CREATE TABLE order_idempotency (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            idempotency_key TEXT NOT NULL,
            payload_hash TEXT NOT NULL,
            order_id INTEGER NULL,
            status TEXT NOT NULL DEFAULT 'processing',
            response_json TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (user_id, idempotency_key)
        )",
        "CREATE TABLE payments (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL,
            provider TEXT NOT NULL,
            method TEXT NOT NULL,
            payos_order_code INTEGER NULL,
            payment_link_id TEXT NULL,
            gateway_txn_id TEXT NULL,
            amount REAL NOT NULL,
            status TEXT NOT NULL DEFAULT 'pending',
            checkout_url TEXT NULL,
            paid_at TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE payment_webhook_events (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            payment_id INTEGER NULL,
            provider_event_id TEXT NULL UNIQUE,
            payload_hash TEXT NOT NULL,
            event_type TEXT NOT NULL,
            received_at TEXT NULL,
            processed_at TEXT NULL,
            process_status TEXT NOT NULL DEFAULT 'received'
        )",
        "CREATE TABLE refund_requests (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL,
            payment_id INTEGER NULL,
            customer_id INTEGER NOT NULL,
            requested_by_user_id INTEGER NULL,
            amount REAL NOT NULL,
            refund_scope TEXT NOT NULL DEFAULT 'full',
            merchant_borne_vnd INTEGER NOT NULL DEFAULT 0,
            platform_borne_vnd INTEGER NOT NULL DEFAULT 0,
            driver_borne_vnd INTEGER NOT NULL DEFAULT 0,
            commission_reversed_vnd INTEGER NOT NULL DEFAULT 0,
            service_fee_reversed_vnd INTEGER NOT NULL DEFAULT 0,
            reason TEXT NOT NULL,
            trigger_source TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'pending_review',
            refund_reference TEXT NULL,
            resolution_note TEXT NULL,
            processed_by_user_id INTEGER NULL,
            processed_at TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE refund_request_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            refund_request_id INTEGER NOT NULL,
            actor_user_id INTEGER NULL,
            from_status TEXT NULL,
            to_status TEXT NOT NULL,
            note TEXT NULL,
            reference_code TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE drivers (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL UNIQUE,
            work_status TEXT NOT NULL DEFAULT 'available',
            rating_avg REAL NOT NULL DEFAULT 0,
            completed_trips INTEGER NOT NULL DEFAULT 0,
            updated_at TEXT NULL
        )",
        "CREATE TABLE deliveries (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL UNIQUE,
            driver_id INTEGER NULL,
            status TEXT NOT NULL DEFAULT 'unassigned',
            delivery_fee REAL NOT NULL DEFAULT 0,
            driver_earning REAL NOT NULL DEFAULT 0,
            estimated_distance_km REAL NULL,
            route_distance_km REAL NULL,
            estimated_minutes INTEGER NULL,
            assigned_at TEXT NULL,
            accepted_at TEXT NULL,
            picked_up_at TEXT NULL,
            delivered_at TEXT NULL,
            otp_hash TEXT NULL,
            otp_expires_at TEXT NULL,
            otp_attempts INTEGER NOT NULL DEFAULT 0,
            otp_verified_at TEXT NULL,
            otp_override_reason TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE settlement_periods (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            driver_id INTEGER NOT NULL,
            period_code TEXT NOT NULL,
            period_start TEXT NOT NULL,
            period_end TEXT NOT NULL,
            gross_shipping_fee REAL NOT NULL DEFAULT 0,
            driver_earning REAL NOT NULL DEFAULT 0,
            cod_collected REAL NOT NULL DEFAULT 0,
            cod_remitted REAL NOT NULL DEFAULT 0,
            platform_payable REAL NOT NULL DEFAULT 0,
            driver_payable REAL NOT NULL DEFAULT 0,
            adjustment_amount REAL NOT NULL DEFAULT 0,
            status TEXT NOT NULL DEFAULT 'open',
            settled_by_user_id INTEGER NULL,
            settlement_reference TEXT NULL,
            note TEXT NULL,
            settled_at TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (driver_id, period_code)
        )",
        "CREATE TABLE driver_ledger_entries (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            driver_id INTEGER NOT NULL,
            order_id INTEGER NULL,
            settlement_period_id INTEGER NULL,
            idempotency_key TEXT NULL UNIQUE,
            payload_hash TEXT NULL,
            reversal_of_entry_id INTEGER NULL UNIQUE,
            entry_type TEXT NOT NULL,
            shipping_fee_paid_by_customer REAL NOT NULL DEFAULT 0,
            driver_earning_amount REAL NOT NULL DEFAULT 0,
            cod_collected_amount REAL NOT NULL DEFAULT 0,
            driver_payable_delta REAL NOT NULL DEFAULT 0,
            platform_payable_delta REAL NOT NULL DEFAULT 0,
            description TEXT NOT NULL,
            reference_code TEXT NULL,
            created_by_user_id INTEGER NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (order_id, entry_type)
        )",
        "CREATE TABLE reviews (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL UNIQUE,
            customer_id INTEGER NOT NULL,
            store_id INTEGER NOT NULL,
            driver_id INTEGER NULL,
            store_rating INTEGER NOT NULL,
            driver_rating INTEGER NULL,
            comment TEXT NULL,
            driver_comment TEXT NULL,
            images_json TEXT NULL,
            seller_reply TEXT NULL,
            seller_replied_at TEXT NULL,
            moderation_status TEXT NOT NULL DEFAULT 'visible',
            moderated_by_user_id INTEGER NULL,
            moderation_note TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE dish_reviews (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL,
            order_item_id INTEGER NULL,
            dish_id INTEGER NOT NULL,
            store_id INTEGER NOT NULL,
            customer_id INTEGER NOT NULL,
            rating INTEGER NOT NULL,
            comment TEXT NULL,
            images_json TEXT NULL,
            seller_reply TEXT NULL,
            seller_replied_at TEXT NULL,
            moderation_status TEXT NOT NULL DEFAULT 'visible',
            moderation_note TEXT NULL,
            moderated_by_user_id INTEGER NULL,
            moderated_at TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (order_id, dish_id)
        )",
        "CREATE TABLE notifications (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            type TEXT NOT NULL,
            title TEXT NOT NULL,
            body TEXT NOT NULL,
            related_order_id INTEGER NULL,
            is_read INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE activity_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            actor_user_id INTEGER NULL,
            store_id INTEGER NULL,
            type TEXT NOT NULL,
            title TEXT NOT NULL,
            description TEXT NULL,
            details TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE fee_policy_versions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            policy_code TEXT NOT NULL UNIQUE,
            title TEXT NOT NULL,
            commission_rate_bps INTEGER NOT NULL DEFAULT 0,
            customer_service_fee_vnd INTEGER NOT NULL DEFAULT 0,
            driver_payout_rate_bps INTEGER NOT NULL DEFAULT 8500,
            tax_mode TEXT NOT NULL DEFAULT 'none',
            tax_rate_bps INTEGER NOT NULL DEFAULT 0,
            rounding_mode TEXT NOT NULL DEFAULT 'HALF_UP_VND',
            status TEXT NOT NULL DEFAULT 'pending_approval',
            effective_from TEXT NOT NULL,
            effective_to TEXT NULL,
            change_reason TEXT NOT NULL,
            created_by_user_id INTEGER NULL,
            approved_by_user_id INTEGER NULL,
            approved_at TEXT NULL,
            is_locked INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE store_commission_agreements (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            agreement_code TEXT NOT NULL UNIQUE,
            commission_rate_bps INTEGER NOT NULL,
            custom_service_fee_vnd INTEGER NULL DEFAULT NULL,
            status TEXT NOT NULL DEFAULT 'pending_confirmation',
            effective_from TEXT NOT NULL,
            effective_to TEXT NULL,
            merchant_confirmed_by_user_id INTEGER NULL,
            merchant_confirmed_at TEXT NULL,
            admin_approved_by_user_id INTEGER NULL,
            admin_approved_at TEXT NULL,
            reason TEXT NOT NULL,
            is_locked INTEGER NOT NULL DEFAULT 0,
            created_by_user_id INTEGER NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE order_financial_snapshots (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NOT NULL UNIQUE,
            store_id INTEGER NOT NULL,
            customer_id INTEGER NOT NULL,
            snapshot_source TEXT NOT NULL DEFAULT 'checkout_regular',
            fee_policy_id INTEGER NULL,
            fee_policy_code TEXT NOT NULL,
            store_agreement_id INTEGER NULL,
            rounding_mode TEXT NOT NULL DEFAULT 'HALF_UP_VND',
            items_gross_vnd INTEGER NOT NULL,
            merchant_funded_item_discount_vnd INTEGER NOT NULL DEFAULT 0,
            merchant_funded_shipping_discount_vnd INTEGER NOT NULL DEFAULT 0,
            platform_item_discount_vnd INTEGER NOT NULL DEFAULT 0,
            platform_shipping_discount_vnd INTEGER NOT NULL DEFAULT 0,
            platform_service_fee_discount_vnd INTEGER NOT NULL DEFAULT 0,
            platform_funded_discount_vnd INTEGER NOT NULL DEFAULT 0,
            voucher_id INTEGER NULL,
            voucher_code TEXT NULL,
            voucher_funding_source TEXT NOT NULL DEFAULT 'none',
            commission_base_vnd INTEGER NOT NULL,
            commission_rate_bps INTEGER NOT NULL,
            merchant_commission_vnd INTEGER NOT NULL,
            merchant_other_deduction_vnd INTEGER NOT NULL DEFAULT 0,
            merchant_payable_vnd INTEGER NOT NULL,
            shipping_fee_gross_vnd INTEGER NOT NULL,
            driver_payout_rate_bps INTEGER NOT NULL,
            driver_payable_vnd INTEGER NOT NULL,
            delivery_spread_vnd INTEGER NOT NULL,
            customer_service_fee_gross_vnd INTEGER NOT NULL DEFAULT 0,
            tax_mode TEXT NOT NULL DEFAULT 'none',
            tax_rate_bps INTEGER NOT NULL DEFAULT 0,
            tax_amount_vnd INTEGER NOT NULL DEFAULT 0,
            customer_payable_vnd INTEGER NOT NULL,
            payment_method TEXT NOT NULL,
            payment_cost_status TEXT NOT NULL DEFAULT 'unknown',
            payment_processing_cost_vnd INTEGER NULL DEFAULT NULL,
            other_variable_cost_vnd INTEGER NOT NULL DEFAULT 0,
            provisional_contribution_margin_vnd INTEGER NOT NULL,
            final_contribution_margin_vnd INTEGER NULL DEFAULT NULL,
            balance_check_delta_vnd INTEGER NOT NULL DEFAULT 0,
            recognition_state TEXT NOT NULL DEFAULT 'quoted_obligation',
            locked_at TEXT NOT NULL,
            recognized_at TEXT NULL,
            voided_at TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE platform_financial_entries (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            event_key TEXT NOT NULL UNIQUE,
            idempotency_key TEXT NULL UNIQUE,
            payload_hash TEXT NULL,
            order_id INTEGER NULL,
            store_id INTEGER NULL,
            driver_id INTEGER NULL,
            refund_request_id INTEGER NULL,
            reversal_of_entry_id INTEGER NULL UNIQUE,
            entry_category TEXT NOT NULL,
            direction TEXT NOT NULL,
            amount_vnd INTEGER NOT NULL,
            signed_revenue_vnd INTEGER NOT NULL DEFAULT 0,
            signed_cost_vnd INTEGER NOT NULL DEFAULT 0,
            signed_cash_in_vnd INTEGER NOT NULL DEFAULT 0,
            signed_cash_out_vnd INTEGER NOT NULL DEFAULT 0,
            effective_at TEXT NOT NULL,
            reference_code TEXT NULL,
            description TEXT NOT NULL,
            created_by_user_id INTEGER NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE merchant_settlement_periods (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            period_code TEXT NOT NULL,
            period_start TEXT NOT NULL,
            period_end TEXT NOT NULL,
            items_gross_vnd INTEGER NOT NULL DEFAULT 0,
            merchant_discount_vnd INTEGER NOT NULL DEFAULT 0,
            commission_vnd INTEGER NOT NULL DEFAULT 0,
            refund_deduction_vnd INTEGER NOT NULL DEFAULT 0,
            adjustment_vnd INTEGER NOT NULL DEFAULT 0,
            net_payable_vnd INTEGER NOT NULL DEFAULT 0,
            paid_amount_vnd INTEGER NOT NULL DEFAULT 0,
            remaining_payable_vnd INTEGER NOT NULL DEFAULT 0,
            status TEXT NOT NULL DEFAULT 'open',
            closed_by_user_id INTEGER NULL,
            closed_at TEXT NULL,
            note TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (store_id, period_code)
        )",
        "CREATE TABLE merchant_ledger_entries (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            order_id INTEGER NULL,
            settlement_period_id INTEGER NULL,
            event_key TEXT NOT NULL UNIQUE,
            idempotency_key TEXT NULL UNIQUE,
            payload_hash TEXT NULL,
            reversal_of_entry_id INTEGER NULL UNIQUE,
            entry_type TEXT NOT NULL,
            items_gross_vnd INTEGER NOT NULL DEFAULT 0,
            merchant_discount_vnd INTEGER NOT NULL DEFAULT 0,
            commission_vnd INTEGER NOT NULL DEFAULT 0,
            payable_delta_vnd INTEGER NOT NULL,
            reference_code TEXT NULL,
            description TEXT NOT NULL,
            effective_at TEXT NOT NULL,
            created_by_user_id INTEGER NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE merchant_payouts (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            settlement_period_id INTEGER NOT NULL,
            idempotency_key TEXT NOT NULL UNIQUE,
            payload_hash TEXT NOT NULL,
            reversal_of_payout_id INTEGER NULL UNIQUE,
            amount_vnd INTEGER NOT NULL,
            payout_method TEXT NOT NULL DEFAULT 'bank_transfer_manual',
            reference_code TEXT NOT NULL,
            proof_note TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'recorded_paid',
            paid_at TEXT NOT NULL,
            recorded_by_user_id INTEGER NOT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )",
        "CREATE TABLE merchant_settlement_inquiries (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            settlement_period_id INTEGER NULL,
            order_id INTEGER NULL,
            created_by_user_id INTEGER NOT NULL,
            idempotency_key TEXT NULL,
            subject TEXT NOT NULL,
            message TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'open',
            admin_reply TEXT NULL,
            replied_by_user_id INTEGER NULL,
            replied_at TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (store_id, idempotency_key)
        )",
        "CREATE TABLE financial_audit_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            actor_user_id INTEGER NULL,
            actor_role TEXT NOT NULL,
            action_type TEXT NOT NULL,
            entity_type TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            store_id INTEGER NULL,
            order_id INTEGER NULL,
            reason TEXT NOT NULL,
            before_json TEXT NULL,
            after_json TEXT NULL,
            created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP
        )"
    ];
    foreach ($ddl as $sql) {
        $pdo->exec($sql);
    }

    FinancialEngineService::ensureSeedPolicies($pdo);
    return $pdo;
}

function fetchSnapshot(PDO $pdo, int $orderId): ?array {
    $st = $pdo->prepare('SELECT * FROM order_financial_snapshots WHERE order_id = ? LIMIT 1');
    $st->execute([$orderId]);
    $row = $st->fetch(PDO::FETCH_ASSOC);
    return $row ?: null;
}

$pdo = buildFinanceTestDb();
$config = [
    'delivery_fee' => 15000,
    'payos' => ['checksum_key' => 'test_checksum_secret_key_123456'],
];

// Seed Users (Admin, Customer 1, Customer 2, Seller 1, Seller 2, Driver 1)
$pdo->exec("INSERT INTO users (id, firebase_uid, name, phone, role) VALUES
    (1, 'uid_admin', 'Quản trị viên', '0900000001', 'admin'),
    (2, 'uid_cust1', 'Khách Hàng A', '0900000002', 'customer'),
    (3, 'uid_cust2', 'Khách Hàng B', '0900000003', 'customer'),
    (4, 'uid_seller1', 'Chủ Quán Phở', '0900000004', 'seller'),
    (5, 'uid_seller2', 'Chủ Quán Trà', '0900000005', 'seller'),
    (6, 'uid_driver1', 'Tài Xế Hùng', '0900000006', 'driver')");

$admin = ['id' => 1, 'name' => 'Quản trị viên', 'phone' => '0900000001', 'role' => 'admin', 'status' => 'active'];
$cust1 = ['id' => 2, 'name' => 'Khách Hàng A', 'phone' => '0900000002', 'role' => 'customer', 'status' => 'active'];
$cust2 = ['id' => 3, 'name' => 'Khách Hàng B', 'phone' => '0900000003', 'role' => 'customer', 'status' => 'active'];
$seller1 = ['id' => 4, 'name' => 'Chủ Quán Phở', 'phone' => '0900000004', 'role' => 'seller', 'status' => 'active'];
$seller2 = ['id' => 5, 'name' => 'Chủ Quán Trà', 'phone' => '0900000005', 'role' => 'seller', 'status' => 'active'];
$driver1 = ['id' => 6, 'name' => 'Tài Xế Hùng', 'phone' => '0900000006', 'role' => 'driver', 'status' => 'active'];

$pdo->exec("INSERT INTO drivers (id, user_id, work_status) VALUES (1, 6, 'available')");
$pdo->exec("INSERT INTO user_addresses (id, user_id, label, receiver_name, receiver_phone, address_line, latitude, longitude, is_default)
            VALUES (1, 2, 'Nhà riêng', 'Khách Hàng A', '0900000002', '123 Lê Lợi, Đà Nẵng', 16.0700, 108.2200, 1)");
$pdo->exec("INSERT INTO merchants (id, owner_user_id, brand_name) VALUES (1, 4, 'Phở Việt'), (2, 5, 'Trà Đào Phố')");
$pdo->exec("INSERT INTO stores (id, merchant_id, name, address_line, latitude, longitude, is_open) VALUES
    (1, 1, 'Phở Việt Gia Truyền', '10 Trần Phú', 16.0600, 108.2200, 1),
    (2, 2, 'Trà Đào Phố Cổ', '99 Nguyễn Văn Linh', 16.0420, 108.2200, 1)");
$pdo->exec("INSERT INTO store_staff (store_id, user_id, staff_role, is_active) VALUES (1, 4, 'owner', 1), (2, 5, 'owner', 1)");
$pdo->exec("INSERT INTO dishes (id, store_id, name, price, is_available) VALUES
    (101, 1, 'Phở Bò Đặc Biệt', 50000, 1),
    (102, 1, 'Quẩy Giòn Nóng', 15000, 1),
    (201, 2, 'Trà Đào Cam Sả', 35000, 1)");

$pdo->exec("INSERT INTO vouchers (id, store_id, funding_source, code, title, discount_type, discount_value, min_order_amount, is_active) VALUES
    (1, NULL, 'platform', 'FH5K', 'FoodHub giảm 5k', 'fixed', 5000, 50000, 1),
    (2, 1, 'merchant', 'QUAN10K', 'Quán giảm 10k', 'fixed', 10000, 50000, 1),
    (3, NULL, 'platform', 'BIG200K', 'Siêu voucher 200k', 'fixed', 200000, 10000, 1)");

function completeOrderWithDriver(PDO $pdo, array $config, int $orderId, array $seller, array $driver): void {
    OrderLifecycleService::transitionOrder($pdo, $config, $seller, $orderId, ['status' => 'PROCESSING']);
    OrderLifecycleService::transitionOrder($pdo, $config, $seller, $orderId, ['status' => 'ACCEPTED']);
    OrderLifecycleService::acceptDelivery($pdo, $config, $driver, $orderId);
    OrderLifecycleService::transitionOrder($pdo, $config, $driver, $orderId, ['status' => 'SHIPPING']);
    $pdo->prepare("UPDATE deliveries SET otp_hash = NULL WHERE order_id = ?")->execute([$orderId]);
    OrderLifecycleService::transitionOrder($pdo, $config, $driver, $orderId, ['status' => 'COMPLETED']);
}

// =========================================================================
// SCENARIO 1: Exact Acceptance Math Verification (Section 13 #1)
// =========================================================================
$stdPolicyStruct = [
    'feePolicyId' => 2,
    'feePolicyCode' => 'FH_STD_2026_V1',
    'storeAgreementId' => null,
    'commissionRateBps' => 1000,
    'customerServiceFeeVnd' => 2000,
    'driverPayoutRateBps' => 8500,
    'taxMode' => 'none',
    'taxRateBps' => 0,
    'roundingMode' => 'HALF_UP_VND',
];

$exactBreakdown = FinancialEngineService::computeOrderAllocation(
    itemsGrossVnd: 100000,
    shippingFeeGrossVnd: 20000,
    policy: $stdPolicyStruct,
    paymentMethod: 'payos',
    voucherRow: null,
    explicitMerchantItemDiscountVnd: 10000,
    explicitPlatformDiscountVnd: 5000,
    knownPaymentProcessingCostVnd: null
);
ok($exactBreakdown['commissionBaseVnd'] === 90000, 'Exact #1: commissionBase == 90.000');
ok($exactBreakdown['merchantCommissionVnd'] === 9000, 'Exact #1: merchantCommission == 9.000');
ok($exactBreakdown['merchantPayableVnd'] === 81000, 'Exact #1: merchantPayable == 81.000');
ok($exactBreakdown['driverPayableVnd'] === 17000, 'Exact #1: driverPayable == 17.000');
ok($exactBreakdown['deliverySpreadVnd'] === 3000, 'Exact #1: deliverySpread == 3.000');
ok($exactBreakdown['customerServiceFeeGrossVnd'] === 2000, 'Exact #1: serviceFee == 2.000');
ok($exactBreakdown['customerPayableVnd'] === 107000, 'Exact #1: customerPayable == 107.000');
ok($exactBreakdown['platformGrossFeeRevenueVnd'] === 14000, 'Exact #1: platformGrossFee == 14.000');
ok($exactBreakdown['provisionalContributionMarginVnd'] === 9000, 'Exact #1: provisionalMargin == 9.000');
ok($exactBreakdown['finalContributionMarginVnd'] === null, 'Exact #1: finalMargin null while online gateway cost unknown');
ok($exactBreakdown['balanceCheckDeltaVnd'] === 0, 'Exact #1: balanceCheckDeltaVnd == 0');

$withKnownCost = FinancialEngineService::computeOrderAllocation(
    itemsGrossVnd: 100000,
    shippingFeeGrossVnd: 20000,
    policy: $stdPolicyStruct,
    paymentMethod: 'payos',
    voucherRow: null,
    explicitMerchantItemDiscountVnd: 10000,
    explicitPlatformDiscountVnd: 5000,
    knownPaymentProcessingCostVnd: 1000
);
ok($withKnownCost['finalContributionMarginVnd'] === 8000, 'Exact #1: finalMargin == 8.000 when paymentProcessingCost == 1.000');

// Verify safe default policy (`BASELINE_NO_FEE` active, `FH_STD_2026_V1` pending_approval) before Admin activates fees!
$defaultEff = FinancialEngineService::resolveEffectivePolicy($pdo, 1);
ok($defaultEff['feePolicyCode'] === 'BASELINE_NO_FEE' && $defaultEff['commissionRateBps'] === 0 && $defaultEff['customerServiceFeeVnd'] === 0, 'Safe production default is 0% commission & 0đ service fee until Admin approves');

$policiesBefore = AdminFinanceService::listFeePolicies($pdo, $admin);
ok(count($policiesBefore) === 2, 'Seeded 2 fee policy versions');
$activatedPol = AdminFinanceService::activateFeePolicy($pdo, $admin, 2, ['reason' => 'Phê duyệt chính sách phí chuẩn đợt 1']);
ok($activatedPol['status'] === 'ACTIVE' && $activatedPol['policyCode'] === 'FH_STD_2026_V1', 'FH_STD_2026_V1 activated');

// =========================================================================
// SCENARIO 2: Regular Checkout == AI Checkout Parity
// =========================================================================
$regQuote = OrderDomainService::quoteOrder($pdo, $config, $cust1, [
    'restaurantId' => 1,
    'customerLat' => 16.0700,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'appliedPromotionId' => 1, // FH5K (platform funded 5.000đ)
    'items' => [['dishId' => 101, 'quantity' => 2]], // 100.000đ
]);
ok($regQuote['itemsGrossVnd'] === 100000, 'Regular quote itemsGross == 100.000');
ok($regQuote['serviceFeeVnd'] === 2000, 'Regular quote serviceFee == 2.000');
ok($regQuote['platformDiscountVnd'] === 5000 && $regQuote['merchantDiscountVnd'] === 0, 'Regular quote platform discount == 5.000');
ok($regQuote['totalVnd'] === (100000 + $regQuote['shippingFeeVnd'] + 2000 - 5000), 'Regular quote totalVnd matches formula');

$draft = AiOrderDraftService::getOrCreateDraft($pdo, 2, 'conv_parity_1');
$draftUid = (string)$draft['draftId'];
AiOrderDraftService::addOrUpdateItem($pdo, 2, $draftUid, 101, 2);
AiOrderDraftService::setDraftAddress($pdo, 2, $draftUid, 1);
AiOrderDraftService::setDraftVoucher($pdo, 2, $draftUid, 'FH5K', false);
AiOrderDraftService::setDraftPaymentMethod($pdo, 2, $draftUid, 'cash');
$aiBuilt = AiOrderDraftService::buildAndPersistQuote($pdo, $config, 2, $draftUid);
$aiQuote = $aiBuilt['quote'];
ok($aiQuote['subtotal'] === $regQuote['itemsGrossVnd'], 'AI == Regular subtotal');
ok($aiQuote['deliveryFee'] === $regQuote['shippingFeeVnd'], 'AI == Regular deliveryFee');
ok($aiQuote['serviceFee'] === $regQuote['serviceFeeVnd'], 'AI == Regular serviceFee');
ok($aiQuote['discount'] === $regQuote['discountVnd'], 'AI == Regular discount');
ok($aiQuote['total'] === $regQuote['totalVnd'], 'AI == Regular total payable');

$regCreated = OrderDomainService::createOrder($pdo, $config, $cust1, [
    'idempotencyKey' => 'idem_reg_1',
    'restaurantId' => 1,
    'customerName' => 'Khách Hàng A',
    'customerPhone' => '0900000002',
    'customerAddress' => '123 Lê Lợi, Đà Nẵng',
    'customerLat' => 16.0700,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'appliedPromotionId' => 1,
    'expectedTotal' => $regQuote['totalVnd'],
    'expectedPolicyCode' => 'FH_STD_2026_V1',
    'items' => [['dishId' => 101, 'quantity' => 2]],
]);
$regOrderId = (int)$regCreated['id'];

$aiSubmit = AiOrderDraftService::submitConfirmedOrder(
    $pdo,
    $config,
    $cust1,
    $draftUid,
    (string)$aiQuote['quoteId'],
    (string)$aiQuote['confirmationToken'],
    'idem_ai_1',
    (int)$aiQuote['total']
);
ok($aiSubmit['ok'] === true, 'AI order submitted successfully');
$aiOrderId = (int)$aiSubmit['order']['id'];

$snapReg = fetchSnapshot($pdo, $regOrderId);
$snapAi = fetchSnapshot($pdo, $aiOrderId);
ok($snapReg !== null && $snapAi !== null, 'Both regular and AI orders persisted financial snapshots');
foreach (['items_gross_vnd', 'merchant_commission_vnd', 'merchant_payable_vnd', 'shipping_fee_gross_vnd', 'driver_payable_vnd', 'delivery_spread_vnd', 'customer_service_fee_gross_vnd', 'customer_payable_vnd', 'provisional_contribution_margin_vnd'] as $col) {
    ok((int)$snapReg[$col] === (int)$snapAi[$col], "Regular vs AI snapshot parity on $col");
}

// =========================================================================
// PART A: Completed-Order Dish Rating & Store Arithmetic Mean Star Rating
// =========================================================================
expectErr(
    fn() => ReviewFavoriteService::createDishReview($pdo, $cust1, 101, ['orderId' => $regOrderId, 'rating' => 5, 'comment' => 'Chưa giao mà chấm']),
    409,
    'ORDER_NOT_COMPLETED',
    'Dish review blocked while order is PENDING'
);

completeOrderWithDriver($pdo, $config, $regOrderId, $seller1, $driver1);
completeOrderWithDriver($pdo, $config, $aiOrderId, $seller1, $driver1);

expectErr(
    fn() => ReviewFavoriteService::createDishReview($pdo, $cust2, 101, ['orderId' => $regOrderId, 'rating' => 5]),
    403,
    null,
    'Dish review blocked for non-owner customer'
);

expectErr(
    fn() => ReviewFavoriteService::createDishReview($pdo, $cust1, 102, ['orderId' => $regOrderId, 'rating' => 5]),
    422,
    'DISH_NOT_IN_ORDER',
    'Dish review blocked when dish was not ordered in that order'
);

$eligBefore = ReviewFavoriteService::getDishReviewsAndEligibility($pdo, $cust1, 101);
ok($eligBefore['canReview'] === true && count($eligBefore['eligibleOrders']) === 2, 'Customer has 2 completed orders eligible for dish 101');

$rev1 = ReviewFavoriteService::createDishReview($pdo, $cust1, 101, ['orderId' => $regOrderId, 'rating' => 5, 'comment' => 'Phở đậm đà nóng hổi']);
$dish101After1 = $pdo->query('SELECT rating_avg, rating_count FROM dishes WHERE id = 101')->fetch();
$store1After1 = $pdo->query('SELECT rating_avg, rating_count FROM stores WHERE id = 1')->fetch();
ok((float)$dish101After1['rating_avg'] == 5.0 && (int)$dish101After1['rating_count'] === 1 && (float)$store1After1['rating_avg'] == 5.0, 'First dish review sets dish=5.0, store=5.0');

expectErr(
    fn() => ReviewFavoriteService::createDishReview($pdo, $cust1, 101, ['orderId' => $regOrderId, 'rating' => 4]),
    409,
    null,
    'Duplicate dish review on same order blocked'
);

$rev2 = ReviewFavoriteService::createDishReview($pdo, $cust1, 101, ['orderId' => $aiOrderId, 'rating' => 3, 'comment' => 'Hơi ít hành']);
$dish101After2 = $pdo->query('SELECT rating_avg, rating_count FROM dishes WHERE id = 101')->fetch();
ok(abs((float)$dish101After2['rating_avg'] - 4.0) < 0.001 && (int)$dish101After2['rating_count'] === 2, 'Dish 101 average = 4.0 across 2 completed orders');

$ord3 = OrderDomainService::createOrder($pdo, $config, $cust2, [
    'idempotencyKey' => 'idem_cust2_d102_1',
    'restaurantId' => 1,
    'customerName' => 'Khách B',
    'customerPhone' => '0900000003',
    'customerAddress' => '50 Bạch Đằng',
    'customerLat' => 16.0650,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'items' => [['dishId' => 102, 'quantity' => 2]],
]);
completeOrderWithDriver($pdo, $config, (int)$ord3['id'], $seller1, $driver1);
ReviewFavoriteService::createDishReview($pdo, $cust2, 102, ['orderId' => (int)$ord3['id'], 'rating' => 4, 'comment' => 'Quẩy giòn']);

$ord4 = OrderDomainService::createOrder($pdo, $config, $cust2, [
    'idempotencyKey' => 'idem_cust2_d102_2',
    'restaurantId' => 1,
    'customerName' => 'Khách B',
    'customerPhone' => '0900000003',
    'customerAddress' => '50 Bạch Đằng',
    'customerLat' => 16.0650,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'items' => [['dishId' => 102, 'quantity' => 2]],
]);
completeOrderWithDriver($pdo, $config, (int)$ord4['id'], $seller1, $driver1);
ReviewFavoriteService::createDishReview($pdo, $cust2, 102, ['orderId' => (int)$ord4['id'], 'rating' => 5, 'comment' => 'Rất ngon']);

$dish102After = $pdo->query('SELECT rating_avg, rating_count FROM dishes WHERE id = 102')->fetch();
$store1After4 = $pdo->query('SELECT rating_avg, rating_count FROM stores WHERE id = 1')->fetch();
ok(abs((float)$dish102After['rating_avg'] - 4.5) < 0.001 && (int)$dish102After['rating_count'] === 2, 'Dish 102 average = (4+5)/2 = 4.5');
ok(abs((float)$store1After4['rating_avg'] - 4.25) < 0.01 && (int)$store1After4['rating_count'] === 4, 'Store 1 rating_avg = exact arithmetic mean (5+3+4+5)/4 = 4.25');

// Admin hides review #2 (`rating=3`) -> remaining visible ratings = [5, 4, 5] -> store mean = 14/3 = 4.67!
ReviewFavoriteService::updateReview($pdo, $admin, (int)$rev2['id'], ['reviewType' => 'DISH', 'moderationStatus' => 'hidden', 'moderationNote' => 'Spam']);
$storeRowAfterHide = $pdo->query('SELECT rating_avg, rating_count FROM stores WHERE id = 1')->fetch();
ok(abs((float)$storeRowAfterHide['rating_avg'] - 4.67) < 0.01 && (int)$storeRowAfterHide['rating_count'] === 3, 'Hiding review updates store arithmetic mean to 4.67 (count=3)');
ReviewFavoriteService::updateReview($pdo, $admin, (int)$rev2['id'], ['reviewType' => 'DISH', 'moderationStatus' => 'visible', 'moderationNote' => 'Khôi phục']);

// =========================================================================
// SCENARIO 3 & 16: Policy Immutability + Unconfirmed Store Agreement + Quote Invalidation
// =========================================================================
expectErr(
    fn() => AdminFinanceService::createFeePolicy($pdo, $admin, [
        'policyCode' => 'FH_STD_2026_V1',
        'title' => 'Trùng mã',
        'commissionRateBps' => 1000,
        'customerServiceFeeVnd' => 2000,
        'changeReason' => 'Ghi đè mã đã khóa',
    ]),
    409,
    'POLICY_CODE_EXISTS',
    'Duplicate policy code rejected'
);

$agCreated = AdminFinanceService::createStoreAgreement($pdo, $admin, 1, [
    'commissionRateBps' => 500,
    'agreementCode' => 'HD_PV_01',
    'reason' => 'Ưu đãi đối tác chiến lược',
]);
$polWhilePending = FinancialEngineService::resolveEffectivePolicy($pdo, 1);
ok((int)$polWhilePending['commissionRateBps'] === 1000, 'Pending store agreement does NOT deduct or alter commission before confirmation');

AdminFinanceService::confirmStoreAgreement($pdo, $admin, (int)$agCreated['id'], ['reason' => 'Đã ký phụ lục hợp đồng']);
$polAfterConfirm = FinancialEngineService::resolveEffectivePolicy($pdo, 1);
ok((int)$polAfterConfirm['commissionRateBps'] === 500, 'Confirmed store agreement applies 5% commission to future orders');
$snapRegCheck = fetchSnapshot($pdo, $regOrderId);
ok((int)$snapRegCheck['commission_rate_bps'] === 1000 && (int)$snapRegCheck['merchant_commission_vnd'] === 10000, 'Old order snapshot remains immutable at 10%');

// Scenario #16: Quote fetched under FH_STD_2026_V1 (`2.000đ` service fee), then Admin activates `FH_V2_FEE_4K` (`4.000đ`) -> `createOrder` rejects stale `expectedTotal` / `expectedPolicyCode`!
$preChangeQuote = OrderDomainService::quoteOrder($pdo, $config, $cust1, [
    'restaurantId' => 2,
    'customerLat' => 16.0700,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'items' => [['dishId' => 201, 'quantity' => 2]],
]);
$polV2 = AdminFinanceService::createFeePolicy($pdo, $admin, [
    'policyCode' => 'FH_V2_FEE_4K',
    'title' => 'Phí dịch vụ 4.000đ',
    'commissionRateBps' => 1000,
    'customerServiceFeeVnd' => 4000,
    'driverPayoutRateBps' => 8500,
    'activateImmediately' => true,
    'changeReason' => 'Điều chỉnh phí dịch vụ giờ cao điểm',
]);
ok($polV2['status'] === 'ACTIVE', 'Activated FH_V2_FEE_4K');

expectErr(
    fn() => OrderDomainService::createOrder($pdo, $config, $cust1, [
        'idempotencyKey' => 'idem_stale_pol',
        'restaurantId' => 2,
        'customerName' => 'Khách A',
        'customerPhone' => '0900000002',
        'customerAddress' => '123 Lê Lợi',
        'customerLat' => 16.0700,
        'customerLng' => 108.2200,
        'paymentMethod' => 'CASH',
        'expectedTotal' => $preChangeQuote['totalVnd'],
        'expectedPolicyCode' => $preChangeQuote['feePolicyCode'],
        'items' => [['dishId' => 201, 'quantity' => 2]],
    ]),
    409,
    'PRICE_CHANGED',
    'Checkout rejects stale quote when fee policy changed before confirmation'
);

// Historical superseded policy (`FH_STD_2026_V1`) cannot be reactivated directly (`409 HISTORICAL_POLICY_IMMUTABLE`)
expectErr(
    fn() => AdminFinanceService::activateFeePolicy($pdo, $admin, 2, ['reason' => 'Thử bật lại bản đã đóng']),
    409,
    'HISTORICAL_POLICY_IMMUTABLE',
    'Superseded policy cannot be reopened directly'
);

$polStdB = AdminFinanceService::createFeePolicy($pdo, $admin, [
    'policyCode' => 'FH_STD_2026_V1B',
    'title' => 'Chuẩn 10% + 2.000đ',
    'commissionRateBps' => 1000,
    'customerServiceFeeVnd' => 2000,
    'driverPayoutRateBps' => 8500,
    'activateImmediately' => true,
    'changeReason' => 'Khôi phục mức chuẩn 2.000đ',
]);
ok($polStdB['status'] === 'ACTIVE', 'Created and activated FH_STD_2026_V1B');

// =========================================================================
// SCENARIO 4, 6, 7, 8, 9, 10: Online Pending, Webhook Idempotency, Unknown Gateway Cost, Cancel, Full & Partial Refund
// =========================================================================
$today = date('Y-m-d');
$sumBeforeOnline = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $today, 'endDate' => $today]);
$revBeforeOnline = $sumBeforeOnline['platformRevenue']['netPlatformFeeRevenueVnd'];

$onlineOrd = OrderDomainService::createOrder($pdo, $config, $cust1, [
    'idempotencyKey' => 'idem_online_1',
    'restaurantId' => 2,
    'customerName' => 'Khách A',
    'customerPhone' => '0900000002',
    'customerAddress' => '123 Lê Lợi',
    'customerLat' => 16.0700,
    'customerLng' => 108.2200,
    'paymentMethod' => 'ONLINE',
    'items' => [['dishId' => 201, 'quantity' => 2]],
]);
$onlineOrderId = (int)$onlineOrd['id'];

$sumDuringPending = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $today, 'endDate' => $today]);
ok($sumDuringPending['platformRevenue']['netPlatformFeeRevenueVnd'] === $revBeforeOnline, 'Pending payment order is NOT recognized in fee revenue');

$payRow = $pdo->query("SELECT id, amount FROM payments WHERE order_id = $onlineOrderId")->fetch();
$payosCode = 880001;
$pdo->prepare('UPDATE payments SET payos_order_code = ?, payment_link_id = ? WHERE id = ?')->execute([$payosCode, 'plink_880001', $payRow['id']]);
$whPayload = signWebhook([
    'orderCode' => $payosCode,
    'amount' => (int)round((float)$payRow['amount']),
    'code' => '00',
    'desc' => 'success',
    'paymentLinkId' => 'plink_880001',
    'reference' => 'FT_PAYOS_880001',
], $config['payos']['checksum_key']);

$whRes1 = PaymentRefundService::handlePayosWebhook($pdo, $config, $whPayload);
$whRes2 = PaymentRefundService::handlePayosWebhook($pdo, $config, $whPayload);
ok(($whRes1['ok'] ?? false) === true && ($whRes2['duplicate'] ?? false) === true, 'Duplicate PayOS webhook handled idempotently');
$cashEntriesCount = (int)$pdo->query("SELECT COUNT(*) FROM platform_financial_entries WHERE order_id = $onlineOrderId AND entry_category = 'cash_collected_online'")->fetchColumn();
ok($cashEntriesCount === 1, 'Online cash collected recorded ONCE despite duplicate webhook');

// Complete online order + test duplicate completion idempotency
completeOrderWithDriver($pdo, $config, $onlineOrderId, $seller2, $driver1);
$pdo->beginTransaction();
FinancialEngineService::recognizeCompletedOrderOnce($pdo, $onlineOrderId, (string)($onlineOrd['code'] ?? 'ORD5'), 1);
$pdo->commit();
$commEntriesCount = (int)$pdo->query("SELECT COUNT(*) FROM platform_financial_entries WHERE order_id = $onlineOrderId AND entry_category = 'merchant_commission_rev'")->fetchColumn();
ok($commEntriesCount === 1, 'Duplicate completion call does NOT duplicate commission entries');

// Scenario #10: Unknown payment processing cost -> `finalContributionMarginVnd` MUST be NULL!
$sumWithUnknownCost = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $today, 'endDate' => $today]);
ok($sumWithUnknownCost['efficiency']['unknownPaymentCostOrderCount'] === 1, 'Dashboard reports 1 online order with unknown gateway cost');
ok($sumWithUnknownCost['efficiency']['finalContributionMarginVnd'] === null, 'Dashboard finalContributionMarginVnd is null when any order has unknown payment cost');

$updatedSnap = FinancialEngineService::updateOrderPaymentProcessingCost($pdo, $admin, $onlineOrderId, 1500, 'Đối soát sao kê PayOS');
ok($updatedSnap['paymentCostStatus'] === 'KNOWN' && $updatedSnap['paymentProcessingCostVnd'] === 1500, 'Gateway cost updated to KNOWN 1.500đ');
$sumAfterKnownCost = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $today, 'endDate' => $today]);
ok($sumAfterKnownCost['efficiency']['unknownPaymentCostOrderCount'] === 0 && $sumAfterKnownCost['efficiency']['finalContributionMarginVnd'] !== null, 'Final contribution margin unlocked after reconciling gateway cost');

// Scenario #9: Partial refund (`20.000đ` merchant fault) + Over-refund blocked!
expectErr(
    fn() => PaymentRefundService::createManualRefundRequest($pdo, $cust1, [
        'orderId' => $onlineOrderId,
        'amount' => 9999999,
        'reason' => 'Yêu cầu hoàn vượt mức đã thu',
    ]),
    422,
    'REFUND_EXCEEDS_PAID_AMOUNT',
    'Refund exceeding paid amount is blocked'
);

$refCreated = PaymentRefundService::createManualRefundRequest($pdo, $cust1, [
    'orderId' => $onlineOrderId,
    'amount' => 20000,
    'reason' => 'Trà đào bị đổ 1 ly',
]);
$refReqId = (int)$refCreated['id'];

PaymentRefundService::processRefundRequest($pdo, $config, $admin, $refReqId, [
    'status' => 'REFUNDED',
    'amount' => 20000,
    'bearer' => 'merchant',
    'refundScope' => 'partial',
    'refundReference' => 'UNC_PARTIAL_20K',
    'note' => 'Hoàn 1 phần do quán đóng gói hở nắp',
]);
$refCashRows = (int)$pdo->query("SELECT COUNT(*) FROM platform_financial_entries WHERE refund_request_id = $refReqId AND entry_category = 'cash_paid_refund'")->fetchColumn();
ok($refCashRows === 1, 'Verified refund recorded cash_paid_refund entry');

// Scenario #8: Cancel order BEFORE completion -> snapshot voided (`voided_cancelled`), zero fee/payable!
$cancelOrd = OrderDomainService::createOrder($pdo, $config, $cust1, [
    'idempotencyKey' => 'idem_cancel_1',
    'restaurantId' => 2,
    'customerName' => 'Khách A',
    'customerPhone' => '0900000002',
    'customerAddress' => '123 Lê Lợi',
    'customerLat' => 16.0700,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'items' => [['dishId' => 201, 'quantity' => 1]],
]);
$cancelOrderId = (int)$cancelOrd['id'];
OrderLifecycleService::transitionOrder($pdo, $config, $cust1, $cancelOrderId, ['status' => 'CANCELLED', 'cancelReason' => 'Đổi ý']);
$snapCancelled = fetchSnapshot($pdo, $cancelOrderId);
ok($snapCancelled['recognition_state'] === 'voided_cancelled', 'Cancelled order snapshot marked voided_cancelled');
$cancelledEntries = (int)$pdo->query("SELECT COUNT(*) FROM platform_financial_entries WHERE order_id = $cancelOrderId")->fetchColumn();
ok($cancelledEntries === 0, 'Cancelled-before-completion order creates 0 platform financial entries');

// =========================================================================
// SCENARIO 5, 11, 12: COD Receivable vs Cash + Shipper & Merchant Reconciliation, Partial Payout & Reversal
// =========================================================================
$drvReportBefore = ShipperLedgerService::getDriverLedgerReport($pdo, $admin, 1);
$codReceivableBefore = (int)round($drvReportBefore['summary']['driverPayableToPlatform']);
ok($codReceivableBefore > 0, 'Completed COD orders created positive COD receivable held by shipper');

$remit1 = ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
    'idempotencyKey' => 'drv_remit_50k',
    'driverId' => 1,
    'action' => 'remit_cod',
    'amount' => 50000,
    'referenceCode' => 'PT_COD_001',
    'note' => 'Nộp tiền mặt COD ca sáng',
]);
$remitReplay = ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
    'idempotencyKey' => 'drv_remit_50k',
    'driverId' => 1,
    'action' => 'remit_cod',
    'amount' => 50000,
    'referenceCode' => 'PT_COD_001',
    'note' => 'Nộp tiền mặt COD ca sáng',
]);
ok($remit1['idempotentReplay'] === false && $remitReplay['idempotentReplay'] === true && $remit1['id'] === $remitReplay['id'], 'Duplicate COD remittance with same idempotencyKey is idempotent');

expectErr(
    fn() => ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
        'idempotencyKey' => 'drv_remit_50k',
        'driverId' => 1,
        'action' => 'remit_cod',
        'amount' => 60000,
        'referenceCode' => 'PT_COD_001',
        'note' => 'Nộp tiền mặt COD ca sáng',
    ]),
    409,
    'IDEMPOTENCY_PAYLOAD_MISMATCH',
    'Same idempotencyKey with different amount rejected'
);

expectErr(
    fn() => ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
        'idempotencyKey' => 'drv_remit_too_much',
        'driverId' => 1,
        'action' => 'remit_cod',
        'amount' => 99999999,
        'referenceCode' => 'PT_OVER',
        'note' => 'Nộp vượt công nợ',
    ]),
    409,
    'OVERPAYMENT_BLOCKED',
    'Remitting more COD than owed is blocked'
);

// Reverse driver ledger entry -> restores COD balance cleanly, and reversing twice is blocked!
ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
    'idempotencyKey' => 'drv_rev_1',
    'driverId' => 1,
    'action' => 'reversal',
    'reversalOfEntryId' => (int)$remit1['id'],
    'referenceCode' => 'REV_COD_001',
    'note' => 'Nhập nhầm mệnh giá phiếu thu',
]);
$drvReportAfterRev = ShipperLedgerService::getDriverLedgerReport($pdo, $admin, 1);
ok((int)round($drvReportAfterRev['summary']['driverPayableToPlatform']) === $codReceivableBefore, 'Driver ledger reversal restored exact COD receivable balance');

expectErr(
    fn() => ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
        'idempotencyKey' => 'drv_rev_2_dup',
        'driverId' => 1,
        'action' => 'reversal',
        'reversalOfEntryId' => (int)$remit1['id'],
        'referenceCode' => 'REV_COD_002',
        'note' => 'Đảo lần 2',
    ]),
    409,
    'ENTRY_ALREADY_REVERSED',
    'Reversing an already reversed driver ledger entry is blocked'
);

// Merchant Settlement Period Close -> status MUST be `CLOSED_PENDING_PAYOUT` (NEVER auto-marked `PAID`!)
$closedPer = MerchantSettlementService::createOrCloseSettlementPeriod($pdo, $admin, [
    'storeId' => 1,
    'note' => 'Chốt kỳ ngày hôm nay',
]);
ok($closedPer['status'] === 'CLOSED_PENDING_PAYOUT' && $closedPer['paidAmountVnd'] === 0 && $closedPer['remainingPayableVnd'] === $closedPer['netPayableVnd'], 'Closed period starts as CLOSED_PENDING_PAYOUT with 0 paid');
$periodId = (int)$closedPer['periodId'];
$netStore1 = (int)$closedPer['netPayableVnd'];
ok($netStore1 > 50000, 'Store 1 has positive net payable');

// Partial payout (`30.000đ`) -> status becomes `PARTIALLY_PAID`
$mpay1 = MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $periodId, [
    'idempotencyKey' => 'mpay_store1_part1',
    'amountVnd' => 30000,
    'referenceCode' => 'UNC_VCB_001',
    'note' => 'Tạm ứng đợt 1',
]);
ok($mpay1['periodStatus'] === 'PARTIALLY_PAID' && $mpay1['paidAmountVnd'] === 30000 && $mpay1['remainingPayableVnd'] === ($netStore1 - 30000), 'Partial merchant payout sets PARTIALLY_PAID');

// Idempotent replay of merchant payout
$mpay1Replay = MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $periodId, [
    'idempotencyKey' => 'mpay_store1_part1',
    'amountVnd' => 30000,
    'referenceCode' => 'UNC_VCB_001',
    'note' => 'Tạm ứng đợt 1',
]);
ok($mpay1Replay['idempotentReplay'] === true && $mpay1Replay['paidAmountVnd'] === 30000, 'Duplicate merchant payout with same idempotencyKey does NOT double pay');

// Overpayment on merchant settlement blocked (`409 PAYOUT_EXCEEDS_REMAINING`)
expectErr(
    fn() => MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $periodId, [
        'idempotencyKey' => 'mpay_store1_over',
        'amountVnd' => $netStore1 + 10000,
        'referenceCode' => 'UNC_OVER',
        'note' => 'Chi vượt số dư',
    ]),
    409,
    'PAYOUT_EXCEEDS_REMAINING',
    'Merchant payout exceeding remaining payable is blocked'
);

// Reverse payout #1 -> restores `remainingPayableVnd` back to `$netStore1` and status `CLOSED_PENDING_PAYOUT`!
$mpayRev = MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $periodId, [
    'idempotencyKey' => 'mpay_store1_rev1',
    'payoutType' => 'reversal',
    'reversalOfPayoutId' => (int)$mpay1['payoutId'],
    'referenceCode' => 'REV_VCB_001',
    'note' => 'Sai số tài khoản thụ hưởng, ngân hàng hoàn lệnh',
]);
ok($mpayRev['paidAmountVnd'] === 0 && $mpayRev['remainingPayableVnd'] === $netStore1 && $mpayRev['periodStatus'] === 'CLOSED_PENDING_PAYOUT', 'Payout reversal restored full merchant payable balance');

// Pay full `$netStore1` -> status becomes `PAID` and `remainingPayableVnd === 0`, AND FoodHub fee revenue does NOT decrease!
$feeBeforePayout = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $today, 'endDate' => $today])['platformRevenue']['netPlatformFeeRevenueVnd'];
$mpayFull = MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $periodId, [
    'idempotencyKey' => 'mpay_store1_full',
    'amountVnd' => $netStore1,
    'referenceCode' => 'UNC_VCB_FULL',
    'note' => 'Tất toán kỳ',
]);
$feeAfterPayout = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $today, 'endDate' => $today])['platformRevenue']['netPlatformFeeRevenueVnd'];
ok($mpayFull['periodStatus'] === 'PAID' && $mpayFull['remainingPayableVnd'] === 0 && $feeAfterPayout === $feeBeforePayout, 'Full merchant payout sets PAID without altering FoodHub earned fee revenue');

$inq = MerchantSettlementService::createSettlementInquiry($pdo, $seller1, 1, [
    'periodId' => $periodId,
    'subject' => 'Đối chiếu UNC',
    'message' => 'Nhờ kế toán gửi bản PDF ủy nhiệm chi UNC_VCB_FULL.',
]);
ok((int)$inq['id'] > 0, 'Seller created settlement inquiry');
$store1Overview = MerchantSettlementService::getStoreFinanceOverview($pdo, $seller1, 1, $config);
ok($store1Overview['summary']['totalPaidVnd'] === $netStore1 && count($store1Overview['inquiries']) === 1, 'Store finance overview reflects paid out balance and inquiry');

// =========================================================================
// SCENARIO 13: Legacy Completed Order Without Snapshot (`legacy_unallocated`)
// =========================================================================
$pdo->prepare("INSERT INTO orders (code, customer_id, store_id, status, receiver_name, receiver_phone, delivery_address, subtotal, delivery_fee, service_fee, discount_amount, total_amount, payment_method, payment_status, placed_at, delivered_at, created_at)
               VALUES ('LEGACY001', 2, 1, 'completed', 'Khách Cũ', '0900000002', '10 Trần Phú', 80000, 15000, 0, 0, 95000, 'cash', 'paid', ?, ?, ?)")
    ->execute(["$today 08:00:00", "$today 08:30:00", "$today 08:00:00"]);
$legacyOrderId = (int)$pdo->lastInsertId();

$sumWithLegacy = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $today, 'endDate' => $today]);
ok($sumWithLegacy['efficiency']['legacyUnallocatedCompletedCount'] === 1 && $sumWithLegacy['efficiency']['legacyUnallocatedGmvVnd'] === 95000, 'Legacy order reported separately as legacy_unallocated (1 order, 95.000đ)');
$legacyDetail = AdminFinanceService::getOrderFinancialDetail($pdo, $admin, $legacyOrderId);
ok($legacyDetail['allocationStatus'] === 'LEGACY_UNALLOCATED', 'Legacy order detail explicitly tagged LEGACY_UNALLOCATED');

// =========================================================================
// SCENARIO 14: RBAC Role Isolation
// =========================================================================
foreach ([$cust1, $seller1, $driver1] as $nonAdmin) {
    expectErr(
        fn() => AdminFinanceService::getSummary($pdo, $nonAdmin, []),
        403,
        'ADMIN_REQUIRED',
        "Role {$nonAdmin['role']} blocked from Admin finance summary"
    );
    expectErr(
        fn() => AdminFinanceService::exportCsv($pdo, $nonAdmin, []),
        403,
        'ADMIN_REQUIRED',
        "Role {$nonAdmin['role']} blocked from Admin CSV export"
    );
}
expectErr(
    fn() => AdminFinanceService::getOrderFinancialDetail($pdo, $seller1, $onlineOrderId),
    403,
    'FORBIDDEN',
    'Seller 1 blocked from viewing Seller 2 order finance'
);
$sellerOwnOrderFin = AdminFinanceService::getOrderFinancialDetail($pdo, $seller1, $regOrderId);
ok(isset($sellerOwnOrderFin['merchantPayableVnd']) && !array_key_exists('provisionalContributionMarginVnd', $sellerOwnOrderFin) && !array_key_exists('deliverySpreadVnd', $sellerOwnOrderFin), 'Seller order finance redacts FoodHub internal margin and delivery spread');

// =========================================================================
// SCENARIO 15: Daily Chart Series Sum == Summary Sum Across All Filters + CSV Export
// =========================================================================
$filterCases = [
    ['startDate' => $today, 'endDate' => $today],
    ['startDate' => $today, 'endDate' => $today, 'storeId' => 1],
    ['startDate' => $today, 'endDate' => $today, 'storeId' => 2],
    ['startDate' => $today, 'endDate' => $today, 'paymentMethod' => 'cod'],
    ['startDate' => $today, 'endDate' => $today, 'paymentMethod' => 'payos'],
    ['startDate' => $today, 'endDate' => $today, 'settlementStatus' => 'settled'],
    ['startDate' => $today, 'endDate' => $today, 'settlementStatus' => 'unsettled'],
];
foreach ($filterCases as $idx => $flt) {
    $s = AdminFinanceService::getSummary($pdo, $admin, $flt);
    $dEnv = AdminFinanceService::getDailySeries($pdo, $admin, $flt);
    $d = $dEnv['daily'];
    $sumOrders = array_sum(array_column($d, 'completedOrdersCount'));
    $sumItems = array_sum(array_column($d, 'itemsGrossVnd'));
    $sumGmv = array_sum(array_column($d, 'completedOrderValueVnd'));
    $sumNetFee = array_sum(array_column($d, 'netPlatformFeeRevenueVnd'));
    $sumVarCost = array_sum(array_column($d, 'totalKnownCostVnd'));
    $sumMargin = array_sum(array_column($d, 'provisionalContributionMarginVnd'));
    $sumCashIn = array_sum(array_column($d, 'actualCashInVnd'));
    $sumCashOut = array_sum(array_column($d, 'actualCashOutVnd'));

    ok($sumOrders === $s['scale']['completedOrdersCount'], "Filter #$idx: daily completedOrdersCount == summary");
    ok($sumItems === $s['scale']['itemsGrossVnd'], "Filter #$idx: daily itemsGrossVnd == summary");
    ok($sumGmv === $s['scale']['completedOrderValueVnd'], "Filter #$idx: daily completedOrderValueVnd == summary");
    ok($sumNetFee === $s['platformRevenue']['netPlatformFeeRevenueVnd'], "Filter #$idx: daily netPlatformFeeRevenueVnd == summary");
    ok($sumVarCost === $s['costs']['totalKnownVariableCostVnd'], "Filter #$idx: daily totalKnownCostVnd == summary");
    ok($sumMargin === $s['efficiency']['provisionalContributionMarginVnd'], "Filter #$idx: daily provisionalContributionMarginVnd == summary");
    ok($sumCashIn === $s['workingCapitalAndCashFlow']['actualCashCollectedInPeriodVnd'], "Filter #$idx: daily actualCashInVnd == summary");
    ok($sumCashOut === $s['workingCapitalAndCashFlow']['actualCashDisbursedInPeriodVnd'], "Filter #$idx: daily actualCashOutVnd == summary");
}

foreach (['summary_daily', 'orders', 'merchant_settlements', 'driver_ledger'] as $csvType) {
    $csv = AdminFinanceService::exportCsv($pdo, $admin, ['type' => $csvType, 'startDate' => $today, 'endDate' => $today]);
    ok(str_starts_with($csv['csvContent'], "\xEF\xBB\xBF") && $csv['rowsCount'] >= 1, "CSV export '$csvType' includes UTF-8 BOM and data rows");
}

// =========================================================================
// SCENARIO 17: Boundary Cases (Huge Voucher Cap, 0 Fee, Odd Rounding, Cross-Midnight Order)
// =========================================================================
$hugeQuote = OrderDomainService::quoteOrder($pdo, $config, $cust1, [
    'restaurantId' => 2,
    'customerLat' => 16.0700,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'appliedPromotionId' => 3, // BIG200K
    'items' => [['dishId' => 201, 'quantity' => 1]],
]);
ok($hugeQuote['totalVnd'] >= 0 && $hugeQuote['discountVnd'] <= ($hugeQuote['itemsGrossVnd'] + $hugeQuote['shippingFeeVnd'] + $hugeQuote['serviceFeeVnd']), 'Huge voucher capped without negative total');

$oddCalc = FinancialEngineService::computeOrderAllocation(
    itemsGrossVnd: 33333,
    shippingFeeGrossVnd: 17777,
    policy: [
        'feePolicyId' => 99,
        'feePolicyCode' => 'ODD_BPS',
        'storeAgreementId' => null,
        'commissionRateBps' => 777,
        'customerServiceFeeVnd' => 1500,
        'driverPayoutRateBps' => 8333,
        'taxMode' => 'exclusive',
        'taxRateBps' => 800,
        'roundingMode' => 'HALF_UP_VND',
    ],
    paymentMethod: 'cash',
    voucherRow: null,
    explicitMerchantItemDiscountVnd: 1111,
    explicitPlatformDiscountVnd: 2222,
    knownPaymentProcessingCostVnd: 0
);
ok($oddCalc['balanceCheckDeltaVnd'] === 0, 'Odd basis-point + tax_exclusive calculation maintains exact 0 VND accounting delta');

// Cross-midnight order (`placed_at` Day 1 23:55:00, `recognized_at` / `delivered_at` Day 2 00:12:00) -> recognized on Day 2, NOT Day 1!
$day1 = '2026-10-01';
$day2 = '2026-10-02';
$xmOrd = OrderDomainService::createOrder($pdo, $config, $cust1, [
    'idempotencyKey' => 'idem_cross_midnight',
    'restaurantId' => 2,
    'customerName' => 'Khách Đêm',
    'customerPhone' => '0900000002',
    'customerAddress' => '123 Lê Lợi',
    'customerLat' => 16.0700,
    'customerLng' => 108.2200,
    'paymentMethod' => 'CASH',
    'items' => [['dishId' => 201, 'quantity' => 2]],
]);
$xmId = (int)$xmOrd['id'];
$pdo->prepare("UPDATE orders SET placed_at = ?, created_at = ? WHERE id = ?")->execute(["$day1 23:55:00", "$day1 23:55:00", $xmId]);
completeOrderWithDriver($pdo, $config, $xmId, $seller2, $driver1);
$pdo->prepare("UPDATE orders SET delivered_at = ? WHERE id = ?")->execute(["$day2 00:12:00", $xmId]);
$pdo->prepare("UPDATE order_financial_snapshots SET recognized_at = ? WHERE order_id = ?")->execute(["$day2 00:12:00", $xmId]);
$pdo->prepare("UPDATE platform_financial_entries SET effective_at = ? WHERE order_id = ?")->execute(["$day2 00:12:00", $xmId]);

$sumDay1 = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $day1, 'endDate' => $day1]);
$sumDay2 = AdminFinanceService::getSummary($pdo, $admin, ['startDate' => $day2, 'endDate' => $day2]);
ok($sumDay1['scale']['completedOrdersCount'] === 0 && $sumDay2['scale']['completedOrdersCount'] === 1, 'Cross-midnight order placed 23:55 Day 1 and delivered 00:12 Day 2 is recognized in Day 2');

// =========================================================================
// SCENARIO 18: Separate Restaurant Comment vs Driver Comment & Driver-Only Feed
// =========================================================================
$sepRev = ReviewFavoriteService::createReview($pdo, $cust1, [
    'orderId' => $xmId,
    'storeRating' => 4,
    'storeComment' => 'Trà đào thơm vừa ngọt, đóng nắp rất chắc',
    'driverRating' => 5,
    'driverComment' => 'Tài xế Hùng giao cực nhanh và rất lịch sự',
    'dishRatings' => [
        ['dishId' => 201, 'rating' => 4, 'comment' => 'Trà đào thơm vừa ngọt, đóng nắp rất chắc'],
    ],
]);
ok($sepRev['ok'] === true, 'Separate store & driver review created');
ok((float)$sepRev['driverRatingAvg'] === 5.0 && (int)$sepRev['driverRatingCount'] === 1, 'Driver rating avg=5.0, count=1');

$drvSum = ReviewFavoriteService::getDriverRatingSummary($pdo, 1);
ok($drvSum['ratingAvg'] === 5.0 && $drvSum['ratingCount'] === 1, 'getDriverRatingSummary returns exact avg & count');

$drvFeed = ReviewFavoriteService::listReviews($pdo, $driver1, ['scope' => 'driver']);
ok(count($drvFeed) === 1, 'Driver review feed returns 1 review');
ok($drvFeed[0]['reviewType'] === 'DRIVER' && $drvFeed[0]['driverRating'] === 5, 'Driver review type=DRIVER & driverRating=5');
ok($drvFeed[0]['driverComment'] === 'Tài xế Hùng giao cực nhanh và rất lịch sự', 'Driver review contains driverComment');
ok($drvFeed[0]['comment'] === 'Tài xế Hùng giao cực nhanh và rất lịch sự', 'Driver review comment strictly uses driverComment (NOT restaurant comment)');
ok(!str_contains($drvFeed[0]['comment'], 'Trà đào'), 'Driver feed never leaks restaurant comment');

$store2Feed = ReviewFavoriteService::listReviews($pdo, $seller2, ['scope' => 'restaurant']);
ok(count($store2Feed) >= 1, 'Seller scope=restaurant feed returns restaurant reviews');
$foundStore2 = false;
foreach ($store2Feed as $sr) {
    if ($sr['orderId'] === (string)$xmId) {
        $foundStore2 = true;
        ok($sr['comment'] === 'Trà đào thơm vừa ngọt, đóng nắp rất chắc', 'Restaurant review contains storeComment only');
        ok(!str_contains($sr['comment'], 'Tài xế Hùng'), 'Restaurant review never leaks driverComment');
    }
}
ok($foundStore2, 'Found restaurant review for cross-midnight completed order');

echo "ALL_FINANCE_AND_DISH_REVIEW_TESTS_PASSED: $passed assertions\n";

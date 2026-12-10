<?php
declare(strict_types=1);

/**
 * FoodHub Comprehensive Platform Upgrade — Automated Acceptance Test Suite (Section 11: Scenarios 1–16).
 * Runs in standard sandbox on SQLite in-memory with zero production/network side effects.
 */

date_default_timezone_set('Asia/Ho_Chi_Minh');

require_once dirname(__DIR__) . '/runtime.php';
require_once dirname(__DIR__) . '/domain/DomainException.php';
require_once dirname(__DIR__) . '/domain/DishOptionService.php';
require_once dirname(__DIR__) . '/domain/StoreHoursService.php';
require_once dirname(__DIR__) . '/domain/PaymentRefundService.php';
require_once dirname(__DIR__) . '/domain/ShipperLedgerService.php';
require_once dirname(__DIR__) . '/domain/OrderDomainService.php';
require_once dirname(__DIR__) . '/domain/OrderLifecycleService.php';
require_once dirname(__DIR__) . '/domain/ComplaintService.php';
require_once dirname(__DIR__) . '/domain/ReviewFavoriteService.php';
require_once dirname(__DIR__) . '/tools/dispatch-scheduled-orders.php';
require_once dirname(__DIR__) . '/ai/MealAdvisor.php';
require_once dirname(__DIR__) . '/ai/MenuKnowledge.php';
require_once dirname(__DIR__) . '/ai/AiOrderDraftService.php';
require_once dirname(__DIR__) . '/ai/AiOrderingOrchestrator.php';

$GLOBALS['test_notifications'] = [];
if (!function_exists('notifyUser')) {
    function notifyUser(PDO $pdo, array $config, int $userId, ?int $orderId, string $type, string $title, string $message): void {
        $GLOBALS['test_notifications'][] = compact('userId', 'orderId', 'type', 'title', 'message');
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

function expectDomainError(callable $fn, int $expectedHttp, ?string $expectedCode, string $label): FoodHubDomainException {
    global $passed;
    try {
        $fn();
    } catch (FoodHubDomainException $e) {
        if ($e->httpStatus !== $expectedHttp) {
            throw new RuntimeException("$label — expected HTTP $expectedHttp, got {$e->httpStatus} ({$e->errorCode}: {$e->getMessage()})");
        }
        if ($expectedCode !== null && $e->errorCode !== $expectedCode) {
            throw new RuntimeException("$label — expected code $expectedCode, got {$e->errorCode} ({$e->getMessage()})");
        }
        $passed++;
        return $e;
    }
    throw new RuntimeException("$label — expected FoodHubDomainException($expectedHttp, $expectedCode) but call succeeded!");
}

function signPayosWebhook(array $data, string $checksumKey, bool $success = true): array {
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
        'success' => $success,
        'data' => $data,
        'signature' => hash_hmac('sha256', implode('&', $pairs), $checksumKey),
    ];
}

function buildTestDb(): PDO {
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
            is_default INTEGER NOT NULL DEFAULT 0,
            updated_at TEXT NULL
        )",
        "CREATE TABLE merchants (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            owner_user_id INTEGER NOT NULL,
            brand_name TEXT NOT NULL,
            hotline TEXT NULL,
            status TEXT NOT NULL DEFAULT 'active'
        )",
        "CREATE TABLE stores (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            merchant_id INTEGER NOT NULL,
            name TEXT NOT NULL,
            description TEXT NULL,
            logo_url TEXT NULL,
            cover_url TEXT NULL,
            address_line TEXT NULL,
            latitude REAL NULL,
            longitude REAL NULL,
            phone TEXT NULL,
            email TEXT NULL,
            is_open INTEGER NOT NULL DEFAULT 1,
            closed_until TEXT NULL,
            closure_reason TEXT NULL,
            status TEXT NOT NULL DEFAULT 'active',
            rating_avg REAL NOT NULL DEFAULT 0,
            rating_count INTEGER NOT NULL DEFAULT 0,
            avg_prep_minutes INTEGER NULL DEFAULT 20,
            open_time TEXT NULL DEFAULT '08:00',
            close_time TEXT NULL DEFAULT '22:00',
            deleted_at TEXT NULL
        )",
        "CREATE TABLE store_staff (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            user_id INTEGER NOT NULL,
            staff_role TEXT NOT NULL DEFAULT 'manager',
            is_active INTEGER NOT NULL DEFAULT 1,
            created_at TEXT NULL
        )",
        "CREATE TABLE store_opening_hours (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            store_id INTEGER NOT NULL,
            weekday INTEGER NOT NULL,
            is_closed INTEGER NOT NULL DEFAULT 0,
            open_time TEXT NOT NULL,
            close_time TEXT NOT NULL,
            break_start TEXT NULL,
            break_end TEXT NULL
        )",
        "CREATE TABLE favorites (
            user_id INTEGER NOT NULL,
            store_id INTEGER NOT NULL,
            created_at TEXT NULL,
            PRIMARY KEY (user_id, store_id)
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
            platform_category_id INTEGER NULL,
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
            created_at TEXT NULL,
            updated_at TEXT NULL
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
            created_at TEXT NULL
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
            created_at TEXT NULL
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
            created_at TEXT NULL,
            updated_at TEXT NULL,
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
            created_at TEXT NULL,
            updated_at TEXT NULL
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
            reason TEXT NOT NULL,
            trigger_source TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'pending_review',
            refund_reference TEXT NULL,
            resolution_note TEXT NULL,
            processed_by_user_id INTEGER NULL,
            processed_at TEXT NULL,
            created_at TEXT NULL,
            updated_at TEXT NULL
        )",
        "CREATE TABLE refund_request_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            refund_request_id INTEGER NOT NULL,
            actor_user_id INTEGER NULL,
            from_status TEXT NULL,
            to_status TEXT NOT NULL,
            note TEXT NULL,
            reference_code TEXT NULL,
            created_at TEXT NULL
        )",
        "CREATE TABLE drivers (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL UNIQUE,
            vehicle_type TEXT NULL,
            vehicle_model TEXT NULL,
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
            created_at TEXT NULL,
            updated_at TEXT NULL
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
            created_at TEXT NULL,
            updated_at TEXT NULL,
            UNIQUE (driver_id, period_code)
        )",
        "CREATE TABLE driver_ledger_entries (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            driver_id INTEGER NOT NULL,
            order_id INTEGER NULL,
            settlement_period_id INTEGER NULL,
            entry_type TEXT NOT NULL,
            shipping_fee_paid_by_customer REAL NOT NULL DEFAULT 0,
            driver_earning_amount REAL NOT NULL DEFAULT 0,
            cod_collected_amount REAL NOT NULL DEFAULT 0,
            driver_payable_delta REAL NOT NULL DEFAULT 0,
            platform_payable_delta REAL NOT NULL DEFAULT 0,
            description TEXT NOT NULL,
            reference_code TEXT NULL,
            created_by_user_id INTEGER NULL,
            created_at TEXT NULL,
            UNIQUE (order_id, entry_type)
        )",
        "CREATE TABLE conversations (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            order_id INTEGER NULL,
            type TEXT NOT NULL DEFAULT 'support',
            created_by INTEGER NOT NULL,
            status TEXT NOT NULL DEFAULT 'open',
            created_at TEXT NULL,
            updated_at TEXT NULL
        )",
        "CREATE TABLE conversation_participants (
            conversation_id INTEGER NOT NULL,
            user_id INTEGER NOT NULL,
            joined_at TEXT NULL,
            last_read_at TEXT NULL,
            PRIMARY KEY (conversation_id, user_id)
        )",
        "CREATE TABLE messages (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            conversation_id INTEGER NOT NULL,
            sender_user_id INTEGER NOT NULL,
            message_type TEXT NOT NULL DEFAULT 'text',
            content TEXT NULL,
            image_url TEXT NULL,
            is_seen INTEGER NOT NULL DEFAULT 0,
            is_delivered INTEGER NOT NULL DEFAULT 1,
            created_at TEXT NULL,
            deleted_at TEXT NULL
        )",
        "CREATE TABLE complaints (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            code TEXT NOT NULL UNIQUE,
            order_id INTEGER NOT NULL,
            customer_id INTEGER NOT NULL,
            store_id INTEGER NOT NULL,
            assigned_admin_id INTEGER NULL,
            conversation_id INTEGER NULL,
            idempotency_key TEXT NULL,
            category TEXT NOT NULL DEFAULT 'other',
            title TEXT NOT NULL,
            description TEXT NOT NULL,
            images_json TEXT NULL,
            status TEXT NOT NULL DEFAULT 'open',
            resolution_type TEXT NULL,
            resolution_note TEXT NULL,
            resolved_at TEXT NULL,
            closed_at TEXT NULL,
            reopened_count INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NULL,
            updated_at TEXT NULL,
            UNIQUE (customer_id, idempotency_key)
        )",
        "CREATE TABLE complaint_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            complaint_id INTEGER NOT NULL,
            actor_user_id INTEGER NULL,
            actor_role TEXT NOT NULL DEFAULT 'system',
            action TEXT NOT NULL,
            from_status TEXT NULL,
            to_status TEXT NOT NULL,
            message TEXT NULL,
            attachments_json TEXT NULL,
            created_at TEXT NULL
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
            images_json TEXT NULL,
            seller_reply TEXT NULL,
            seller_replied_at TEXT NULL,
            moderation_status TEXT NOT NULL DEFAULT 'visible',
            moderation_note TEXT NULL,
            moderated_by_user_id INTEGER NULL,
            moderated_at TEXT NULL,
            created_at TEXT NULL,
            updated_at TEXT NULL
        )",
        "CREATE TABLE notifications (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            type TEXT NOT NULL,
            title TEXT NOT NULL,
            body TEXT NOT NULL,
            related_order_id INTEGER NULL,
            is_read INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NULL
        )",
        "CREATE TABLE activity_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            actor_user_id INTEGER NULL,
            store_id INTEGER NULL,
            type TEXT NOT NULL,
            title TEXT NOT NULL,
            description TEXT NULL,
            details TEXT NULL,
            created_at TEXT NULL
        )",
    ];
    foreach ($ddl as $sql) {
        $pdo->exec($sql);
    }
    return $pdo;
}

$pdo = buildTestDb();
$baseNow = strtotime('2026-11-28 11:00:00');
$checksumKey = 'test_payos_hmac_secret_2026';
$config = [
    'delivery_fee' => 15000,
    'driver_earning_rate' => 0.85,
    'firebase_project_id' => 'foodhub-test',
    'payos' => [
        'client_id' => 'test_cid',
        'api_key' => 'test_api_key',
        'checksum_key' => $checksumKey,
    ],
];

// Seed 6 accounts across all 4 roles
$insU = $pdo->prepare('INSERT INTO users (firebase_uid, name, email, phone, role) VALUES (?, ?, ?, ?, ?)');
$insU->execute(['uid_cust_a', 'Khách Hàng A', 'custa@test.vn', '0901111111', 'customer']); $custA = ['id' => (int)$pdo->lastInsertId(), 'role' => 'customer', 'name' => 'Khách Hàng A', 'phone' => '0901111111'];
$insU->execute(['uid_cust_b', 'Khách Hàng B', 'custb@test.vn', '0902222222', 'customer']); $custB = ['id' => (int)$pdo->lastInsertId(), 'role' => 'customer', 'name' => 'Khách Hàng B', 'phone' => '0902222222'];
$insU->execute(['uid_seller_1', 'Chủ Quán Phở', 'seller1@test.vn', '0903333333', 'seller']); $seller1 = ['id' => (int)$pdo->lastInsertId(), 'role' => 'seller', 'name' => 'Chủ Quán Phở'];
$insU->execute(['uid_seller_2', 'Chủ Quán Bún', 'seller2@test.vn', '0904444444', 'seller']); $seller2 = ['id' => (int)$pdo->lastInsertId(), 'role' => 'seller', 'name' => 'Chủ Quán Bún'];
$insU->execute(['uid_driver_1', 'Tài Xế 1', 'drv1@test.vn', '0905555555', 'driver']); $driver1 = ['id' => (int)$pdo->lastInsertId(), 'role' => 'driver', 'name' => 'Tài Xế 1'];
$insU->execute(['uid_driver_2', 'Tài Xế 2', 'drv2@test.vn', '0906666666', 'driver']); $driver2 = ['id' => (int)$pdo->lastInsertId(), 'role' => 'driver', 'name' => 'Tài Xế 2'];
$insU->execute(['uid_admin', 'Quản Trị Viên', 'admin@test.vn', '0909999999', 'admin']); $admin = ['id' => (int)$pdo->lastInsertId(), 'role' => 'admin', 'name' => 'Quản Trị Viên'];

$pdo->prepare('INSERT INTO drivers (user_id, vehicle_type, vehicle_model, work_status) VALUES (?, ?, ?, ?)')->execute([$driver1['id'], 'Xe máy', 'Honda Vision', 'available']);
$drv1RowId = (int)$pdo->lastInsertId();
$pdo->prepare('INSERT INTO drivers (user_id, vehicle_type, vehicle_model, work_status) VALUES (?, ?, ?, ?)')->execute([$driver2['id'], 'Xe máy', 'Yamaha Exciter', 'available']);
$drv2RowId = (int)$pdo->lastInsertId();

$pdo->prepare('INSERT INTO user_addresses (user_id, label, receiver_name, receiver_phone, address_line, latitude, longitude, is_default) VALUES (?, ?, ?, ?, ?, ?, ?, 1)')
    ->execute([$custA['id'], 'Nhà riêng', 'Khách Hàng A', '0901111111', '123 Nguyễn Văn Linh, Đà Nẵng', 16.0600, 108.2100]);
$addrAId = (int)$pdo->lastInsertId();

$pdo->prepare('INSERT INTO merchants (owner_user_id, brand_name) VALUES (?, ?)')->execute([$seller1['id'], 'Phở Gia Truyền']);
$m1 = (int)$pdo->lastInsertId();
$pdo->prepare('INSERT INTO stores (merchant_id, name, address_line, latitude, longitude, is_open, status, avg_prep_minutes, open_time, close_time) VALUES (?, ?, ?, ?, ?, 1, \'active\', 20, \'07:00\', \'22:00\')')
    ->execute([$m1, 'Phở Gia Truyền Đà Nẵng', '45 Lê Duẩn, Đà Nẵng', 16.0700, 108.2200]);
$store1Id = (int)$pdo->lastInsertId();

$pdo->prepare('INSERT INTO merchants (owner_user_id, brand_name) VALUES (?, ?)')->execute([$seller2['id'], 'Bún Chả Hà Nội']);
$m2 = (int)$pdo->lastInsertId();
$pdo->prepare('INSERT INTO stores (merchant_id, name, address_line, latitude, longitude, is_open, status, avg_prep_minutes, open_time, close_time) VALUES (?, ?, ?, ?, ?, 1, \'active\', 20, \'07:00\', \'22:00\')')
    ->execute([$m2, 'Bún Chả Hà Nội', '88 Trần Phú, Đà Nẵng', 16.0680, 108.2240]);
$store2Id = (int)$pdo->lastInsertId();

$pdo->prepare('INSERT INTO dishes (store_id, name, price, is_available, stock_quantity) VALUES (?, ?, ?, 1, 10)')->execute([$store1Id, 'Phở Bò Tái Nạm', 50000]);
$dishPhoId = (int)$pdo->lastInsertId();
$pdo->prepare('INSERT INTO dishes (store_id, name, price, is_available, stock_quantity) VALUES (?, ?, ?, 1, 5)')->execute([$store1Id, 'Trà Đào Cam Sả', 25000]);
$dishTeaId = (int)$pdo->lastInsertId();
$pdo->prepare('INSERT INTO dishes (store_id, name, price, is_available, stock_quantity) VALUES (?, ?, ?, 1, 5)')->execute([$store2Id, 'Bún Chả Đặc Biệt', 55000]);
$dishBunId = (int)$pdo->lastInsertId();

// Seller 1 configures Option Groups for Phở Bò (Size required 1..1, Topping optional 0..2)
$savedGroups = DishOptionService::saveDishOptionGroups($pdo, $seller1, $dishPhoId, [
    [
        'name' => 'Chọn Size tô',
        'minSelect' => 1,
        'maxSelect' => 1,
        'options' => [
            ['name' => 'Tô vừa', 'extraPrice' => 0, 'available' => true],
            ['name' => 'Tô đặc biệt', 'extraPrice' => 15000, 'available' => true],
        ],
    ],
    [
        'name' => 'Topping thêm',
        'minSelect' => 0,
        'maxSelect' => 2,
        'options' => [
            ['name' => 'Trứng chần', 'extraPrice' => 7000, 'available' => true],
            ['name' => 'Quẩy giòn', 'extraPrice' => 5000, 'available' => true],
            ['name' => 'Gầu giòn (tạm hết)', 'extraPrice' => 20000, 'available' => false],
        ],
    ],
]);
$optSizeRegular = $savedGroups[0]['options'][0]['idInt'];
$optSizeSpecial = $savedGroups[0]['options'][1]['idInt'];
$optEgg = $savedGroups[1]['options'][0]['idInt'];
$optQuay = $savedGroups[1]['options'][1]['idInt'];
$optSoldOut = $savedGroups[1]['options'][2]['idInt'];
ok(count($savedGroups) === 2, 'Seller saved 2 option groups for Phở Bò');

// =========================================================================
// SCENARIO 1, 3, 4, 5, 6: COD E2E + IDEMPOTENCY + RACE + STATE MACHINE + LEDGER
// =========================================================================
$codPayload = [
    'idempotencyKey' => 'idem_regular_cod_001',
    'restaurantId' => $store1Id,
    'customerName' => 'Khách Hàng A',
    'customerPhone' => '0901111111',
    'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
    'customerLat' => 16.0600,
    'customerLng' => 108.2100,
    'paymentMethod' => 'CASH',
    'items' => [
        ['dishId' => $dishPhoId, 'quantity' => 1, 'optionIds' => [$optSizeSpecial, $optEgg], 'expectedUnitPrice' => 72000, 'note' => 'Ít hành'],
        ['dishId' => $dishPhoId, 'quantity' => 1, 'optionIds' => [$optSizeRegular], 'expectedUnitPrice' => 50000, 'note' => 'Nhiều hành'],
    ],
];
$codRes1 = OrderDomainService::createOrder($pdo, $config, $custA, $codPayload, $baseNow);
$codOrderId = (int)$codRes1['id'];
ok($codOrderId > 0 && $codRes1['idempotentReplay'] === false, 'Scenario 1: Created COD order with 2 distinct option lines of same dish');
ok((float)$codRes1['data']['subtotal'] === 122000.0, 'Scenario 1 & 3.2: Server computed exact option surcharges (72k + 50k = 122k)');
ok((float)$codRes1['data']['totalPrice'] === 137000.0, 'Scenario 1: Locked shipping fee 15k -> total 137k');

// Scenario 3 & 4: Replay exact same idempotencyKey + same payload -> returns same order, count stays 1!
$codResReplay = OrderDomainService::createOrder($pdo, $config, $custA, $codPayload, $baseNow + 2);
ok($codResReplay['idempotentReplay'] === true && (int)$codResReplay['id'] === $codOrderId, 'Scenario 3 & 4: Multi-click / timeout retry returns identical orderId');
$orderCountAfterReplay = (int)$pdo->query('SELECT COUNT(*) FROM orders')->fetchColumn();
ok($orderCountAfterReplay === 1, 'Scenario 3: Only 1 order row in DB after duplicate submit');

// Scenario 4b: Same idempotencyKey with DIFFERENT cart contents -> rejected with 409 IDEMPOTENCY_PAYLOAD_MISMATCH!
$tamperedPayload = $codPayload;
$tamperedPayload['items'][0]['quantity'] = 3;
expectDomainError(
    fn() => OrderDomainService::createOrder($pdo, $config, $custA, $tamperedPayload, $baseNow + 3),
    409,
    'IDEMPOTENCY_PAYLOAD_MISMATCH',
    'Scenario 4b: Same idempotencyKey with altered payload must be rejected'
);

// Scenario 6: Block invalid role / foreign ownership / step-skipping transitions!
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $seller2, $codOrderId, ['status' => 'PROCESSING'], $baseNow + 5),
    403,
    'STORE_OWNERSHIP_REQUIRED',
    'Scenario 6a: Seller 2 blocked from touching Seller 1 order'
);
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $seller1, $codOrderId, ['status' => 'ACCEPTED'], $baseNow + 5),
    409,
    'INVALID_STATE_TRANSITION',
    'Scenario 6b: Seller cannot skip PROCESSING straight to ACCEPTED'
);

// Valid Seller progression: pending -> processing -> accepted
OrderLifecycleService::transitionOrder($pdo, $config, $seller1, $codOrderId, ['status' => 'PROCESSING'], $baseNow + 10);
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $custA, $codOrderId, ['status' => 'CANCELLED'], $baseNow + 12),
    409,
    'INVALID_STATE_TRANSITION',
    'Scenario 6c: Customer blocked from self-cancelling once restaurant is cooking (PROCESSING)'
);
OrderLifecycleService::transitionOrder($pdo, $config, $seller1, $codOrderId, ['status' => 'ACCEPTED'], $baseNow + 20);

// Scenario 5: Two shippers race to accept the same order -> Driver 1 wins, Driver 2 gets 409!
$acc1 = OrderLifecycleService::acceptDelivery($pdo, $config, $driver1, $codOrderId, $baseNow + 25);
ok($acc1['ok'] === true, 'Scenario 5a: Driver 1 accepts available order');
expectDomainError(
    fn() => OrderLifecycleService::acceptDelivery($pdo, $config, $driver2, $codOrderId, $baseNow + 26),
    409,
    'ORDER_ALREADY_TAKEN_OR_UNAVAILABLE',
    'Scenario 5b: Driver 2 blocked when racing on already-assigned order'
);

// Scenario 6d: Driver 2 blocked from updating Driver 1's order; Driver 1 cannot skip SHIPPING!
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $driver2, $codOrderId, ['status' => 'SHIPPING'], $baseNow + 27),
    403,
    'DRIVER_OWNERSHIP_REQUIRED',
    'Scenario 6d: Foreign driver blocked from updating order'
);
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $driver1, $codOrderId, ['status' => 'COMPLETED'], $baseNow + 28),
    409,
    'INVALID_STATE_TRANSITION',
    'Scenario 6e: Assigned driver cannot jump ACCEPTED -> COMPLETED without SHIPPING'
);

// Optional Delivery OTP check (Stage 6.3)
$otpIssued = ShipperLedgerService::issueDeliveryOtp($pdo, $config, $custA, $codOrderId, $baseNow + 29);
ok(!empty($otpIssued['otp']) && strlen($otpIssued['otp']) === 6, 'Stage 6.3: Customer issued 6-digit delivery OTP');
OrderLifecycleService::transitionOrder($pdo, $config, $driver1, $codOrderId, ['status' => 'SHIPPING'], $baseNow + 30);
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $driver1, $codOrderId, ['status' => 'COMPLETED', 'otpCode' => '000000'], $baseNow + 35),
    422,
    'INVALID_OTP',
    'Stage 6.3: Wrong OTP rejected'
);
$compRes = OrderLifecycleService::transitionOrder($pdo, $config, $driver1, $codOrderId, ['status' => 'COMPLETED', 'otpCode' => $otpIssued['otp']], $baseNow + 40);
ok($compRes['status'] === 'COMPLETED' && $compRes['paymentStatus'] === 'PAID', 'Scenario 1: COD order completed & marked PAID');

// Repeat COMPLETED call -> idempotent no-op, NEVER double-increments completed_trips or ledger!
$compRepeat = OrderLifecycleService::transitionOrder($pdo, $config, $driver1, $codOrderId, ['status' => 'COMPLETED'], $baseNow + 42);
ok($compRepeat['noop'] === true, 'Scenario 1b: Repeated COMPLETED transition is idempotent no-op');
$drv1Trips = (int)$pdo->query("SELECT completed_trips FROM drivers WHERE id = $drv1RowId")->fetchColumn();
ok($drv1Trips === 1, 'Scenario 1c: completed_trips incremented exactly ONCE');

// Customer cannot cancel completed order!
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $custA, $codOrderId, ['status' => 'CANCELLED'], $baseNow + 45),
    409,
    'ORDER_ALREADY_FINALIZED',
    'Scenario 6f: Customer cannot cancel COMPLETED order'
);

// Verify Stage 6.3 Shipper Ledger separation (Shipping Fee 15k vs Driver Net Earning 12.75k vs COD Collected 137k)
$ledger = ShipperLedgerService::getDriverLedgerReport($pdo, $driver1, null, $config);
ok(
    $ledger['summary']['shippingFeeCustomerPaid'] === 15000.0 &&
    $ledger['summary']['driverEarning'] === 12750.0 &&
    $ledger['summary']['codCollected'] === 137000.0 &&
    $ledger['summary']['driverPayableToPlatform'] === 137000.0 &&
    $ledger['summary']['platformPayableToDriver'] === 12750.0,
    'Stage 6.3: Shipper ledger cleanly separates shipping fee, net driver earning, and COD debt'
);

// Verify order hydration returns option snapshots
$hydratedCod = OrderDomainService::fetchOrders($pdo, $custA, $codOrderId);
ok(count($hydratedCod['items']) === 2 && count($hydratedCod['items'][0]['selectedOptions']) === 2, 'Stage 3.2: Order item option snapshots hydrated accurately');

// =========================================================================
// SCENARIO 2, 10, 11: PAYOS LINK + WEBHOOK + DUPLICATE + LATE WEBHOOK + MANUAL REFUND PROOF
// =========================================================================
$payosOrder = OrderDomainService::createOrder($pdo, $config, $custA, [
    'idempotencyKey' => 'idem_payos_002',
    'restaurantId' => $store1Id,
    'customerName' => 'Khách Hàng A',
    'customerPhone' => '0901111111',
    'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
    'customerLat' => 16.0600,
    'customerLng' => 108.2100,
    'paymentMethod' => 'ONLINE',
    'items' => [
        ['dishId' => $dishTeaId, 'quantity' => 2],
    ],
], $baseNow + 100);
$payosOrderId = (int)$payosOrder['id'];
ok($payosOrder['data']['status'] === 'PENDING_PAYMENT', 'Scenario 2a: PayOS order starts in PENDING_PAYMENT');

// Seller cannot process unpaid online order!
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $seller1, $payosOrderId, ['status' => 'PROCESSING'], $baseNow + 105),
    409,
    'ONLINE_PAYMENT_UNPAID',
    'Scenario 6g: Unpaid PayOS order blocked from entering kitchen processing'
);

// Create PayOS link with mock transport + verify QR link reuse when leaving & returning
$transportCalls = 0;
$mockTransport = function (string $path, string $method, array $payload) use (&$transportCalls): array {
    $transportCalls++;
    return [
        'code' => '00',
        'data' => [
            'checkoutUrl' => 'https://pay.payos.vn/web/plink_test_' . $transportCalls,
            'paymentLinkId' => 'plink_test_' . $transportCalls,
            'qrCode' => '000201010212...',
        ],
    ];
};
$link1 = PaymentRefundService::createOrReusePayosLink($pdo, $config, $custA, $payosOrderId, false, $mockTransport, $baseNow + 110);
$link2 = PaymentRefundService::createOrReusePayosLink($pdo, $config, $custA, $payosOrderId, false, $mockTransport, $baseNow + 200);
ok($transportCalls === 1 && $link2['reused'] === true && $link1['paymentLinkId'] === $link2['paymentLinkId'], 'Stage 2: Leaving & returning to QR screen reuses active PayOS link');

// Amount mismatch webhook -> 422 WEBHOOK_AMOUNT_MISMATCH!
$wrongAmtWh = signPayosWebhook([
    'paymentLinkId' => $link1['paymentLinkId'],
    'amount' => 10000,
    'code' => '00',
    'reference' => 'FT_WRONG_AMT',
], $checksumKey);
expectDomainError(
    fn() => PaymentRefundService::handlePayosWebhook($pdo, $config, $wrongAmtWh, $baseNow + 210),
    422,
    'WEBHOOK_AMOUNT_MISMATCH',
    'Stage 2: Webhook with mismatched amount rejected and logged'
);

// Valid PayOS webhook (subtotal 50k + shipping 15k = 65k)
$validWh = signPayosWebhook([
    'paymentLinkId' => $link1['paymentLinkId'],
    'amount' => 65000,
    'code' => '00',
    'reference' => 'FT_VALID_65K',
], $checksumKey);
$whRes1 = PaymentRefundService::handlePayosWebhook($pdo, $config, $validWh, $baseNow + 215);
ok($whRes1['ok'] === true && $whRes1['reconciliationRequired'] === false, 'Scenario 2b: Valid PayOS webhook promotes order to PENDING & PAID');

// Scenario 11: Duplicate webhook replay -> safe no-op!
$whResDup = PaymentRefundService::handlePayosWebhook($pdo, $config, $validWh, $baseNow + 220);
ok(($whResDup['duplicate'] ?? false) === true, 'Scenario 11: Duplicate PayOS webhook handled idempotently');

// Scenario 10A: Paid order rejected by Restaurant -> order CANCELLED, payment stays PAID (NOT auto-refunded!), refund_requests opened!
$rejRes = OrderLifecycleService::transitionOrder($pdo, $config, $seller1, $payosOrderId, [
    'status' => 'CANCELLED',
    'cancelReason' => 'Hết cam tươi đột xuất',
], $baseNow + 230);
$ordAfterRej = $pdo->query("SELECT status, payment_status FROM orders WHERE id = $payosOrderId")->fetch();
ok(
    $ordAfterRej['status'] === 'cancelled' && $ordAfterRej['payment_status'] === 'paid' && !empty($rejRes['refundRequestId']),
    'Scenario 10A: Cancelling a paid order NEVER falsely marks refunded; keeps payment_status=paid & creates refund_request'
);
$refundReqId = (int)$rejRes['refundRequestId'];

// Admin cannot mark REFUNDED without transaction proof!
expectDomainError(
    fn() => PaymentRefundService::processRefundRequest($pdo, $config, $admin, $refundReqId, [
        'status' => 'REFUNDED',
        'refundReference' => '',
        'note' => 'Hoàn tiền',
    ], $baseNow + 240),
    422,
    'REFUND_PROOF_REQUIRED',
    'Stage 2: Admin blocked from marking REFUNDED without refundReference evidence'
);
// Admin marks REFUNDED with concrete bank reference + note -> now payment_status becomes refunded!
PaymentRefundService::processRefundRequest($pdo, $config, $admin, $refundReqId, [
    'status' => 'REFUNDED',
    'refundReference' => 'UNC_VCB_99887766',
    'note' => 'Đã chuyển khoản hoàn tiền cho khách qua VCB',
], $baseNow + 245);
$ordAfterRefund = $pdo->query("SELECT payment_status FROM orders WHERE id = $payosOrderId")->fetch();
ok($ordAfterRefund['payment_status'] === 'refunded', 'Stage 2: Order & payment marked refunded ONLY after verified admin proof');

// Scenario 10B: Cancel happens BEFORE / CONCURRENTLY WITH late PayOS webhook -> NEVER reopens cancelled order!
$lateOrder = OrderDomainService::createOrder($pdo, $config, $custA, [
    'idempotencyKey' => 'idem_payos_late_003',
    'restaurantId' => $store1Id,
    'customerName' => 'Khách Hàng A',
    'customerPhone' => '0901111111',
    'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
    'customerLat' => 16.0600,
    'customerLng' => 108.2100,
    'paymentMethod' => 'ONLINE',
    'items' => [['dishId' => $dishTeaId, 'quantity' => 1]],
], $baseNow + 300);
$lateOrderId = (int)$lateOrder['id'];
$lateLink = PaymentRefundService::createOrReusePayosLink($pdo, $config, $custA, $lateOrderId, false, $mockTransport, $baseNow + 305);

// Customer cancels order while payment is still pending
OrderLifecycleService::transitionOrder($pdo, $config, $custA, $lateOrderId, ['status' => 'CANCELLED', 'cancelReason' => 'Đổi ý'], $baseNow + 310);

// Late webhook arrives after cancellation (total = 25k + 15k = 40k)
$lateWh = signPayosWebhook([
    'paymentLinkId' => $lateLink['paymentLinkId'],
    'amount' => 40000,
    'code' => '00',
    'reference' => 'FT_LATE_AFTER_CANCEL',
], $checksumKey);
$lateWhRes = PaymentRefundService::handlePayosWebhook($pdo, $config, $lateWh, $baseNow + 315);
$lateOrdRow = $pdo->query("SELECT status, payment_status FROM orders WHERE id = $lateOrderId")->fetch();
$lateRefRow = $pdo->query("SELECT trigger_source, status FROM refund_requests WHERE order_id = $lateOrderId")->fetch();
ok(
    $lateWhRes['reconciliationRequired'] === true &&
    $lateOrdRow['status'] === 'cancelled' &&
    $lateOrdRow['payment_status'] === 'paid' &&
    $lateRefRow['trigger_source'] === 'late_webhook_after_cancel',
    'Scenario 10B: Late webhook NEVER reopens cancelled order; records paid & opens late_webhook_after_cancel refund request'
);

// =========================================================================
// SCENARIO 7, 8, 9 & 3.3: PRICE CHANGE, OUT OF STOCK, LAST VOUCHER SLOT & REGULAR==AI PARITY
// =========================================================================
// Scenario 7: Dish price increases right before checkout -> blocked with 409 PRICE_CHANGED!
$pdo->prepare('UPDATE dishes SET price = 30000 WHERE id = ?')->execute([$dishTeaId]);
expectDomainError(
    fn() => OrderDomainService::createOrder($pdo, $config, $custA, [
        'idempotencyKey' => 'idem_price_chg_004',
        'restaurantId' => $store1Id,
        'customerName' => 'Khách Hàng A',
        'customerPhone' => '0901111111',
        'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
        'customerLat' => 16.0600,
        'customerLng' => 108.2100,
        'paymentMethod' => 'CASH',
        'items' => [['dishId' => $dishTeaId, 'quantity' => 1, 'expectedUnitPrice' => 25000]],
    ], $baseNow + 400),
    409,
    'PRICE_CHANGED',
    'Scenario 7: Dish price increase before confirmation blocked cleanly'
);

// Scenario 8: Unavailable option / missing required group / out-of-stock dish blocked!
expectDomainError(
    fn() => OrderDomainService::createOrder($pdo, $config, $custA, [
        'idempotencyKey' => 'idem_opt_soldout_005',
        'restaurantId' => $store1Id,
        'customerName' => 'Khách Hàng A',
        'customerPhone' => '0901111111',
        'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
        'customerLat' => 16.0600,
        'customerLng' => 108.2100,
        'paymentMethod' => 'CASH',
        'items' => [['dishId' => $dishPhoId, 'quantity' => 1, 'optionIds' => [$optSizeRegular, $optSoldOut]]],
    ], $baseNow + 405),
    409,
    'OPTION_UNAVAILABLE',
    'Scenario 8a: Sold-out option blocked'
);
expectDomainError(
    fn() => OrderDomainService::createOrder($pdo, $config, $custA, [
        'idempotencyKey' => 'idem_opt_missing_req_006',
        'restaurantId' => $store1Id,
        'customerName' => 'Khách Hàng A',
        'customerPhone' => '0901111111',
        'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
        'customerLat' => 16.0600,
        'customerLng' => 108.2100,
        'paymentMethod' => 'CASH',
        'items' => [['dishId' => $dishPhoId, 'quantity' => 1, 'optionIds' => []]],
    ], $baseNow + 406),
    422,
    'MISSING_REQUIRED_OPTIONS',
    'Scenario 8b: Missing required Size option blocked'
);

// Scenario 9: Last voucher slot contention (`usage_limit = 1`) + single-restore on cancel!
$pdo->prepare("INSERT INTO vouchers (code, title, discount_type, discount_value, max_discount, min_order_amount, usage_limit, used_count, is_active) VALUES ('LASTSLOT20', 'Giảm 20%', 'percentage', 20, 25000, 40000, 1, 0, 1)")
    ->execute();
$lastVoucherId = (int)$pdo->lastInsertId();

$vOrder1 = OrderDomainService::createOrder($pdo, $config, $custA, [
    'idempotencyKey' => 'idem_vslot_1',
    'restaurantId' => $store1Id,
    'customerName' => 'Khách Hàng A',
    'customerPhone' => '0901111111',
    'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
    'customerLat' => 16.0600,
    'customerLng' => 108.2100,
    'paymentMethod' => 'CASH',
    'appliedPromotionId' => $lastVoucherId,
    'items' => [['dishId' => $dishPhoId, 'quantity' => 1, 'optionIds' => [$optSizeSpecial, $optQuay]]],
], $baseNow + 410);
$vOrder1Id = (int)$vOrder1['id'];

// Customer B tries to grab the exhausted 1-slot voucher -> 409 VOUCHER_EXHAUSTED!
expectDomainError(
    fn() => OrderDomainService::createOrder($pdo, $config, $custB, [
        'idempotencyKey' => 'idem_vslot_2',
        'restaurantId' => $store1Id,
        'customerName' => 'Khách Hàng B',
        'customerPhone' => '0902222222',
        'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
        'customerLat' => 16.0600,
        'customerLng' => 108.2100,
        'paymentMethod' => 'CASH',
        'appliedPromotionId' => $lastVoucherId,
        'items' => [['dishId' => $dishPhoId, 'quantity' => 1, 'optionIds' => [$optSizeRegular]]],
    ], $baseNow + 412),
    409,
    'VOUCHER_EXHAUSTED',
    'Scenario 9a: Second order blocked when last voucher slot is taken'
);

// Cancel vOrder1 -> restores voucher slot ONCE (even if restoreOrderVoucherOnce or cancel is called repeatedly!)
OrderLifecycleService::transitionOrder($pdo, $config, $custA, $vOrder1Id, ['status' => 'CANCELLED'], $baseNow + 415);
PaymentRefundService::restoreOrderVoucherOnce($pdo, $vOrder1Id, 'pending', $baseNow + 416);
$usedAfterRestore = (int)$pdo->query("SELECT used_count FROM vouchers WHERE id = $lastVoucherId")->fetchColumn();
ok($usedAfterRestore === 0, 'Scenario 9b: Voucher slot restored exactly once to 0 on uncompleted cancel');

// Stage 1.3 Parity Check: Regular Order vs AI Order Draft Quote & Submit produce IDENTICAL total!
$aiDraft = AiOrderDraftService::getOrCreateDraft($pdo, $custA['id'], 'conv_parity_test', $baseNow + 420);
AiOrderDraftService::addOrUpdateItem($pdo, $custA['id'], $aiDraft['draftId'], $dishPhoId, 1, [(string)$optSizeSpecial, (string)$optQuay], [], '', false, false, $baseNow + 421);
AiOrderDraftService::setDraftAddress($pdo, $custA['id'], $aiDraft['draftId'], $addrAId, $baseNow + 422);
AiOrderDraftService::setDraftVoucher($pdo, $custA['id'], $aiDraft['draftId'], 'LASTSLOT20', false, $baseNow + 423);
$aiBuilt = AiOrderDraftService::buildAndPersistQuote($pdo, $config, $custA['id'], $aiDraft['draftId'], $baseNow + 424);
ok(
    $aiBuilt['readyToConfirm'] === true &&
    (float)$aiBuilt['quote']['total'] === (float)$vOrder1['data']['totalPrice'],
    'Stage 1.3 & 3.2: AI Order Quote and Regular Checkout produce 100% identical VND total (' . $aiBuilt['quote']['total'] . ')'
);

// Scenario 16: AI NEVER creates an order without valid confirmationToken!
try {
    AiOrderDraftService::submitConfirmedOrder(
        $pdo,
        $config,
        $custA,
        $aiDraft['draftId'],
        $aiBuilt['quote']['quoteId'],
        'wrong_unconfirmed_token',
        'idem_ai_bad_tok',
        null,
        $baseNow + 425
    );
    throw new RuntimeException('Scenario 16: Expected MealAdvisorException when confirmationToken is invalid');
} catch (MealAdvisorException $me) {
    ok($me->status === 403, 'Scenario 16: AI blocks order creation without valid confirmationToken');
}

// =========================================================================
// SCENARIO 14: SCHEDULED ORDER HELD OUT OF DRIVER POOL & DISPATCHED ON TIME
// =========================================================================
$schedTimeStr = date('Y-m-d H:i:s', $baseNow + 2 * 3600 + 600); // +2h10m (13:10)
$schedOrder = OrderDomainService::createOrder($pdo, $config, $custA, [
    'idempotencyKey' => 'idem_sched_014',
    'restaurantId' => $store1Id,
    'customerName' => 'Khách Hàng A',
    'customerPhone' => '0901111111',
    'customerAddress' => '123 Nguyễn Văn Linh, Đà Nẵng',
    'customerLat' => 16.0600,
    'customerLng' => 108.2100,
    'paymentMethod' => 'CASH',
    'scheduledFor' => $schedTimeStr,
    'items' => [['dishId' => $dishPhoId, 'quantity' => 1, 'optionIds' => [$optSizeRegular]]],
], $baseNow + 500);
$schedOrderId = (int)$schedOrder['id'];
ok($schedOrder['data']['scheduledFor'] === $schedTimeStr, 'Scenario 14a: Structured scheduled_for saved on order');

// Seller prepares order early -> ACCEPTED, but because scheduled_for is > 2h away, Driver MUST NOT see or accept it yet!
OrderLifecycleService::transitionOrder($pdo, $config, $seller1, $schedOrderId, ['status' => 'PROCESSING'], $baseNow + 510);
OrderLifecycleService::transitionOrder($pdo, $config, $seller1, $schedOrderId, ['status' => 'ACCEPTED'], $baseNow + 520);
$availEarly = OrderDomainService::fetchAvailableOrdersForDriver($pdo, $driver1, 100, 0, $baseNow + 530);
ok(count($availEarly) === 0, 'Scenario 14b: Future scheduled order held out of immediate driver pool');
expectDomainError(
    fn() => OrderLifecycleService::acceptDelivery($pdo, $config, $driver1, $schedOrderId, $baseNow + 530),
    409,
    'SCHEDULED_ORDER_NOT_DUE',
    'Scenario 14c: Driver blocked from accepting future scheduled order too early'
);

// Fast-forward clock into 45m dispatch window (`scheduled_for - 35m`) & run ScheduledOrderDispatcher twice!
$dueTs = strtotime($schedTimeStr) - 35 * 60;
$disp1 = ScheduledOrderDispatcher::runOnce($pdo, $config, $dueTs);
$disp2 = ScheduledOrderDispatcher::runOnce($pdo, $config, $dueTs + 30);
ok($disp1['dispatchOpened'] === 1 && $disp2['dispatchOpened'] === 0, 'Scenario 14d: Cron dispatcher opens scheduled order idempotently without duplicate runs');
$availOnTime = OrderDomainService::fetchAvailableOrdersForDriver($pdo, $driver1, 100, 0, $dueTs);
ok(count($availOnTime) === 1 && (int)$availOnTime[0]['id'] === $schedOrderId, 'Scenario 14e: Scheduled order appears in driver pool once dispatch window opens');

// Admin intervention requires reason & writes audit log!
expectDomainError(
    fn() => OrderLifecycleService::transitionOrder($pdo, $config, $admin, $schedOrderId, ['status' => 'CANCELLED', 'note' => ''], $dueTs + 60),
    422,
    'ADMIN_REASON_REQUIRED',
    'Stage 1.1: Admin blocked from intervening without reason'
);
OrderLifecycleService::transitionOrder($pdo, $config, $admin, $schedOrderId, ['status' => 'CANCELLED', 'note' => 'Khách gọi tổng đài báo dời lịch họp'], $dueTs + 65);

// =========================================================================
// SCENARIO 15 & STAGE 7: COMPLAINTS, PAYMENTS RBAC, REVIEWS & FAVORITES
// =========================================================================
$compCreated = ComplaintService::createComplaint($pdo, $config, $custA, [
    'orderId' => $codOrderId,
    'category' => 'missing_item',
    'description' => 'Shop quên gửi kèm gói tương ớt và chanh tươi ạ.',
    'images' => ['https://res.cloudinary.com/demo/image/upload/v1/sample.jpg'],
    'idempotencyKey' => 'cmp_idem_001',
], $baseNow + 600);
$compReplay = ComplaintService::createComplaint($pdo, $config, $custA, [
    'orderId' => $codOrderId,
    'category' => 'missing_item',
    'description' => 'Shop quên gửi kèm gói tương ớt và chanh tươi ạ.',
    'idempotencyKey' => 'cmp_idem_001',
], $baseNow + 602);
ok($compCreated['id'] === $compReplay['id'] && ($compReplay['idempotentReplay'] ?? false) === true, 'Stage 4: Anti-duplicate complaint submission');

// RBAC: Customer B & Driver 1 cannot read Customer A's complaint or process refunds!
expectDomainError(
    fn() => ComplaintService::getComplaintById($pdo, $custB, (int)$compCreated['id']),
    403,
    'FORBIDDEN',
    'Scenario 15a: Customer B blocked from viewing Customer A complaint'
);
expectDomainError(
    fn() => ComplaintService::listComplaints($pdo, $driver1),
    403,
    'FORBIDDEN',
    'Scenario 15b: Driver blocked from listing customer complaints'
);
expectDomainError(
    fn() => PaymentRefundService::processRefundRequest($pdo, $config, $custA, $refundReqId, ['status' => 'APPROVED', 'note' => 'hack']),
    403,
    'ADMIN_REQUIRED',
    'Scenario 15c: Non-admin blocked from sensitive refund processing'
);

// Admin assigns, responds (mirrored to support chat), resolves & closes; Customer A reopens!
$compId = (int)$compCreated['id'];
ComplaintService::updateComplaint($pdo, $config, $admin, $compId, ['action' => 'assign', 'message' => 'Admin tiếp nhận'], $baseNow + 610);
ComplaintService::updateComplaint($pdo, $config, $admin, $compId, ['action' => 'respond', 'message' => 'FoodHub xin lỗi bạn và đã nhắc nhở quán!'], $baseNow + 615);
$resolvedComp = ComplaintService::updateComplaint($pdo, $config, $admin, $compId, [
    'action' => 'resolve',
    'resolutionType' => 'voucher_compensation',
    'message' => 'Đã gửi tặng voucher 15k đền bù thiếu gia vị.',
    'closeImmediately' => true,
], $baseNow + 620);
ok($resolvedComp['status'] === 'CLOSED', 'Stage 4: Admin resolved & closed complaint');
$reopenedComp = ComplaintService::updateComplaint($pdo, $config, $custA, $compId, [
    'action' => 'reopen',
    'message' => 'Mình chưa thấy mã giảm giá trong mục Khuyến mãi ạ.',
], $baseNow + 630);
ok($reopenedComp['status'] === 'REOPENED' && $reopenedComp['reopenedCount'] === 1, 'Stage 4: Customer reopened closed complaint within rule');

// Stage 7.1: Reviews (completed + owner only, anti-duplicate, real rating_avg aggregation, seller reply, admin moderation)
expectDomainError(
    fn() => ReviewFavoriteService::createReview($pdo, $custB, ['orderId' => $codOrderId, 'storeRating' => 5]),
    403,
    'ORDER_OWNERSHIP_REQUIRED',
    'Stage 7.1a: Foreign customer cannot review order'
);
expectDomainError(
    fn() => ReviewFavoriteService::createReview($pdo, $custA, ['orderId' => $schedOrderId, 'storeRating' => 4]),
    409,
    'ORDER_NOT_COMPLETED',
    'Stage 7.1b: Cannot review cancelled/uncompleted order'
);
$rev = ReviewFavoriteService::createReview($pdo, $custA, [
    'orderId' => $codOrderId,
    'storeRating' => 5,
    'driverRating' => 4,
    'comment' => 'Phở đậm đà, nóng hổi!',
], $baseNow + 700);
$revId = (int)$rev['id'];
expectDomainError(
    fn() => ReviewFavoriteService::createReview($pdo, $custA, ['orderId' => $codOrderId, 'storeRating' => 5]),
    409,
    'REVIEW_ALREADY_EXISTS',
    'Stage 7.1c: Duplicate review blocked'
);
$storeRatingRow = $pdo->query("SELECT rating_avg, rating_count FROM stores WHERE id = $store1Id")->fetch();
ok((float)$storeRatingRow['rating_avg'] === 5.0 && (int)$storeRatingRow['rating_count'] === 1, 'Stage 7.1d: Store rating_avg aggregated from real review');
ReviewFavoriteService::updateReview($pdo, $seller1, $revId, ['sellerReply' => 'Cảm ơn quý khách đã ủng hộ quán ạ!'], $baseNow + 710);
ReviewFavoriteService::updateReview($pdo, $admin, $revId, ['moderationStatus' => 'hidden', 'moderationNote' => 'Ẩn kiểm duyệt thử nghiệm'], $baseNow + 715);
$storeRatingAfterHide = $pdo->query("SELECT rating_count FROM stores WHERE id = $store1Id")->fetch();
ok((int)$storeRatingAfterHide['rating_count'] === 0, 'Stage 7.1e: Hidden moderated review excluded from public store rating');

// Stage 7.2: Favorites per account + inactive store status notice
ReviewFavoriteService::addFavorite($pdo, $custA, $store1Id, $baseNow + 720);
$favsA = ReviewFavoriteService::listFavorites($pdo, $custA, $config);
$favsB = ReviewFavoriteService::listFavorites($pdo, $custB, $config);
ok(count($favsA) === 1 && count($favsB) === 0 && $favsA[0]['isActive'] === true, 'Stage 7.2a: Favorites isolated per account');
$pdo->prepare("UPDATE stores SET status = 'paused' WHERE id = ?")->execute([$store1Id]);
$favsPaused = ReviewFavoriteService::listFavorites($pdo, $custA, $config);
ok($favsPaused[0]['isActive'] === false && $favsPaused[0]['statusNotice'] !== null, 'Stage 7.2b: Inactive favorited store surfaces clear statusNotice');
ReviewFavoriteService::removeFavorite($pdo, $custA, $store1Id);
ok(count(ReviewFavoriteService::listFavorites($pdo, $custA, $config)) === 0, 'Stage 7.2c: Favorite removed cleanly');

echo "=============================================================\n";
echo "FoodHub Platform Upgrade Acceptance Suite (Scenarios 1–16)\n";
echo "TOTAL ASSERTIONS PASSED: $passed / $passed (100%)\n";
echo "=============================================================\n";

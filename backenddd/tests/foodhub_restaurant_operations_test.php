<?php
declare(strict_types=1);

/**
 * FoodHub Restaurant Operations & RBAC Verification Suite
 * Verifies:
 *  1. Store pause presets (15m/30m/60m/end_of_day/resume), blocking immediate orders while preserving active orders,
 *     respecting weekly schedule after expiry, and blocking resume when store is locked by Admin.
 *  2. Order prep-time selection on accept + updateOrderPrepTime audit log without altering order total/fees.
 *  3. Merchant handover confirmation (assigned driver + handover_code distinct from customer OTP + bag count + NEVER completes order + idempotent).
 *  4. Granular store_staff RBAC (orders/menu/finance/staff capabilities, 403 for unauthorized staff, no self-escalation).
 *  5. Merchant Finance period filter consistency (todaySummary == periodSummary for today, excludes shipping/service fees, hides FoodHub margin).
 */

date_default_timezone_set('Asia/Ho_Chi_Minh');

require_once __DIR__ . '/../domain/DomainException.php';
require_once __DIR__ . '/../domain/StoreHoursService.php';
require_once __DIR__ . '/../domain/FinancialEngineService.php';
require_once __DIR__ . '/../domain/MerchantSettlementService.php';
require_once __DIR__ . '/../domain/OrderDomainService.php';
require_once __DIR__ . '/../domain/OrderLifecycleService.php';

$pass = 0;
$fail = 0;
function check(bool $cond, string $msg): void {
    global $pass, $fail;
    if ($cond) {
        $pass++;
    } else {
        $fail++;
        fwrite(STDERR, "FAIL: $msg\n");
    }
}
function checkThrows(callable $fn, int $expectedStatus, string $expectedCode, string $msg): void {
    global $pass, $fail;
    try {
        $fn();
        $fail++;
        fwrite(STDERR, "FAIL (no exception): $msg\n");
    } catch (FoodHubDomainException $e) {
        if ($e->httpStatus === $expectedStatus && $e->errorCode === $expectedCode) {
            $pass++;
        } else {
            $fail++;
            fwrite(STDERR, "FAIL ($msg): expected {$expectedStatus}/{$expectedCode}, got {$e->httpStatus}/{$e->errorCode} ({$e->getMessage()})\n");
        }
    }
}

$pdo = new PDO('sqlite::memory:');
$pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
$pdo->setAttribute(PDO::ATTR_DEFAULT_FETCH_MODE, PDO::FETCH_ASSOC);

$ddl = [
    "CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, firebase_uid TEXT, name TEXT, email TEXT, phone TEXT, role TEXT, status TEXT DEFAULT 'active', deleted_at TEXT NULL)",
    "CREATE TABLE merchants (id INTEGER PRIMARY KEY AUTOINCREMENT, owner_user_id INTEGER, brand_name TEXT, status TEXT DEFAULT 'active')",
    "CREATE TABLE stores (id INTEGER PRIMARY KEY AUTOINCREMENT, merchant_id INTEGER, name TEXT, address_line TEXT, latitude REAL, longitude REAL, open_time TEXT DEFAULT '08:00', close_time TEXT DEFAULT '22:00', avg_prep_minutes INTEGER DEFAULT 20, is_open INTEGER DEFAULT 1, status TEXT DEFAULT 'active', closed_until TEXT NULL, closure_reason TEXT NULL, cover_url TEXT NULL, updated_at TEXT NULL, deleted_at TEXT NULL)",
    "CREATE TABLE store_opening_hours (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, weekday INTEGER, is_closed INTEGER DEFAULT 0, open_time TEXT, close_time TEXT, break_start TEXT NULL, break_end TEXT NULL)",
    "CREATE TABLE store_staff (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, user_id INTEGER, staff_role TEXT DEFAULT 'staff', can_manage_orders INTEGER NULL, can_manage_menu INTEGER NULL, can_view_finance INTEGER NULL, can_manage_staff INTEGER NULL, is_active INTEGER DEFAULT 1, created_at TEXT DEFAULT CURRENT_TIMESTAMP)",
    "CREATE TABLE dishes (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, name TEXT, price REAL, image_url TEXT NULL, is_available INTEGER DEFAULT 1, paused_until TEXT NULL, is_hidden INTEGER DEFAULT 0, sort_order INTEGER DEFAULT 0, stock_quantity INTEGER NULL, deleted_at TEXT NULL)",
    "CREATE TABLE option_groups (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, name TEXT, min_select INTEGER DEFAULT 0, max_select INTEGER DEFAULT 1)",
    "CREATE TABLE options (id INTEGER PRIMARY KEY AUTOINCREMENT, option_group_id INTEGER, name TEXT, extra_price REAL DEFAULT 0, is_available INTEGER DEFAULT 1, sort_order INTEGER DEFAULT 0)",
    "CREATE TABLE dish_option_groups (dish_id INTEGER, option_group_id INTEGER, sort_order INTEGER DEFAULT 0)",
    "CREATE TABLE vouchers (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER NULL, funding_source TEXT NULL, code TEXT, title TEXT, discount_type TEXT, discount_value REAL, max_discount REAL NULL, min_order_amount REAL DEFAULT 0, usage_limit INTEGER NULL, used_count INTEGER DEFAULT 0, starts_at TEXT NULL, ends_at TEXT NULL, is_active INTEGER DEFAULT 1)",
    "CREATE TABLE orders (id INTEGER PRIMARY KEY AUTOINCREMENT, code TEXT UNIQUE, customer_id INTEGER, store_id INTEGER, status TEXT DEFAULT 'pending', receiver_name TEXT, receiver_phone TEXT, delivery_address TEXT, delivery_lat REAL, delivery_lng REAL, customer_note TEXT NULL, subtotal REAL, delivery_fee REAL, service_fee REAL DEFAULT 0, discount_amount REAL DEFAULT 0, total_amount REAL, payment_method TEXT, payment_status TEXT DEFAULT 'pending', scheduled_for TEXT NULL, prep_minutes INTEGER NULL, estimated_ready_at TEXT NULL, placed_at TEXT, accepted_at TEXT NULL, ready_at TEXT NULL, handover_code TEXT NULL, handover_bag_count INTEGER DEFAULT 1, handover_confirmed_at TEXT NULL, handover_confirmed_by_user_id INTEGER NULL, handover_checklist_json TEXT NULL, picked_up_at TEXT NULL, delivered_at TEXT NULL, cancelled_at TEXT NULL, cancel_reason TEXT NULL, created_at TEXT, updated_at TEXT)",
    "CREATE TABLE order_items (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, dish_id INTEGER, dish_name TEXT, unit_price REAL, quantity INTEGER, line_total REAL, note TEXT NULL, created_at TEXT)",
    "CREATE TABLE order_item_options (id INTEGER PRIMARY KEY AUTOINCREMENT, order_item_id INTEGER, option_id INTEGER, option_name TEXT, extra_price REAL)",
    "CREATE TABLE order_status_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, status TEXT, note TEXT, actor_user_id INTEGER, created_at TEXT)",
    "CREATE TABLE order_vouchers (order_id INTEGER, voucher_id INTEGER, discount_amount REAL, voucher_state TEXT DEFAULT 'applied', restored_at TEXT NULL)",
    "CREATE TABLE order_idempotency (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER, idempotency_key TEXT, payload_hash TEXT, order_id INTEGER NULL, status TEXT, response_json TEXT NULL, created_at TEXT, updated_at TEXT)",
    "CREATE TABLE drivers (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER, vehicle_plate TEXT DEFAULT '43A-12345', work_status TEXT DEFAULT 'available', completed_trips INTEGER DEFAULT 0, updated_at TEXT NULL)",
    "CREATE TABLE deliveries (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, driver_id INTEGER NULL, status TEXT DEFAULT 'unassigned', delivery_fee REAL DEFAULT 0, driver_earning REAL DEFAULT 0, estimated_distance_km REAL NULL, route_distance_km REAL NULL, estimated_minutes INTEGER NULL, assigned_at TEXT NULL, accepted_at TEXT NULL, picked_up_at TEXT NULL, delivered_at TEXT NULL, created_at TEXT, updated_at TEXT)",
    "CREATE TABLE delivery_otps (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, otp_hash TEXT, expires_at TEXT, verified_at TEXT NULL)",
    "CREATE TABLE payments (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, provider TEXT, method TEXT, amount REAL, status TEXT DEFAULT 'pending', paid_at TEXT NULL, created_at TEXT, updated_at TEXT)",
    "CREATE TABLE activity_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, actor_user_id INTEGER, store_id INTEGER, type TEXT, title TEXT, description TEXT, details TEXT NULL, created_at TEXT)",
    "CREATE TABLE fee_policy_versions (id INTEGER PRIMARY KEY AUTOINCREMENT, policy_code TEXT, title TEXT, commission_rate_bps INTEGER, customer_service_fee_vnd INTEGER, driver_payout_rate_bps INTEGER DEFAULT 8500, rounding_mode TEXT DEFAULT 'half_up', tax_mode TEXT DEFAULT 'none', tax_rate_bps INTEGER DEFAULT 0, status TEXT DEFAULT 'active', is_locked INTEGER DEFAULT 1, effective_from TEXT, effective_to TEXT NULL, change_reason TEXT DEFAULT 'seed', created_by_user_id INTEGER, created_at TEXT, updated_at TEXT)",
    "CREATE TABLE store_commission_agreements (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, agreement_code TEXT, commission_rate_bps INTEGER, custom_service_fee_vnd INTEGER NULL, status TEXT DEFAULT 'pending_confirmation', is_locked INTEGER DEFAULT 0, effective_from TEXT, effective_to TEXT NULL, merchant_confirmed_at TEXT NULL, admin_approved_at TEXT NULL)",
    "CREATE TABLE order_financial_snapshots (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL UNIQUE, store_id INTEGER NOT NULL, customer_id INTEGER NOT NULL, snapshot_source TEXT NOT NULL DEFAULT 'checkout_regular', fee_policy_id INTEGER NULL, fee_policy_code TEXT NOT NULL, store_agreement_id INTEGER NULL, rounding_mode TEXT NOT NULL DEFAULT 'HALF_UP_VND', items_gross_vnd INTEGER NOT NULL, merchant_funded_item_discount_vnd INTEGER NOT NULL DEFAULT 0, merchant_funded_shipping_discount_vnd INTEGER NOT NULL DEFAULT 0, platform_item_discount_vnd INTEGER NOT NULL DEFAULT 0, platform_shipping_discount_vnd INTEGER NOT NULL DEFAULT 0, platform_service_fee_discount_vnd INTEGER NOT NULL DEFAULT 0, platform_funded_discount_vnd INTEGER NOT NULL DEFAULT 0, voucher_id INTEGER NULL, voucher_code TEXT NULL, voucher_funding_source TEXT NOT NULL DEFAULT 'none', commission_base_vnd INTEGER NOT NULL, commission_rate_bps INTEGER NOT NULL, merchant_commission_vnd INTEGER NOT NULL, merchant_other_deduction_vnd INTEGER NOT NULL DEFAULT 0, merchant_payable_vnd INTEGER NOT NULL, shipping_fee_gross_vnd INTEGER NOT NULL, driver_payout_rate_bps INTEGER NOT NULL, driver_payable_vnd INTEGER NOT NULL, delivery_spread_vnd INTEGER NOT NULL, customer_service_fee_gross_vnd INTEGER NOT NULL DEFAULT 0, tax_mode TEXT NOT NULL DEFAULT 'none', tax_rate_bps INTEGER NOT NULL DEFAULT 0, tax_amount_vnd INTEGER NOT NULL DEFAULT 0, customer_payable_vnd INTEGER NOT NULL, payment_method TEXT NOT NULL, payment_cost_status TEXT NOT NULL DEFAULT 'unknown', payment_processing_cost_vnd INTEGER NULL DEFAULT NULL, other_variable_cost_vnd INTEGER NOT NULL DEFAULT 0, provisional_contribution_margin_vnd INTEGER NOT NULL, final_contribution_margin_vnd INTEGER NULL DEFAULT NULL, balance_check_delta_vnd INTEGER NOT NULL DEFAULT 0, recognition_state TEXT NOT NULL DEFAULT 'quoted_obligation', locked_at TEXT NOT NULL, recognized_at TEXT NULL, voided_at TEXT NULL, created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP)",
    "CREATE TABLE platform_financial_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, event_key TEXT NOT NULL UNIQUE, idempotency_key TEXT NULL UNIQUE, payload_hash TEXT NULL, order_id INTEGER NULL, store_id INTEGER NULL, driver_id INTEGER NULL, refund_request_id INTEGER NULL, reversal_of_entry_id INTEGER NULL UNIQUE, entry_category TEXT NOT NULL, direction TEXT NOT NULL, amount_vnd INTEGER NOT NULL, signed_revenue_vnd INTEGER NOT NULL DEFAULT 0, signed_cost_vnd INTEGER NOT NULL DEFAULT 0, signed_cash_in_vnd INTEGER NOT NULL DEFAULT 0, signed_cash_out_vnd INTEGER NOT NULL DEFAULT 0, effective_at TEXT NOT NULL, reference_code TEXT NULL, description TEXT NOT NULL, created_by_user_id INTEGER NULL, created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP)",
    "CREATE TABLE merchant_settlement_periods (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, period_code TEXT, period_start TEXT, period_end TEXT, items_gross_vnd INTEGER DEFAULT 0, merchant_discount_vnd INTEGER DEFAULT 0, commission_vnd INTEGER DEFAULT 0, refund_deduction_vnd INTEGER DEFAULT 0, adjustment_vnd INTEGER DEFAULT 0, net_payable_vnd INTEGER DEFAULT 0, paid_amount_vnd INTEGER DEFAULT 0, remaining_payable_vnd INTEGER DEFAULT 0, status TEXT DEFAULT 'open', closed_by_user_id INTEGER NULL, closed_at TEXT NULL, note TEXT NULL, created_at TEXT, updated_at TEXT)",
    "CREATE TABLE merchant_ledger_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, order_id INTEGER NULL, settlement_period_id INTEGER, event_key TEXT UNIQUE, entry_type TEXT, items_gross_vnd INTEGER DEFAULT 0, merchant_discount_vnd INTEGER DEFAULT 0, commission_vnd INTEGER DEFAULT 0, payable_delta_vnd INTEGER DEFAULT 0, reference_code TEXT NULL, description TEXT, effective_at TEXT, created_by_user_id INTEGER NULL, created_at TEXT)",
    "CREATE TABLE merchant_payouts (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, settlement_period_id INTEGER, idempotency_key TEXT UNIQUE, payload_hash TEXT, amount_vnd INTEGER, reference_code TEXT, status TEXT DEFAULT 'recorded_paid', paid_at TEXT, note TEXT NULL, created_by_user_id INTEGER, created_at TEXT)",
    "CREATE TABLE merchant_settlement_inquiries (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, settlement_period_id INTEGER NULL, order_id INTEGER NULL, created_by_user_id INTEGER, idempotency_key TEXT NULL, subject TEXT, message TEXT, status TEXT DEFAULT 'open', admin_reply TEXT NULL, created_at TEXT, updated_at TEXT)",
    "CREATE TABLE settlement_periods (id INTEGER PRIMARY KEY AUTOINCREMENT, driver_id INTEGER NOT NULL, period_code TEXT NOT NULL, period_start TEXT NOT NULL, period_end TEXT NOT NULL, gross_shipping_fee REAL NOT NULL DEFAULT 0, driver_earning REAL NOT NULL DEFAULT 0, cod_collected REAL NOT NULL DEFAULT 0, cod_remitted REAL NOT NULL DEFAULT 0, platform_payable REAL NOT NULL DEFAULT 0, driver_payable REAL NOT NULL DEFAULT 0, adjustment_amount REAL NOT NULL DEFAULT 0, status TEXT NOT NULL DEFAULT 'open', settled_by_user_id INTEGER NULL, settlement_reference TEXT NULL, note TEXT NULL, settled_at TEXT NULL, created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TEXT NULL DEFAULT CURRENT_TIMESTAMP, UNIQUE (driver_id, period_code))",
    "CREATE TABLE driver_ledger_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, driver_id INTEGER NOT NULL, order_id INTEGER NULL, settlement_period_id INTEGER NULL, idempotency_key TEXT NULL UNIQUE, payload_hash TEXT NULL, reversal_of_entry_id INTEGER NULL UNIQUE, entry_type TEXT NOT NULL, shipping_fee_paid_by_customer REAL NOT NULL DEFAULT 0, driver_earning_amount REAL NOT NULL DEFAULT 0, cod_collected_amount REAL NOT NULL DEFAULT 0, driver_payable_delta REAL NOT NULL DEFAULT 0, platform_payable_delta REAL NOT NULL DEFAULT 0, description TEXT NOT NULL, reference_code TEXT NULL, created_by_user_id INTEGER NULL, created_at TEXT NULL DEFAULT CURRENT_TIMESTAMP, UNIQUE (order_id, entry_type))",
];
foreach ($ddl as $sql) {
    $pdo->exec($sql);
}

$now = strtotime(date('Y-m-d') . ' 10:00:00');
$nowStr = date('Y-m-d H:i:s', $now);

$pdo->exec("INSERT INTO users (id, firebase_uid, name, email, phone, role) VALUES
    (1, 'uid_owner', 'Chủ Quán A', 'owner@test.com', '0901111111', 'seller'),
    (2, 'uid_staff', 'Nhân Viên Bếp', 'staff@test.com', '0902222222', 'seller'),
    (3, 'uid_cust', 'Khách Hàng C', 'cust@test.com', '0903333333', 'customer'),
    (4, 'uid_drv', 'Tài Xế D', 'drv@test.com', '0904444444', 'driver'),
    (5, 'uid_admin', 'Admin E', 'admin@test.com', '0905555555', 'admin')");
$pdo->exec("INSERT INTO merchants (id, owner_user_id, brand_name) VALUES (1, 1, 'Bún Bò Huế Ngon')");
$pdo->exec("INSERT INTO stores (id, merchant_id, name, address_line, latitude, longitude, open_time, close_time, avg_prep_minutes, is_open, status) VALUES
    (1, 1, 'Bún Bò Huế Ngon', '12 Lê Duẩn, Đà Nẵng', 16.07, 108.22, '08:00', '22:00', 20, 1, 'active')");
$pdo->exec("INSERT INTO drivers (id, user_id, vehicle_plate, work_status) VALUES (1, 4, '43C1-99887', 'available')");
$pdo->exec("INSERT INTO dishes (id, store_id, name, price, is_available) VALUES (10, 1, 'Bún bò đặc biệt', 50000, 1)");
$pdo->exec("INSERT INTO fee_policy_versions (id, policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps, rounding_mode, status, is_locked, effective_from, created_by_user_id, created_at, updated_at)
    VALUES (1, 'FH_STD_2026_V1', 'Chuẩn 10%', 1000, 2000, 8500, 'half_up', 'active', 1, '2026-01-01 00:00:00', 5, '$nowStr', '$nowStr')");

$owner = ['id' => 1, 'role' => 'seller', 'name' => 'Chủ Quán A', 'phone' => '0901111111'];
$staff = ['id' => 2, 'role' => 'seller', 'name' => 'Nhân Viên Bếp', 'phone' => '0902222222'];
$customer = ['id' => 3, 'role' => 'customer', 'name' => 'Khách Hàng C', 'phone' => '0903333333'];
$driver = ['id' => 4, 'role' => 'driver', 'name' => 'Tài Xế D', 'phone' => '0904444444'];
$config = ['delivery_fee' => 20000];

// 1. Place order #1 while store is open
$created = OrderDomainService::createOrder($pdo, $config, $customer, [
    'restaurantId' => '1',
    'paymentMethod' => 'CASH',
    'receiverName' => 'Khách C',
    'receiverPhone' => '0903333333',
    'customerAddress' => '99 Nguyễn Văn Linh, Đà Nẵng',
    'customerLat' => 16.06,
    'customerLng' => 108.21,
    'items' => [['dishId' => '10', 'quantity' => 2]],
    'idempotencyKey' => 'idem-rest-1',
], $now);
$orderId = (int)$created['id'];
check($orderId > 0, 'Order #1 created while store open');

// 2. Pause store for 30 minutes -> blocks NEW immediate orders, does NOT cancel order #1
$paused = StoreHoursService::pauseStore($pdo, $owner, 1, ['preset' => '30m', 'reason' => 'Quá tải giờ cao điểm'], $now);
check($paused['operationalStatus'] === 'PAUSED', 'Store enters PAUSED status');
check($paused['isAcceptingImmediate'] === false, 'Store stops accepting immediate orders');

checkThrows(function () use ($pdo, $config, $customer, $now) {
    OrderDomainService::createOrder($pdo, $config, $customer, [
        'restaurantId' => '1',
        'paymentMethod' => 'CASH',
        'receiverName' => 'Khách C',
        'receiverPhone' => '0903333333',
        'customerAddress' => '99 Nguyễn Văn Linh',
        'items' => [['dishId' => '10', 'quantity' => 1]],
        'idempotencyKey' => 'idem-rest-blocked',
    ], $now + 60);
}, 409, 'STORE_TEMPORARILY_CLOSED', 'Immediate order blocked while store paused');

// 3. Existing order #1 is still actionable while paused! Accept with 25 min prep time
$tAccept = OrderLifecycleService::transitionOrder($pdo, $config, $owner, $orderId, ['status' => 'PROCESSING', 'prepMinutes' => 25], $now + 120);
check($tAccept['status'] === 'PROCESSING', 'Existing order #1 accepted during pause');
check($tAccept['prepMinutes'] === 25, 'Prep minutes persisted as 25');
check($tAccept['estimatedReadyAt'] === date('Y-m-d H:i:s', $now + 120 + 25 * 60), 'Estimated ready timestamp exact');

// Update prep time while processing -> updates estimatedReadyAt & logs without changing order amount
$beforeTotal = (float)$pdo->query("SELECT total_amount FROM orders WHERE id = $orderId")->fetchColumn();
$updPrep = OrderLifecycleService::updateOrderPrepTime($pdo, $config, $owner, $orderId, ['prepMinutes' => 30, 'reason' => 'Đông khách'], $now + 180);
$afterTotal = (float)$pdo->query("SELECT total_amount FROM orders WHERE id = $orderId")->fetchColumn();
check($updPrep['prepMinutes'] === 30, 'Updated prep minutes to 30');
check($beforeTotal === $afterTotal, 'Updating prep time NEVER changes order total');

// 4. Mark ready -> generates handoverCode, driver accepts, merchant confirms handover (NEVER marks completed!)
$tReady = OrderLifecycleService::transitionOrder($pdo, $config, $owner, $orderId, ['status' => 'ACCEPTED'], $now + 600);
check($tReady['status'] === 'ACCEPTED' && !empty($tReady['handoverCode']), 'Ready status sets handoverCode');

checkThrows(function () use ($pdo, $config, $owner, $orderId, $now) {
    OrderLifecycleService::confirmMerchantHandover($pdo, $config, $owner, $orderId, ['bagCount' => 2], $now + 610);
}, 409, 'DRIVER_NOT_ASSIGNED', 'Cannot confirm handover before driver is assigned');

OrderLifecycleService::acceptDelivery($pdo, $config, $driver, $orderId, $now + 620);
$ho = OrderLifecycleService::confirmMerchantHandover($pdo, $config, $owner, $orderId, [
    'bagCount' => 2,
    'handoverCode' => $tReady['handoverCode'],
    'checklist' => ['Đủ món', 'Đủ dụng cụ ăn'],
], $now + 630);
check($ho['ok'] === true && $ho['noop'] === false, 'Merchant handover confirmed');
check($ho['status'] === 'ACCEPTED', 'Handover NEVER marks order as COMPLETED');
check($ho['handoverBagCount'] === 2, 'Bag count saved');

$hoReplay = OrderLifecycleService::confirmMerchantHandover($pdo, $config, $owner, $orderId, ['bagCount' => 2], $now + 635);
check($hoReplay['noop'] === true, 'Repeated handover confirmation is idempotent');

// 5. Resume store respects weekly schedule & Admin lock
$resumed = StoreHoursService::pauseStore($pdo, $owner, 1, ['preset' => 'resume'], $now + 700);
check($resumed['operationalStatus'] === 'OPEN', 'Resumed store is OPEN within schedule');

// Set custom schedule 08:00-22:00 for Monday (2026-11-30 is Monday = weekday 1), check after hours at 23:00
StoreHoursService::saveStoreSchedule($pdo, $owner, 1, [
    'weeklyHours' => [['weekday' => 1, 'openTime' => '08:00', 'closeTime' => '22:00', 'isClosed' => false]],
]);
$lateStatus = StoreHoursService::computeOperationalStatus($pdo, $pdo->query('SELECT * FROM stores WHERE id = 1')->fetch(), strtotime('2026-11-30 23:00:00'));
check($lateStatus['operationalStatus'] === 'OUTSIDE_HOURS', 'Outside weekly schedule reports OUTSIDE_HOURS even when not paused');

// Admin locks store -> merchant CANNOT resume
$pdo->exec("UPDATE stores SET status = 'suspended' WHERE id = 1");
checkThrows(function () use ($pdo, $owner, $now) {
    StoreHoursService::pauseStore($pdo, $owner, 1, ['preset' => 'resume'], $now + 800);
}, 409, 'STORE_LOCKED_BY_ADMIN', 'Cannot resume admin-locked store');
$pdo->exec("UPDATE stores SET status = 'active' WHERE id = 1");

// 6. Granular Staff RBAC
$staffList = StoreHoursService::upsertStoreStaff($pdo, $owner, 1, [
    'email' => 'staff@test.com',
    'staffRole' => 'staff',
    'canManageOrders' => true,
    'canManageMenu' => false,
    'canViewFinance' => false,
    'canManageStaff' => false,
]);
check(count($staffList) === 1 && $staffList[0]['canViewFinance'] === false, 'Staff created with orders-only capability');
check(StoreHoursService::hasCapability($pdo, $staff, 1, 'canManageOrders') === true, 'Staff can manage orders');
check(StoreHoursService::hasCapability($pdo, $staff, 1, 'canManageMenu') === false, 'Staff cannot manage menu');
checkThrows(function () use ($pdo, $staff, $config) {
    MerchantSettlementService::getStoreFinanceOverview($pdo, $staff, 1, $config);
}, 403, 'STORE_FORBIDDEN', 'Staff without finance capability gets 403 on store finance');
checkThrows(function () use ($pdo, $staff) {
    StoreHoursService::upsertStoreStaff($pdo, $staff, 1, ['email' => 'staff@test.com', 'staffRole' => 'manager']);
}, 403, 'OWNER_REQUIRED', 'Staff cannot self-escalate');

// 7. Complete order #1 and verify Finance consistency (Today == Period for today, excludes shipping/service fee, no internal margin)
OrderLifecycleService::transitionOrder($pdo, $config, $driver, $orderId, ['status' => 'SHIPPING'], $now + 900);
OrderLifecycleService::transitionOrder($pdo, $config, $driver, $orderId, ['status' => 'COMPLETED'], $now + 1200);

$todayStr = date('Y-m-d', $now);
$fin = MerchantSettlementService::getStoreFinanceOverview($pdo, $owner, 1, $config, ['from' => $todayStr, 'to' => $todayStr]);
check($fin['todaySummary']['itemsGrossVnd'] === 100000, 'Today itemsGross == 100.000đ (excludes 20k shipping + 2k service fee)');
check($fin['todaySummary']['commissionVnd'] === 10000, 'Today commission == 10.000đ (10%)');
check($fin['todaySummary']['netPayableVnd'] === 90000, 'Today netPayable == 90.000đ');
check($fin['todaySummary']['netPayableVnd'] === $fin['periodSummary']['netPayableVnd'], 'Overview todaySummary matches Finance periodSummary exactly');
check(!array_key_exists('finalContributionMarginVnd', $fin['summary']), 'Internal FoodHub contribution margin NOT exposed to merchant');

// Verify hydrated seller order includes merchantNetPayableVnd, driverName, handoverConfirmedAt, and NEVER leaks customer OTP
$sellerOrders = OrderDomainService::fetchOrders($pdo, $owner, null, 20, 0);
check(count($sellerOrders) === 1, 'Seller sees their store order');
check($sellerOrders[0]['merchantNetPayableVnd'] === 90000, 'Hydrated seller order carries exact 90.000đ net payable');
check($sellerOrders[0]['driverName'] === 'Tài Xế D', 'Hydrated seller order carries driverName');
check(!empty($sellerOrders[0]['handoverConfirmedAt']), 'Hydrated seller order carries handoverConfirmedAt');
check(!array_key_exists('otpCode', $sellerOrders[0]), 'Customer OTP never exposed to seller');

echo "=============================================================\n";
echo "FoodHub Restaurant Operations & RBAC Suite\n";
echo "TOTAL ASSERTIONS PASSED: $pass / " . ($pass + $fail) . "\n";
echo "=============================================================\n";
exit($fail > 0 ? 1 : 0);

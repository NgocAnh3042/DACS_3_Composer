<?php
declare(strict_types=1);

/**
 * Phase 2 Backend Acceptance Test:
 *  - 3.2 Merchant Copilot (real analytics insights + Vietnamese review reply drafts)
 *  - 2.2 Shipper Batch Delivery (max 2 nearby orders, rejects 3rd & far routes, safe work_status release)
 *  - 2.3 Automated Cron Maintenance (expire stale pending_payment + restore voucher + clear expired pauses)
 */

require_once __DIR__ . '/../domain/DomainException.php';
require_once __DIR__ . '/../domain/StoreHoursService.php';
require_once __DIR__ . '/../domain/ShipperLedgerService.php';
require_once __DIR__ . '/../domain/FinancialEngineService.php';
require_once __DIR__ . '/../domain/OrderDomainService.php';
require_once __DIR__ . '/../domain/OrderLifecycleService.php';
require_once __DIR__ . '/../domain/MerchantCopilotService.php';
require_once __DIR__ . '/../tools/cron-maintenance.php';

$pass = 0;
$fail = 0;
function assertTrue(bool $cond, string $label): void {
    global $pass, $fail;
    if ($cond) { $pass++; } else { $fail++; fwrite(STDERR, "[FAIL] $label\n"); }
}
function assertEq(mixed $expected, mixed $actual, string $label): void {
    assertTrue($expected === $actual, "$label (expected=" . json_encode($expected) . ", actual=" . json_encode($actual) . ")");
}

date_default_timezone_set('Asia/Ho_Chi_Minh');
$now = strtotime('2026-12-01 12:00:00');
$nowStr = date('Y-m-d H:i:s', $now);

$pdo = new PDO('sqlite::memory:');
$pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
$pdo->setAttribute(PDO::ATTR_DEFAULT_FETCH_MODE, PDO::FETCH_ASSOC);

$pdo->exec("
CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, firebase_uid TEXT, name TEXT, email TEXT, phone TEXT, role TEXT, status TEXT DEFAULT 'active');
CREATE TABLE merchants (id INTEGER PRIMARY KEY AUTOINCREMENT, owner_user_id INTEGER, brand_name TEXT);
CREATE TABLE stores (id INTEGER PRIMARY KEY AUTOINCREMENT, merchant_id INTEGER, name TEXT, address_line TEXT, latitude REAL, longitude REAL, open_time TEXT DEFAULT '08:00', close_time TEXT DEFAULT '22:00', avg_prep_minutes INTEGER DEFAULT 20, rating_avg REAL DEFAULT 4.4, rating_count INTEGER DEFAULT 10, is_open INTEGER DEFAULT 1, closed_until TEXT NULL, closure_reason TEXT NULL, status TEXT DEFAULT 'active', deleted_at TEXT NULL);
CREATE TABLE store_staff (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, user_id INTEGER, staff_role TEXT, can_manage_orders INTEGER DEFAULT 1, can_manage_menu INTEGER DEFAULT 1, can_view_finance INTEGER DEFAULT 1, can_manage_staff INTEGER DEFAULT 1, is_active INTEGER DEFAULT 1);
CREATE TABLE dishes (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER, name TEXT, price REAL, is_available INTEGER DEFAULT 1, paused_until TEXT NULL, deleted_at TEXT NULL);
CREATE TABLE dish_reviews (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, dish_id INTEGER, rating INTEGER, comment TEXT);
CREATE TABLE reviews (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, store_id INTEGER, customer_id INTEGER, store_rating INTEGER, comment TEXT, seller_reply TEXT NULL, moderation_status TEXT DEFAULT 'visible', created_at TEXT DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE vouchers (id INTEGER PRIMARY KEY AUTOINCREMENT, code TEXT, used_count INTEGER DEFAULT 0);
CREATE TABLE order_vouchers (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, voucher_id INTEGER, discount_amount REAL DEFAULT 0, voucher_state TEXT DEFAULT 'applied', restored_at TEXT NULL);
CREATE TABLE drivers (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER, vehicle_plate TEXT, work_status TEXT DEFAULT 'available', completed_trips INTEGER DEFAULT 0, updated_at TEXT);
CREATE TABLE orders (id INTEGER PRIMARY KEY AUTOINCREMENT, code TEXT, customer_id INTEGER, store_id INTEGER, status TEXT, payment_method TEXT DEFAULT 'cash', payment_status TEXT DEFAULT 'pending', subtotal REAL DEFAULT 50000, delivery_fee REAL DEFAULT 15000, discount_amount REAL DEFAULT 0, total_amount REAL DEFAULT 65000, delivery_lat REAL, delivery_lng REAL, cancel_reason TEXT NULL, cancelled_at TEXT NULL, scheduled_for TEXT NULL, prep_reminded_at TEXT NULL, dispatch_opened_at TEXT NULL, placed_at TEXT, accepted_at TEXT NULL, ready_at TEXT NULL, picked_up_at TEXT NULL, delivered_at TEXT NULL, updated_at TEXT);
CREATE TABLE deliveries (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER UNIQUE, driver_id INTEGER NULL, status TEXT DEFAULT 'unassigned', delivery_fee REAL DEFAULT 15000, driver_earning REAL DEFAULT 12750, assigned_at TEXT NULL, accepted_at TEXT NULL, picked_up_at TEXT NULL, delivered_at TEXT NULL, updated_at TEXT);
CREATE TABLE payments (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, provider TEXT DEFAULT 'cash', status TEXT DEFAULT 'pending', paid_at TEXT NULL, updated_at TEXT);
CREATE TABLE order_status_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, status TEXT, note TEXT, actor_user_id INTEGER NULL, created_at TEXT);
CREATE TABLE notifications (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER, related_order_id INTEGER NULL, type TEXT, title TEXT, body TEXT, is_read INTEGER DEFAULT 0, created_at TEXT);
");

$pdo->exec("
INSERT INTO users(id, firebase_uid, name, role) VALUES
 (1, 'u_seller', 'Chu Quan', 'seller'),
 (2, 'u_drv', 'Tai Xe Batch', 'driver'),
 (3, 'u_cust', 'Khach Hang', 'customer');
INSERT INTO merchants(id, owner_user_id, brand_name) VALUES (1, 1, 'Quan Ngon');
INSERT INTO stores(id, merchant_id, name, address_line, latitude, longitude, closed_until, closure_reason) VALUES
 (10, 1, 'Pho Ha Noi', '10 Nguyen Hue', 16.0700, 108.2200, '2026-12-01 11:30:00', 'Tam nghi'),
 (20, 1, 'Quan Xa 10km', '99 Ngu Hanh Son', 15.9800, 108.2600, NULL, NULL);
INSERT INTO store_staff(store_id, user_id, staff_role) VALUES (10, 1, 'owner');
INSERT INTO dishes(id, store_id, name, price, is_available, paused_until) VALUES
 (100, 10, 'Pho Bo Tai', 50000, 0, '2026-12-01 11:45:00'),
 (101, 10, 'Bun Cha Ha Noi', 45000, 0, NULL);
INSERT INTO dish_reviews(order_id, dish_id, rating, comment) VALUES (1, 100, 2, 'Hoi nguoi');
INSERT INTO reviews(id, order_id, store_id, customer_id, store_rating, comment, seller_reply, created_at) VALUES
 (1, 1, 10, 3, 2, 'Giao hoi cham va nguoi', NULL, '2026-12-01 10:00:00'),
 (2, 2, 10, 3, 5, 'Rat ngon se ung ho tiep', NULL, '2026-12-01 11:00:00');
INSERT INTO drivers(id, user_id, vehicle_plate, work_status) VALUES (50, 2, '43A1-99999', 'available');
INSERT INTO vouchers(id, code, used_count) VALUES (7, 'SALE20', 3);
");

// Seed orders for Copilot + Batch Delivery + Cron
$oldUnpaid = date('Y-m-d H:i:s', $now - 45 * 60);
$freshUnpaid = date('Y-m-d H:i:s', $now - 10 * 60);
$pdo->exec("
INSERT INTO orders(id, code, customer_id, store_id, status, payment_method, payment_status, subtotal, delivery_lat, delivery_lng, cancel_reason, placed_at, updated_at) VALUES
 (1, 'FH1', 3, 10, 'completed', 'cash', 'paid', 60000, 16.0720, 108.2210, NULL, '2026-12-01 11:15:00', '$nowStr'),
 (2, 'FH2', 3, 10, 'cancelled', 'cash', 'pending', 50000, 16.0720, 108.2210, 'Het nguyen lieu', '2026-12-01 11:20:00', '$nowStr'),
 (3, 'FH3', 3, 10, 'cancelled', 'cash', 'pending', 50000, 16.0720, 108.2210, 'Het nguyen lieu', '2026-12-01 11:30:00', '$nowStr'),
 (10, 'BATCH1', 3, 10, 'accepted', 'cash', 'pending', 50000, 16.0730, 108.2220, NULL, '$nowStr', '$nowStr'),
 (11, 'BATCH2', 3, 10, 'accepted', 'cash', 'pending', 55000, 16.0760, 108.2240, NULL, '$nowStr', '$nowStr'),
 (12, 'BATCH3', 3, 10, 'accepted', 'cash', 'pending', 40000, 16.0750, 108.2230, NULL, '$nowStr', '$nowStr'),
 (13, 'FAR1', 3, 20, 'accepted', 'cash', 'pending', 40000, 15.9700, 108.2700, NULL, '$nowStr', '$nowStr'),
 (20, 'EXPIRE1', 3, 10, 'pending_payment', 'payos', 'pending', 70000, 16.0720, 108.2210, NULL, '$oldUnpaid', '$oldUnpaid'),
 (21, 'FRESH1', 3, 10, 'pending_payment', 'payos', 'pending', 70000, 16.0720, 108.2210, NULL, '$freshUnpaid', '$freshUnpaid');
INSERT INTO deliveries(order_id, driver_id, status) VALUES (10, NULL, 'unassigned'), (11, NULL, 'unassigned'), (12, NULL, 'unassigned'), (13, NULL, 'unassigned'), (20, NULL, 'unassigned'), (21, NULL, 'unassigned');
INSERT INTO payments(order_id, provider, status) VALUES (10, 'cash', 'pending'), (11, 'cash', 'pending'), (12, 'cash', 'pending'), (20, 'payos', 'pending'), (21, 'payos', 'pending');
INSERT INTO order_vouchers(order_id, voucher_id, discount_amount, voucher_state) VALUES (20, 7, 20000, 'applied');
");

$seller = ['id' => 1, 'role' => 'seller', 'firebase_uid' => 'u_seller'];
$driver = ['id' => 2, 'role' => 'driver', 'firebase_uid' => 'u_drv'];
$config = [];

// --- TEST 3.2: Merchant Copilot ---
$report = MerchantCopilotService::getStoreCopilotReport($pdo, $seller, 10, $config, $now);
assertEq('Pho Ha Noi', $report['storeName'], 'Copilot store name');
assertTrue(count($report['peakHours']) >= 1, 'Copilot detects peak hours');
assertEq(1, count($report['lowRatedDishes']), 'Copilot detects low-rated dish <= 3.5 stars');
assertEq(2, count($report['unansweredReviews']), 'Copilot lists 2 unanswered reviews');
assertTrue(str_contains($report['unansweredReviews'][0]['suggestedReply'], 'xin lỗi'), 'Low-star review gets polite apology draft');
assertTrue(str_contains($report['unansweredReviews'][1]['suggestedReply'], 'Cảm ơn'), '5-star review gets friendly thank-you draft');
assertTrue(count($report['insights']) >= 3, 'Copilot produces actionable operational insights');

// --- TEST 2.2: Shipper Batch Delivery (max 2 nearby orders) ---
OrderLifecycleService::acceptDelivery($pdo, $config, $driver, 10, $now);
assertEq('busy', $pdo->query("SELECT work_status FROM drivers WHERE id = 50")->fetchColumn(), 'Driver becomes busy on order 1');

// Reject far-away order (> 2.5km pickup / > 4km dropoff)
$farBlocked = false;
try { OrderLifecycleService::acceptDelivery($pdo, $config, $driver, 13, $now + 10); }
catch (FoodHubDomainException $e) { $farBlocked = ($e->errorCode === 'BATCH_ROUTE_TOO_FAR'); }
assertTrue($farBlocked, 'Far-away order blocked from batching');

// Accept compatible nearby order #11 (2/2 batch)
OrderLifecycleService::acceptDelivery($pdo, $config, $driver, 11, $now + 20);
assertEq(2, (int)$pdo->query("SELECT COUNT(*) FROM deliveries WHERE driver_id = 50 AND status = 'assigned'")->fetchColumn(), 'Driver holds 2 batched orders');

// Reject 3rd order (max batch limit = 2)
$thirdBlocked = false;
try { OrderLifecycleService::acceptDelivery($pdo, $config, $driver, 12, $now + 30); }
catch (FoodHubDomainException $e) { $thirdBlocked = ($e->errorCode === 'DRIVER_BATCH_LIMIT_REACHED'); }
assertTrue($thirdBlocked, '3rd order blocked by MAX_BATCH_ORDERS = 2');

// Complete order 1 of 2 -> driver stays busy until order 2 also completes!
OrderLifecycleService::transitionOrder($pdo, $config, $driver, 10, ['status' => 'SHIPPING'], $now + 40);
OrderLifecycleService::transitionOrder($pdo, $config, $driver, 10, ['status' => 'COMPLETED'], $now + 50);
assertEq('busy', $pdo->query("SELECT work_status FROM drivers WHERE id = 50")->fetchColumn(), 'Driver stays busy while 2nd batched order still active');

OrderLifecycleService::transitionOrder($pdo, $config, $driver, 11, ['status' => 'SHIPPING'], $now + 60);
OrderLifecycleService::transitionOrder($pdo, $config, $driver, 11, ['status' => 'COMPLETED'], $now + 70);
assertEq('available', $pdo->query("SELECT work_status FROM drivers WHERE id = 50")->fetchColumn(), 'Driver returns to available once all batched orders completed');

// --- TEST 2.3: Automated Cron Maintenance ---
$cronRes = FoodHubCronMaintenance::runAll($pdo, $config, $now, 30);
assertEq(1, $cronRes['expiredPendingPayments']['expiredCount'], 'Cron expires 1 stale pending_payment order');
assertEq(1, $cronRes['expiredPendingPayments']['vouchersRestored'], 'Cron restores 1 voucher usage');
assertEq('cancelled', $pdo->query("SELECT status FROM orders WHERE id = 20")->fetchColumn(), 'Stale order #20 cancelled');
assertEq('pending_payment', $pdo->query("SELECT status FROM orders WHERE id = 21")->fetchColumn(), 'Fresh order #21 untouched');
assertEq(2, (int)$pdo->query("SELECT used_count FROM vouchers WHERE id = 7")->fetchColumn(), 'Voucher used_count decremented from 3 to 2');
assertEq(1, $cronRes['resumedPauses']['dishesResumed'], 'Cron auto-resumed 1 expired dish pause');
assertEq(1, $cronRes['resumedPauses']['storesResumed'], 'Cron auto-resumed 1 expired store pause');

// Idempotent second run changes nothing
$cronRes2 = FoodHubCronMaintenance::runAll($pdo, $config, $now + 60, 30);
assertEq(0, $cronRes2['expiredPendingPayments']['expiredCount'], 'Repeated cron run is idempotent');
assertEq(2, (int)$pdo->query("SELECT used_count FROM vouchers WHERE id = 7")->fetchColumn(), 'Repeated cron never double-restores voucher');

echo "PHASE2_TEST_RESULTS: pass=$pass fail=$fail\n";
exit($fail > 0 ? 1 : 0);

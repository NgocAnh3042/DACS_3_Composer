<?php
declare(strict_types=1);

/**
 * Phase 1 (1.1 Platform Categories + 1.2 Merchant Vouchers + 1.3 Proof of Delivery) Acceptance Test
 */

require_once __DIR__ . '/../domain/DomainException.php';
require_once __DIR__ . '/../domain/StoreHoursService.php';
require_once __DIR__ . '/../domain/ShipperLedgerService.php';
require_once __DIR__ . '/../domain/FinancialEngineService.php';
require_once __DIR__ . '/../domain/OrderDomainService.php';
require_once __DIR__ . '/../domain/OrderLifecycleService.php';
require_once __DIR__ . '/../domain/CatalogVoucherService.php';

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

$pdo = new PDO('sqlite::memory:');
$pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
$pdo->setAttribute(PDO::ATTR_DEFAULT_FETCH_MODE, PDO::FETCH_ASSOC);

$pdo->exec("
CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, firebase_uid TEXT NOT NULL, name TEXT NOT NULL, email TEXT, phone TEXT, role TEXT NOT NULL, status TEXT DEFAULT 'active');
CREATE TABLE merchants (id INTEGER PRIMARY KEY AUTOINCREMENT, owner_user_id INTEGER NOT NULL, brand_name TEXT NOT NULL);
CREATE TABLE stores (id INTEGER PRIMARY KEY AUTOINCREMENT, merchant_id INTEGER NOT NULL, name TEXT NOT NULL, address_line TEXT, latitude REAL, longitude REAL, cover_url TEXT, status TEXT DEFAULT 'active', deleted_at TEXT NULL);
CREATE TABLE store_staff (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER NOT NULL, user_id INTEGER NOT NULL, staff_role TEXT NOT NULL, can_manage_orders INTEGER DEFAULT 1, can_manage_menu INTEGER DEFAULT 1, can_view_finance INTEGER DEFAULT 1, can_manage_staff INTEGER DEFAULT 1, is_active INTEGER DEFAULT 1);
CREATE TABLE platform_categories (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, slug TEXT NOT NULL UNIQUE, icon_url TEXT NULL, sort_order INTEGER DEFAULT 0, is_active INTEGER DEFAULT 1, created_at TEXT DEFAULT CURRENT_TIMESTAMP, updated_at TEXT DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE dishes (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER NOT NULL, platform_category_id INTEGER NULL, name TEXT NOT NULL, image_url TEXT NULL, deleted_at TEXT NULL);
CREATE TABLE vouchers (id INTEGER PRIMARY KEY AUTOINCREMENT, store_id INTEGER NULL, funding_source TEXT NULL, code TEXT NOT NULL UNIQUE, title TEXT NOT NULL, description TEXT NULL, image_url TEXT NULL, discount_type TEXT NOT NULL, discount_value REAL NOT NULL, max_discount REAL NULL, min_order_amount REAL DEFAULT 0, usage_limit INTEGER NULL, used_count INTEGER DEFAULT 0, starts_at TEXT NULL, ends_at TEXT NULL, is_active INTEGER DEFAULT 1, created_at TEXT DEFAULT CURRENT_TIMESTAMP, updated_at TEXT DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE drivers (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER NOT NULL, vehicle_plate TEXT, work_status TEXT DEFAULT 'busy', completed_trips INTEGER DEFAULT 0, updated_at TEXT DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE orders (id INTEGER PRIMARY KEY AUTOINCREMENT, code TEXT NOT NULL, customer_id INTEGER NOT NULL, store_id INTEGER NOT NULL, status TEXT NOT NULL, payment_method TEXT DEFAULT 'cash', payment_status TEXT DEFAULT 'pending', subtotal REAL DEFAULT 50000, delivery_fee REAL DEFAULT 15000, discount_amount REAL DEFAULT 0, total_amount REAL DEFAULT 65000, receiver_name TEXT DEFAULT 'Khach', receiver_phone TEXT DEFAULT '0900000000', delivery_address TEXT DEFAULT '123 Le Loi', delivery_lat REAL, delivery_lng REAL, customer_note TEXT, cancel_reason TEXT, placed_at TEXT DEFAULT CURRENT_TIMESTAMP, accepted_at TEXT, ready_at TEXT, picked_up_at TEXT, delivered_at TEXT, updated_at TEXT DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE order_items (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL, dish_id INTEGER NULL, dish_name TEXT NOT NULL, quantity INTEGER NOT NULL, unit_price REAL NOT NULL, note TEXT NULL);
CREATE TABLE order_status_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL, status TEXT NOT NULL, changed_by INTEGER NULL, note TEXT NULL, created_at TEXT DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE deliveries (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL UNIQUE, driver_id INTEGER NULL, status TEXT NOT NULL, delivery_fee REAL DEFAULT 15000, driver_earning REAL DEFAULT 12750, delivered_at TEXT NULL, proof_image_url TEXT NULL, proof_uploaded_at TEXT NULL, updated_at TEXT DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE payments (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL, provider TEXT DEFAULT 'cash', status TEXT DEFAULT 'pending', paid_at TEXT NULL, updated_at TEXT DEFAULT CURRENT_TIMESTAMP);
");

$pdo->exec("
INSERT INTO users(id, firebase_uid, name, role) VALUES
 (1, 'uid_admin', 'Admin FoodHub', 'admin'),
 (2, 'uid_seller1', 'Quan Pho 1', 'seller'),
 (3, 'uid_seller2', 'Quan Com 2', 'seller'),
 (4, 'uid_driver1', 'Tai xe A', 'driver'),
 (5, 'uid_driver2', 'Tai xe B', 'driver'),
 (6, 'uid_cust1', 'Khach Hang', 'customer');
INSERT INTO merchants(id, owner_user_id, brand_name) VALUES (1, 2, 'Pho Brand'), (2, 3, 'Com Brand');
INSERT INTO stores(id, merchant_id, name, address_line) VALUES (10, 1, 'Pho Ha Noi', '10 Nguyen Hue'), (20, 2, 'Com Tam Sai Gon', '20 Hai Ba Trung');
INSERT INTO store_staff(store_id, user_id, staff_role) VALUES (10, 2, 'owner'), (20, 3, 'owner');
INSERT INTO drivers(id, user_id, vehicle_plate) VALUES (100, 4, '59A1-12345'), (101, 5, '59B2-99999');
INSERT INTO orders(id, code, customer_id, store_id, status) VALUES (500, 'FH500', 6, 10, 'shipping');
INSERT INTO order_items(order_id, dish_id, dish_name, quantity, unit_price) VALUES (500, NULL, 'Pho Bo Tai', 1, 50000);
INSERT INTO deliveries(order_id, driver_id, status) VALUES (500, 100, 'picked_up');
INSERT INTO payments(order_id, provider, status) VALUES (500, 'cash', 'pending');
");

$admin = ['id' => 1, 'role' => 'admin', 'firebase_uid' => 'uid_admin'];
$seller1 = ['id' => 2, 'role' => 'seller', 'firebase_uid' => 'uid_seller1'];
$seller2 = ['id' => 3, 'role' => 'seller', 'firebase_uid' => 'uid_seller2'];
$driver1 = ['id' => 4, 'role' => 'driver', 'firebase_uid' => 'uid_driver1'];
$driver2 = ['id' => 5, 'role' => 'driver', 'firebase_uid' => 'uid_driver2'];
$cust1 = ['id' => 6, 'role' => 'customer', 'firebase_uid' => 'uid_cust1'];

// --- TEST 1.1: Platform Categories CRUD ---
assertEq('bun-pho', CatalogVoucherService::slugifyVietnamese('Bún & Phở'), 'Vietnamese slugify');

$cat = CatalogVoucherService::createPlatformCategory($pdo, $admin, [
    'name' => 'Cơm Tấm & Bún',
    'iconUrl' => 'https://res.cloudinary.com/demo/image/upload/v1/com.png',
    'sortOrder' => 2,
]);
assertEq('com-tam-bun', $cat['slug'], 'Category auto slug');
assertEq(2, $cat['sortOrder'], 'Category sort order');
assertEq(true, $cat['isActive'], 'Category active default');

// Non-admin cannot create category
$blocked = false;
try { CatalogVoucherService::createPlatformCategory($pdo, $seller1, ['name' => 'Hack']); }
catch (FoodHubDomainException $e) { $blocked = ($e->httpStatus === 403); }
assertTrue($blocked, 'Non-admin blocked from creating platform category');

// Update category & hide -> customer only sees active, admin sees all
CatalogVoucherService::updatePlatformCategory($pdo, $admin, (int)$cat['id'], ['isActive' => false, 'name' => 'Cơm Trưa']);
assertEq(0, count(CatalogVoucherService::listPlatformCategories($pdo, $cust1)), 'Customer hides inactive platform category');
assertEq(1, count(CatalogVoucherService::listPlatformCategories($pdo, $admin)), 'Admin sees inactive platform category');

// Delete category unlinks dish cleanly
$pdo->exec("INSERT INTO dishes(id, store_id, platform_category_id, name) VALUES (90, 10, {$cat['id']}, 'Com Suon')");
CatalogVoucherService::deletePlatformCategory($pdo, $admin, (int)$cat['id']);
assertEq(null, $pdo->query("SELECT platform_category_id FROM dishes WHERE id = 90")->fetchColumn(), 'Delete category unlinks dishes.platform_category_id');

// --- TEST 1.2: Merchant Vouchers strict isolation & funding_source ---
$mv = CatalogVoucherService::createMerchantVoucher($pdo, $seller1, 10, [
    'code' => 'pho20k',
    'title' => 'Giảm 20k quán Phở',
    'type' => 'fixed',
    'value' => 20000,
    'minOrderValue' => 60000,
    'usageLimit' => 50,
    'fundingSource' => 'platform', // Attempt to spoof platform funding -> MUST be forced to MERCHANT!
]);
assertEq('PHO20K', $mv['code'], 'Merchant voucher code uppercased');
assertEq('10', $mv['storeId'], 'Merchant voucher forced to own storeId');
assertEq('MERCHANT', $mv['fundingSource'], 'Merchant voucher fundingSource forced to MERCHANT');

// Cross-store isolation: seller2 cannot see, edit, or delete seller1's voucher
assertEq(0, count(CatalogVoucherService::listMerchantVouchers($pdo, $seller2, 20)), 'Seller2 sees 0 vouchers from store 10');
$crossBlocked = false;
try { CatalogVoucherService::updateMerchantVoucher($pdo, $seller2, 20, (int)$mv['id'], ['status' => 'expired']); }
catch (FoodHubDomainException $e) { $crossBlocked = ($e->httpStatus === 404); }
assertTrue($crossBlocked, 'Seller2 cannot modify seller1 voucher');

// Owner toggles status & deletes cleanly
$mvUpdated = CatalogVoucherService::updateMerchantVoucher($pdo, $seller1, 10, (int)$mv['id'], ['status' => 'expired']);
assertEq('expired', $mvUpdated['status'], 'Seller1 pauses own voucher');
$delRes = CatalogVoucherService::deleteMerchantVoucher($pdo, $seller1, 10, (int)$mv['id']);
assertEq(true, $delRes['ok'], 'Seller1 deletes own voucher');

// --- TEST 1.3: Proof of Delivery (POD) ---
// Wrong driver blocked
$wrongDrvBlocked = false;
try { OrderLifecycleService::attachDeliveryProof($pdo, $driver2, 500, ['proofImageUrl' => 'https://res.cloudinary.com/demo/image/upload/pod.jpg']); }
catch (FoodHubDomainException $e) { $wrongDrvBlocked = ($e->httpStatus === 403); }
assertTrue($wrongDrvBlocked, 'Unassigned driver blocked from attaching POD photo');

// Invalid URL rejected
$badUrlBlocked = false;
try { OrderLifecycleService::attachDeliveryProof($pdo, $driver1, 500, ['proofImageUrl' => 'javascript:alert(1)']); }
catch (FoodHubDomainException $e) { $badUrlBlocked = ($e->httpStatus === 422); }
assertTrue($badUrlBlocked, 'Invalid POD image URL rejected');

// Assigned driver attaches POD photo + customer sees proofImageUrl in OrderDomainService::fetchOrders()
$podRes = OrderLifecycleService::attachDeliveryProof($pdo, $driver1, 500, ['proofImageUrl' => 'https://res.cloudinary.com/demo/image/upload/pod_500.jpg']);
assertEq(true, $podRes['ok'], 'Assigned driver attaches POD photo');
$fetchedForCust = OrderDomainService::fetchOrders($pdo, $cust1, 500);
assertEq('https://res.cloudinary.com/demo/image/upload/pod_500.jpg', $fetchedForCust['proofImageUrl'], 'Customer receives proofImageUrl on order detail');
assertTrue(!empty($fetchedForCust['proofUploadedAt']), 'Customer receives proofUploadedAt');

echo "PHASE1_TEST_RESULTS: pass=$pass fail=$fail\n";
exit($fail > 0 ? 1 : 0);

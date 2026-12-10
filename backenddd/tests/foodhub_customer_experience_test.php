<?php
declare(strict_types=1);

/**
 * Customer Experience Backend Acceptance Test (SQLite in-memory):
 * 1. SearchHistoryService single-item delete & strict user isolation.
 * 2. OrderDomainService::previewReorder() ownership guard, live store operational status,
 *    live price diff detection, out-of-stock/paused dish detection, option availability & required-option check.
 * 3. ReviewFavoriteService::listFavorites() live operationalStatus / operationalStatusLabel / isAcceptingImmediate.
 */

require_once __DIR__ . '/../domain/DomainException.php';
require_once __DIR__ . '/../domain/StoreHoursService.php';
require_once __DIR__ . '/../domain/DishOptionService.php';
require_once __DIR__ . '/../domain/OrderDomainService.php';
require_once __DIR__ . '/../domain/ReviewFavoriteService.php';
require_once __DIR__ . '/../recommendation/SearchHistoryService.php';

$pass = 0;
$fail = 0;
function assertTrue(bool $cond, string $label): void {
    global $pass, $fail;
    if ($cond) {
        $pass++;
    } else {
        $fail++;
        fwrite(STDERR, "[FAIL] $label\n");
    }
}

function assertEq(mixed $expected, mixed $actual, string $label): void {
    assertTrue($expected === $actual, "$label (expected=" . json_encode($expected) . ", actual=" . json_encode($actual) . ")");
}

date_default_timezone_set('Asia/Ho_Chi_Minh');

$pdo = new PDO('sqlite::memory:');
$pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
$pdo->setAttribute(PDO::ATTR_DEFAULT_FETCH_MODE, PDO::FETCH_ASSOC);

$pdo->exec("
CREATE TABLE users (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    firebase_uid TEXT NOT NULL,
    name TEXT NOT NULL,
    email TEXT,
    phone TEXT,
    role TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'active'
);
CREATE TABLE merchants (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    owner_user_id INTEGER NOT NULL,
    brand_name TEXT NOT NULL
);
CREATE TABLE stores (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    merchant_id INTEGER NOT NULL,
    name TEXT NOT NULL,
    description TEXT,
    address_line TEXT,
    open_time TEXT DEFAULT '08:00',
    close_time TEXT DEFAULT '22:00',
    avg_prep_minutes INTEGER DEFAULT 20,
    rating_avg REAL DEFAULT 4.6,
    rating_count INTEGER DEFAULT 12,
    latitude REAL DEFAULT 10.7769,
    longitude REAL DEFAULT 106.7009,
    cover_url TEXT DEFAULT '',
    logo_url TEXT DEFAULT '',
    is_open INTEGER DEFAULT 1,
    closed_until TEXT NULL,
    closure_reason TEXT NULL,
    status TEXT DEFAULT 'active',
    deleted_at TEXT NULL
);
CREATE TABLE store_opening_hours (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    store_id INTEGER NOT NULL,
    weekday INTEGER NOT NULL,
    is_closed INTEGER DEFAULT 0,
    open_time TEXT DEFAULT '00:00',
    close_time TEXT DEFAULT '23:59',
    break_start TEXT NULL,
    break_end TEXT NULL
);
CREATE TABLE menu_categories (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    store_id INTEGER NOT NULL,
    name TEXT NOT NULL
);
CREATE TABLE dishes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    store_id INTEGER NOT NULL,
    menu_category_id INTEGER NULL,
    name TEXT NOT NULL,
    price REAL NOT NULL,
    image_url TEXT DEFAULT '',
    is_available INTEGER DEFAULT 1,
    paused_until TEXT NULL,
    is_hidden INTEGER DEFAULT 0,
    deleted_at TEXT NULL
);
CREATE TABLE option_groups (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    store_id INTEGER NOT NULL,
    name TEXT NOT NULL,
    min_select INTEGER DEFAULT 0,
    max_select INTEGER DEFAULT 1
);
CREATE TABLE dish_option_groups (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    dish_id INTEGER NOT NULL,
    option_group_id INTEGER NOT NULL,
    sort_order INTEGER DEFAULT 0
);
CREATE TABLE options (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    option_group_id INTEGER NOT NULL,
    name TEXT NOT NULL,
    extra_price REAL DEFAULT 0,
    is_available INTEGER DEFAULT 1,
    sort_order INTEGER DEFAULT 0
);
CREATE TABLE orders (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    code TEXT NOT NULL,
    customer_id INTEGER NOT NULL,
    store_id INTEGER NOT NULL,
    status TEXT NOT NULL DEFAULT 'completed'
);
CREATE TABLE order_items (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    order_id INTEGER NOT NULL,
    dish_id INTEGER NOT NULL,
    dish_name TEXT NOT NULL,
    unit_price REAL NOT NULL,
    quantity INTEGER NOT NULL DEFAULT 1,
    item_note TEXT DEFAULT ''
);
CREATE TABLE order_item_options (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    order_item_id INTEGER NOT NULL,
    option_id INTEGER NULL,
    option_name TEXT NOT NULL,
    extra_price REAL DEFAULT 0
);
CREATE TABLE favorites (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL,
    store_id INTEGER NOT NULL,
    created_at TEXT NOT NULL
);
CREATE TABLE user_search_history (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL,
    search_query TEXT NOT NULL,
    normalized_query TEXT NOT NULL,
    searched_at TEXT NOT NULL
);
CREATE TABLE user_recommendation_preferences (
    user_id INTEGER PRIMARY KEY,
    search_personalization_enabled INTEGER NOT NULL DEFAULT 1,
    retention_days INTEGER NOT NULL DEFAULT 90,
    updated_at TEXT NOT NULL
);
");

// Seed users
$pdo->exec("INSERT INTO users (id, firebase_uid, name, role) VALUES (1, 'cust_a', 'Khách A', 'customer'), (2, 'cust_b', 'Khách B', 'customer'), (3, 'seller_1', 'Chủ quán', 'seller')");
$pdo->exec("INSERT INTO merchants (id, owner_user_id, brand_name) VALUES (1, 3, 'Phở Ngon')");
$pdo->exec("INSERT INTO stores (id, merchant_id, name, open_time, close_time, is_open) VALUES (10, 1, 'Phở Ngon Q1', '00:00', '23:59', 1)");
$pdo->exec("INSERT INTO menu_categories (id, store_id, name) VALUES (1, 10, 'Phở')");
$pdo->exec("INSERT INTO dishes (id, store_id, menu_category_id, name, price, is_available) VALUES
    (101, 10, 1, 'Phở bò đặc biệt', 65000, 1),
    (102, 10, 1, 'Trà đá chanh', 15000, 0),
    (103, 10, 1, 'Cơm tấm sườn', 55000, 1)
");
// Required option group on dish 103
$pdo->exec("INSERT INTO option_groups (id, store_id, name, min_select, max_select) VALUES (1, 10, 'Chọn nước chấm', 1, 1)");
$pdo->exec("INSERT INTO dish_option_groups (dish_id, option_group_id, sort_order) VALUES (103, 1, 0)");
$pdo->exec("INSERT INTO options (id, option_group_id, name, extra_price, is_available) VALUES (11, 1, 'Mắm ngọt', 0, 0), (12, 1, 'Mắm tỏi ớt', 3000, 1)");

// Seed past order for cust_a (dish 101 had old price 55000 -> now 65000; dish 102 is now OOS; dish 103 had option 11 now OOS)
$pdo->exec("INSERT INTO orders (id, code, customer_id, store_id, status) VALUES (500, 'FH500', 1, 10, 'completed')");
$pdo->exec("INSERT INTO order_items (id, order_id, dish_id, dish_name, unit_price, quantity, item_note) VALUES
    (1, 500, 101, 'Phở bò đặc biệt', 55000, 2, 'Ít hành'),
    (2, 500, 102, 'Trà đá chanh', 15000, 1, ''),
    (3, 500, 103, 'Cơm tấm sườn', 55000, 1, '')
");
$pdo->exec("INSERT INTO order_item_options (order_item_id, option_id, option_name, extra_price) VALUES (3, 11, 'Mắm ngọt', 0)");

// 1. SearchHistoryService::deleteItem strict isolation
$r1 = SearchHistoryService::record($pdo, 1, 'phở bò tái');
$r2 = SearchHistoryService::record($pdo, 1, 'bún chả');
$r3 = SearchHistoryService::record($pdo, 2, 'trà sữa');
assertTrue($r1['recorded'] && $r2['recorded'] && $r3['recorded'], 'Search history recorded for user 1 and user 2');

// User 2 cannot delete User 1's entry
$crossDel = SearchHistoryService::deleteItem($pdo, 2, (string)$r1['id']);
assertEq(false, $crossDel, 'User 2 cannot delete User 1 search history item');

// User 1 deletes own single entry
$ownDel = SearchHistoryService::deleteItem($pdo, 1, (string)$r1['id']);
assertEq(true, $ownDel, 'User 1 can delete own single search history item');
$remainingU1 = SearchHistoryService::list($pdo, 1);
assertEq(1, count($remainingU1), 'User 1 has 1 remaining history item after deleting 1');
assertEq('bún chả', $remainingU1[0]['query'], 'Remaining User 1 history item is bún chả');

// 2. OrderDomainService::previewReorder ownership & live checks
$custA = ['id' => 1, 'role' => 'customer'];
$custB = ['id' => 2, 'role' => 'customer'];
$denied = false;
try {
    OrderDomainService::previewReorder($pdo, $custB, 500);
} catch (FoodHubDomainException $ex) {
    $denied = ($ex->httpStatus === 403 && $ex->errorCode === 'ORDER_OWNERSHIP_REQUIRED');
}
assertTrue($denied, 'Cust B is denied reorder preview of Cust A order (403)');

$preview = OrderDomainService::previewReorder($pdo, $custA, 500);
assertEq('500', $preview['orderId'], 'Preview orderId matches');
assertEq(true, $preview['restaurantOpen'], 'Store is open now');
assertEq('OPEN', $preview['operationalStatus'], 'Store operationalStatus is OPEN');
assertEq(true, $preview['canReorder'], 'canReorder is true because dish 101 is still available');
assertEq(3, count($preview['items']), 'Preview returns all 3 items');

// Item 0: dish 101 price increased 55000 -> 65000
assertEq(true, $preview['items'][0]['available'], 'Dish 101 is available');
assertEq(55000.0, $preview['items'][0]['oldUnitPrice'], 'Dish 101 oldUnitPrice is 55000');
assertEq(65000.0, $preview['items'][0]['liveUnitPrice'], 'Dish 101 liveUnitPrice is 65000');
assertEq('Ít hành', $preview['items'][0]['note'], 'Dish 101 preserves item note');

// Item 1: dish 102 OOS
assertEq(false, $preview['items'][1]['available'], 'Dish 102 is unavailable');

// Item 2: dish 103 had required option 11 now OOS -> hasMissingRequiredOptions=true
assertEq(true, $preview['items'][2]['hasMissingRequiredOptions'], 'Dish 103 flags missing required options');
assertEq(false, $preview['items'][2]['available'], 'Dish 103 requires re-selecting required option before blind add');
assertTrue(count($preview['priceChanges']) >= 1, 'Price changes reported');
assertTrue(count($preview['unavailableItems']) >= 2, 'Unavailable / required-option items reported');

// 3. ReviewFavoriteService::listFavorites includes live operationalStatus when paused
ReviewFavoriteService::addFavorite($pdo, $custA, 10);
$favOpen = ReviewFavoriteService::listFavorites($pdo, $custA);
assertEq(1, count($favOpen), 'Favorite count is 1');
assertEq('OPEN', $favOpen[0]['operationalStatus'], 'Favorite store shows OPEN');
assertEq(true, $favOpen[0]['isAcceptingImmediate'], 'Favorite store accepting immediate');

// Pause store for 30 mins -> favorites & reorder preview immediately reflect PAUSED
$futurePause = date('Y-m-d H:i:s', time() + 1800);
$pdo->prepare('UPDATE stores SET closed_until = ?, closure_reason = ? WHERE id = 10')->execute([$futurePause, 'Quá tải bếp']);
$favPaused = ReviewFavoriteService::listFavorites($pdo, $custA);
assertEq('PAUSED', $favPaused[0]['operationalStatus'], 'Favorite store shows PAUSED when closed_until > now');
assertEq(false, $favPaused[0]['isAcceptingImmediate'], 'Paused favorite store not accepting immediate');

$previewPaused = OrderDomainService::previewReorder($pdo, $custA, 500);
assertEq('PAUSED', $previewPaused['operationalStatus'], 'Reorder preview reflects PAUSED store');
assertEq(false, $previewPaused['restaurantOpen'], 'Reorder preview restaurantOpen=false when paused');

echo "Customer experience backend tests: PASS=$pass FAIL=$fail\n";
exit($fail > 0 ? 1 : 0);

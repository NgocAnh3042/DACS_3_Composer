<?php
declare(strict_types=1);

/**
 * Dedicated regression suite for FoodHub AI Optimization (Phases 2-6):
 * - Leak-free dataset splits (`dev_fewshot_pool` / `val_split` / `heldout_test_split`)
 * - DynamicFewShotRetriever (dev-only pool, zero held-out leakage, role isolation,
 *   disk cache, feature flag rollback, relevance threshold, bounded prompt block)
 * - Flagship colloquial Vietnamese multi-turn ordering, self-correction, negation,
 *   multi-intent turns, budget food vs total+ship, and store reference
 * - ConversationContext structured workingMemory & topic_shift reset
 * - FoodVisionMatcher honesty (detectionConfidence vs similarityIndex, blurry, multi-dish,
 *   mandatory allergy disclaimer)
 * - AiQualityMonitor extended non-PII telemetry
 */

require_once __DIR__ . '/../ai/FoodHubKnowledgeBase.php';
require_once __DIR__ . '/../ai/DynamicFewShotRetriever.php';
require_once __DIR__ . '/../ai/FoodHubSystemPrompt.php';
require_once __DIR__ . '/../ai/MenuKnowledge.php';
require_once __DIR__ . '/../ai/MealAdvisor.php';
require_once __DIR__ . '/../ai/ConversationContext.php';
require_once __DIR__ . '/../ai/UserPersonalization.php';
require_once __DIR__ . '/../ai/FoodHubSupport.php';
require_once __DIR__ . '/../ai/AiOrderDraftService.php';
require_once __DIR__ . '/../ai/AiOrderingOrchestrator.php';
require_once __DIR__ . '/../ai/FoodVisionMatcher.php';
require_once __DIR__ . '/../ai/AiQualityMonitor.php';

$pass = 0;
$fail = 0;
$failures = [];

function optAssert(bool $cond, string $name, string $detail = ''): void
{
    global $pass, $fail, $failures;
    if ($cond) {
        $pass++;
    } else {
        $fail++;
        $failures[] = $name . ($detail !== '' ? " ({$detail})" : '');
    }
}

function readJsonlIdsAndGroups(string $path): array
{
    $ids = [];
    $groups = [];
    $lines = @file($path, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES) ?: [];
    foreach ($lines as $line) {
        $row = json_decode($line, true);
        if (!is_array($row)) continue;
        $ids[] = (string)($row['id'] ?? '');
        $groups[] = (string)($row['groupKey'] ?? '');
    }
    return ['ids' => $ids, 'groups' => array_values(array_unique($groups))];
}

// ============================================================================
// 1. Leak-free Dataset Split Integrity
// ============================================================================
$datasetDir = __DIR__ . '/../ai/datasets';
$devPath = $datasetDir . '/dev_fewshot_pool.jsonl';
$valPath = $datasetDir . '/val_split.jsonl';
$heldPath = $datasetDir . '/heldout_test_split.jsonl';

optAssert(is_file($devPath), 'dev_fewshot_pool.jsonl exists');
optAssert(is_file($valPath), 'val_split.jsonl exists');
optAssert(is_file($heldPath), 'heldout_test_split.jsonl exists');

$devMeta = readJsonlIdsAndGroups($devPath);
$valMeta = readJsonlIdsAndGroups($valPath);
$heldMeta = readJsonlIdsAndGroups($heldPath);

optAssert(count($devMeta['ids']) >= 300, 'dev split has >= 300 vetted examples', 'count=' . count($devMeta['ids']));
optAssert(count($valMeta['ids']) >= 50, 'val split has >= 50 examples', 'count=' . count($valMeta['ids']));
optAssert(count($heldMeta['ids']) >= 50, 'heldout split has >= 50 examples', 'count=' . count($heldMeta['ids']));
optAssert(empty(array_intersect($devMeta['ids'], $valMeta['ids'])), 'zero ID overlap between dev and val');
optAssert(empty(array_intersect($devMeta['ids'], $heldMeta['ids'])), 'zero ID overlap between dev and heldout');
optAssert(empty(array_intersect($valMeta['ids'], $heldMeta['ids'])), 'zero ID overlap between val and heldout');
optAssert(empty(array_intersect($devMeta['groups'], $heldMeta['groups'])), 'zero groupKey overlap between dev and heldout');
optAssert(!in_array('ds_0160', $devMeta['ids'], true), 'missing-context line 160 excluded from dev pool');

// ============================================================================
// 2. DynamicFewShotRetriever Guarantees
// ============================================================================
$tmpCache = sys_get_temp_dir() . DIRECTORY_SEPARATOR . 'foodhub-opt-test-cache-' . bin2hex(random_bytes(4)) . '.json';
try {
    $examples = DynamicFewShotRetriever::retrieve(
        'đơn giao thiếu món xử lý sao shop',
        'customer',
        'incident',
        3,
        DynamicFewShotRetriever::DEFAULT_MAX_CHARS,
        $devPath,
        $tmpCache
    );
    optAssert(count($examples) >= 1 && count($examples) <= 3, 'retrieves 1-3 relevant incident examples', 'got=' . count($examples));
    optAssert(is_file($tmpCache), 'writes versioned disk cache index');

    $heldIdSet = array_flip($heldMeta['ids']);
    $valIdSet = array_flip($valMeta['ids']);
    $leaked = false;
    foreach ($examples as $ex) {
        if (isset($heldIdSet[$ex['id']]) || isset($valIdSet[$ex['id']])) {
            $leaked = true;
        }
        optAssert($ex['role'] === 'customer', 'retrieved example matches customer role', 'got=' . $ex['role']);
    }
    optAssert(!$leaked, 'retrieved examples never leak val or heldout IDs');

    $driverEx = DynamicFewShotRetriever::retrieve('nhận đơn giao hàng khách không nghe máy', 'driver', 'operations', 3, 1350, $devPath, $tmpCache);
    optAssert(count($driverEx) >= 1, 'driver query retrieves driver examples');
    foreach ($driverEx as $dex) {
        optAssert($dex['role'] === 'driver', 'driver retrieval strictly isolated to driver role', 'got=' . $dex['role']);
    }

    $sellerEx = DynamicFewShotRetriever::retrieve('doanh thu nhà hàng tuần này thế nào', 'seller', 'operations', 3, 1350, $devPath, $tmpCache);
    optAssert(count($sellerEx) >= 1, 'seller query retrieves seller examples');
    foreach ($sellerEx as $sex) {
        optAssert($sex['role'] === 'seller', 'seller retrieval strictly isolated to seller role', 'got=' . $sex['role']);
    }

    $irrelevant = DynamicFewShotRetriever::retrieve('xyzqwert 123456 foobarbaz', 'customer', null, 3, 1350, $devPath, $tmpCache);
    optAssert(count($irrelevant) === 0, 'irrelevant gibberish returns 0 examples (below threshold)');

    $block = DynamicFewShotRetriever::formatPromptBlock($examples);
    optAssert(str_contains($block, 'TUYỆT ĐỐI KHÔNG dùng giá tiền'), 'prompt block includes non-authoritative data warning');
    optAssert(mb_strlen($block, 'UTF-8') <= 1800, 'prompt block stays within bounded size', 'len=' . mb_strlen($block, 'UTF-8'));

    // Feature flag toggle & rollback
    optAssert(DynamicFewShotRetriever::isEnabled(['ai_features' => ['dynamic_fewshot' => false]]) === false, 'config flag disables dynamic few-shot');
    optAssert(DynamicFewShotRetriever::isEnabled(['ai_features' => ['dynamic_fewshot' => true]]) === true, 'config flag enables dynamic few-shot');
    $msgsOff = FoodHubSystemPrompt::buildMessages(
        'đơn giao thiếu món xử lý sao',
        [],
        ['role' => 'customer', 'intent' => 'incident'],
        'Fallback reply',
        ['ai_features' => ['dynamic_fewshot' => false]]
    );
    optAssert(str_contains($msgsOff[0]['content'], 'VÍ DỤ PHONG CÁCH:'), 'rollback to static styleExamples when feature flag is off');
    $msgsOn = FoodHubSystemPrompt::buildMessages(
        'đơn giao thiếu món xử lý sao',
        [],
        ['role' => 'customer', 'intent' => 'incident'],
        'Fallback reply',
        ['ai_features' => ['dynamic_fewshot' => true]]
    );
    optAssert(str_contains($msgsOn[0]['content'], 'VÍ DỤ THAM KHẢO CÁCH XỬ LÝ'), 'dynamic few-shot injected when feature flag is on');
} finally {
    if (is_file($tmpCache)) {
        @unlink($tmpCache);
    }
}

// ============================================================================
// 3. ConversationContext workingMemory & topic_shift
// ============================================================================
$state1 = ConversationContext::appendTurn(
    [],
    [],
    'Có cơm sườn đừng cay dưới 60k tính cả phí ship không?',
    'Gợi ý: Cơm Tấm Sườn Bì Chả - 45.000đ.',
    ['101', '102']
);
$state2 = ConversationContext::appendTurn(
    $state1['history'],
    $state1['summary'],
    'Đơn #501 giao tới đâu rồi?',
    'Đơn #501 đang được quán chuẩn bị.',
    []
);
$wm = $state2['summary']['workingMemory'] ?? [];
optAssert(is_array($wm) && !empty($wm), 'ConversationContext emits structured workingMemory');
optAssert(($wm['activeOrderId'] ?? '') === '501', 'workingMemory tracks activeOrderId');
optAssert(($wm['activeDishIds'] ?? []) === ['101', '102'], 'workingMemory tracks activeDishIds');
optAssert(($wm['activeConstraints']['spicy'] ?? '') === 'none', 'workingMemory tracks spicy=none constraint');
optAssert(($wm['activeConstraints']['budgetScope'] ?? '') === 'total', 'workingMemory tracks budgetScope=total constraint');

$state3 = ConversationContext::appendTurn(
    $state2['history'],
    $state2['summary'],
    'Thôi đổi chủ đề, hỏi cái khác nha',
    'Dạ bạn cần hỗ trợ gì tiếp ạ?',
    []
);
optAssert(empty($state3['summary']['workingMemory']['activeConstraints']), 'topic_shift clears stale workingMemory constraints');

// ============================================================================
// 4. Orchestrator + Support + MealAdvisor (SQLite isolated DB)
// ============================================================================
$pdo = new PDO('sqlite::memory:');
$pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
$pdo->sqliteCreateFunction('CONCAT_WS', static function ($sep, ...$vals): string {
    return implode((string)$sep, array_filter($vals, static fn($v) => $v !== null && $v !== ''));
});
$pdo->sqliteCreateFunction('NOW', static fn(): string => date('Y-m-d H:i:s'));

$pdo->exec('
    CREATE TABLE users (id INTEGER PRIMARY KEY, firebase_uid TEXT, name TEXT, email TEXT, phone TEXT, role TEXT, status TEXT, deleted_at TEXT NULL);
    CREATE TABLE merchants (id INTEGER PRIMARY KEY, owner_user_id INTEGER, business_name TEXT, status TEXT);
    CREATE TABLE stores (
        id INTEGER PRIMARY KEY, merchant_id INTEGER, name TEXT, address_line TEXT,
        latitude REAL, longitude REAL, status TEXT, is_open INTEGER,
        open_time TEXT, close_time TEXT, avg_prep_minutes INTEGER, deleted_at TEXT NULL
    );
    CREATE TABLE menu_categories (id INTEGER PRIMARY KEY, store_id INTEGER, name TEXT);
    CREATE TABLE dishes (
        id INTEGER PRIMARY KEY, store_id INTEGER, menu_category_id INTEGER,
        name TEXT, description TEXT, price REAL, image_url TEXT,
        is_available INTEGER, stock_quantity INTEGER NULL, prep_minutes INTEGER NULL,
        rating_avg REAL DEFAULT 4.8, deleted_at TEXT NULL
    );
    CREATE TABLE dish_option_groups (dish_id INTEGER, option_group_id INTEGER, sort_order INTEGER DEFAULT 0);
    CREATE TABLE option_groups (id INTEGER PRIMARY KEY, store_id INTEGER, name TEXT, min_select INTEGER DEFAULT 0, max_select INTEGER DEFAULT 1);
    CREATE TABLE options (id INTEGER PRIMARY KEY, option_group_id INTEGER, name TEXT, extra_price REAL DEFAULT 0, is_available INTEGER DEFAULT 1, sort_order INTEGER DEFAULT 0);
    CREATE TABLE user_addresses (
        id INTEGER PRIMARY KEY, user_id INTEGER, label TEXT, receiver_name TEXT, receiver_phone TEXT,
        address_line TEXT, ward TEXT NULL, district TEXT NULL, city TEXT NULL,
        latitude REAL, longitude REAL, is_default INTEGER, deleted_at TEXT NULL
    );
    CREATE TABLE vouchers (
        id INTEGER PRIMARY KEY, store_id INTEGER NULL, code TEXT, title TEXT, description TEXT,
        discount_type TEXT, discount_value REAL, max_discount REAL NULL, min_order_amount REAL,
        usage_limit INTEGER NULL, used_count INTEGER DEFAULT 0, is_active INTEGER DEFAULT 1,
        starts_at TEXT NULL, ends_at TEXT NULL
    );
    CREATE TABLE drivers (id INTEGER PRIMARY KEY, user_id INTEGER, work_status TEXT);
    CREATE TABLE orders (
        id INTEGER PRIMARY KEY, code TEXT, customer_id INTEGER, store_id INTEGER,
        status TEXT, payment_method TEXT, payment_status TEXT,
        subtotal REAL, delivery_fee REAL, discount_amount REAL, total_amount REAL,
        delivery_address TEXT, delivery_lat REAL NULL, delivery_lng REAL NULL,
        receiver_name TEXT, receiver_phone TEXT,
        customer_note TEXT, placed_at TEXT, updated_at TEXT, scheduled_for TEXT NULL
    );
    CREATE TABLE order_items (
        id INTEGER PRIMARY KEY, order_id INTEGER, dish_id INTEGER, dish_name TEXT,
        unit_price REAL, quantity INTEGER, line_total REAL, note TEXT
    );
    CREATE TABLE order_item_options (id INTEGER PRIMARY KEY, order_item_id INTEGER, option_id INTEGER NULL, option_name TEXT, extra_price REAL DEFAULT 0);
    CREATE TABLE order_vouchers (order_id INTEGER, voucher_id INTEGER, discount_amount REAL);
    CREATE TABLE order_status_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER, status TEXT, note TEXT, actor_user_id INTEGER NULL, created_at TEXT);
    CREATE TABLE deliveries (id INTEGER PRIMARY KEY, order_id INTEGER, driver_id INTEGER, status TEXT);
    CREATE TABLE conversations (id INTEGER PRIMARY KEY, order_id INTEGER NULL, type TEXT, status TEXT DEFAULT "open", created_by INTEGER);
    CREATE TABLE conversation_participants (conversation_id INTEGER, user_id INTEGER);
    CREATE TABLE messages (id INTEGER PRIMARY KEY, conversation_id INTEGER, sender_user_id INTEGER, message_type TEXT, content TEXT);
');
AiOrderDraftService::ensureSchema($pdo);

$pdo->exec("
    INSERT INTO users VALUES
      (1, 'uid_cust1', 'Minh Anh', 'minhanh@example.com', '0901234567', 'customer', 'active', NULL),
      (2, 'uid_seller', 'Chủ Quán', 'seller@example.com', '0900000002', 'seller', 'active', NULL);
    INSERT INTO merchants VALUES (1, 2, 'Cơm Tấm Sài Gòn', 'active'), (2, 2, 'Phở Gia Truyền', 'active');
    INSERT INTO stores VALUES
      (10, 1, 'Cơm Tấm Sài Gòn', '12 Lê Lợi, Q1', 10.77, 106.70, 'active', 1, '06:00', '22:00', 15, NULL),
      (11, 2, 'Phở Gia Truyền', '45 Pasteur, Q1', 10.77, 106.70, 'active', 1, '06:00', '22:00', 12, NULL);
    INSERT INTO menu_categories VALUES (1, 10, 'Cơm'), (2, 11, 'Món sáng');
    INSERT INTO dishes VALUES
      (101, 10, 1, 'Cơm Tấm Sườn Bì Chả', 'Cơm tấm sườn nướng than hoa', 45000, '', 1, 30, 15, 4.8, NULL),
      (102, 10, 1, 'Cơm Gà Xối Mỡ', 'Cơm gà giòn nóng', 42000, '', 1, 30, 15, 4.7, NULL),
      (103, 11, 2, 'Bánh Mì Trứng Ốp La', 'Bánh mì giòn rụm', 25000, '', 1, 30, 10, 4.6, NULL);
    INSERT INTO user_addresses VALUES
      (1, 1, 'Nhà', 'Minh Anh', '0901234567', '100 Nguyễn Huệ, Q1', 'Bến Nghé', 'Q1', 'TP.HCM', 10.77, 106.70, 1, NULL),
      (2, 1, 'Công ty', 'Minh Anh', '0901234567', '88 Đồng Khởi, Q1', 'Bến Nghé', 'Q1', 'TP.HCM', 10.77, 106.70, 0, NULL);
    INSERT INTO orders VALUES
      (501, 'FH-501', 1, 10, 'preparing', 'cod', 'unpaid', 45000, 15000, 0, 60000, '100 Nguyễn Huệ, Q1', 10.77, 106.70, 'Minh Anh', '0901234567', '', '2026-12-01 11:00:00', '2026-12-01 11:05:00', NULL);
    INSERT INTO order_items VALUES (1, 501, 101, 'Cơm Tấm Sườn Bì Chả', 45000, 1, 45000, '');
");

$user = ['id' => 1, 'name' => 'Minh Anh', 'role' => 'customer', 'status' => 'active'];
$cfg = ['delivery_fee' => 15000];

// 4a. Flagship sentence OVER budget (2 x 45k + 15k ship = 105k > 70k)
$ctxFlagshipOver = [
    'conversationId' => 'opt_flagship_over',
    'message' => 'Cho tui 2 phần như hồi nãy, đừng cay, tổng cả ship dưới 70k nha.',
    'history' => [
        ['question' => 'Cho xem quán Cơm Tấm Sài Gòn', 'answer' => 'Gợi ý: Cơm Tấm Sườn Bì Chả (45.000đ) từ Cơm Tấm Sài Gòn.', 'dishIds' => ['101']],
    ],
    'summary' => ['activeDishIds' => ['101']],
];
$resOver = AiOrderingOrchestrator::handle($pdo, $cfg, $user, $ctxFlagshipOver);
optAssert(!empty($resOver['message']), 'flagship over-budget handled by orchestrator');
optAssert((int)($resOver['orderDraft']['items'][0]['quantity'] ?? 0) === 2, 'flagship extracts qty=2');
$overNote = (string)($resOver['orderDraft']['items'][0]['note'] ?? ($resOver['orderDraft']['items'][0]['kitchenNote'] ?? ''));
optAssert(str_contains(mb_strtolower($overNote, 'UTF-8'), 'không cay'), 'flagship extracts kitchenNote=không cay', 'got=' . $overNote);
optAssert(str_contains(MealAdvisor::folded((string)($resOver['message'] ?? '')), 'vuot') || str_contains(MealAdvisor::folded((string)($resOver['message'] ?? '')), '70'), 'flagship reports total exceeds 70k budget');

// 4b. Flagship sentence WITHIN budget (2 x 25k + 15k ship = 65k <= 70k)
$ctxFlagshipOk = [
    'conversationId' => 'opt_flagship_ok',
    'message' => 'Cho tui 2 phần như hồi nãy, đừng cay, tổng cả ship dưới 70k nha.',
    'history' => [
        ['question' => 'Bánh Mì Trứng Ốp La bao nhiêu tiền?', 'answer' => 'Bánh Mì Trứng Ốp La giá 25.000đ từ Phở Gia Truyền.', 'dishIds' => ['103']],
    ],
    'summary' => ['activeDishIds' => ['103']],
];
$resOk = AiOrderingOrchestrator::handle($pdo, $cfg, $user, $ctxFlagshipOk);
optAssert(!empty($resOk['message']), 'flagship within-budget handled by orchestrator');
optAssert(str_contains(MealAdvisor::folded((string)($resOk['message'] ?? '')), 'nam trong ngan sach') || str_contains(MealAdvisor::folded((string)($resOk['message'] ?? '')), '65'), 'flagship confirms total within 70k budget');

// 4c. Self-correction quantity: "không phải hai phần, một phần thôi"
AiOrderingOrchestrator::handle($pdo, $cfg, $user, [
    'conversationId' => 'opt_corr',
    'message' => 'Đặt 2 phần Cơm Tấm Sườn Bì Chả',
    'history' => [],
    'summary' => ['activeDishIds' => ['101']],
]);
$resCorr = AiOrderingOrchestrator::handle($pdo, $cfg, $user, [
    'conversationId' => 'opt_corr',
    'message' => 'À không phải hai phần, một phần thôi nha',
    'history' => [],
    'summary' => ['activeDishIds' => ['101']],
]);
optAssert((int)($resCorr['orderDraft']['items'][0]['quantity'] ?? 0) === 1, 'self-correction updates quantity from 2 to 1', 'got=' . (int)($resCorr['orderDraft']['items'][0]['quantity'] ?? 0));

// 4d. Negated cancel in FoodHubSupport: "đừng hủy đơn #501"
$replyKeep = FoodHubSupport::reply($pdo, $user, [
    'message' => 'Thôi đừng hủy đơn #501 nữa, để đó giúp mình',
    'history' => [],
    'summary' => [],
], 15000.0);
optAssert(is_string($replyKeep) && $replyKeep !== '', 'negated cancel handled by FoodHubSupport');
optAssert(!str_contains((string)$replyKeep, 'Xác nhận hủy đơn'), 'negated cancel does NOT trigger cancel confirmation');
optAssert(str_contains(MealAdvisor::folded((string)$replyKeep), 'giu nguyen'), 'negated cancel confirms keeping order');

// 4e. Negated item removal: "thôi không lấy món đó nữa"
AiOrderingOrchestrator::handle($pdo, $cfg, $user, [
    'conversationId' => 'opt_rem',
    'message' => 'Đặt 1 phần Cơm Tấm Sườn Bì Chả',
    'history' => [],
    'summary' => ['activeDishIds' => ['101']],
]);
$resRem = AiOrderingOrchestrator::handle($pdo, $cfg, $user, [
    'conversationId' => 'opt_rem',
    'message' => 'Thôi không lấy món đó nữa',
    'history' => [],
    'summary' => ['activeDishIds' => ['101']],
]);
optAssert(empty($resRem['orderDraft']['items'] ?? []), 'negated item removal clears item from draft');

// 4f. MealAdvisor::localIntent preserves canFilter with "tính cả phí ship"
$local = MealAdvisor::localIntent(['message' => 'Tìm món dưới 60k tính cả phí ship', 'budget' => 200000, 'history' => []]);
optAssert($local['canFilter'] === true && (int)$local['budget'] === 60000, 'localIntent keeps canFilter=true with shipping budget phrase');
$localNoSpicy = MealAdvisor::localIntent(['message' => 'tìm món đừng cay dưới 50k', 'budget' => 200000, 'history' => []]);
$filterLabels = array_map(static fn(array $f): string => (string)$f['label'], $localNoSpicy['filters']);
optAssert(in_array('không cay', $filterLabels, true), 'localIntent parses đừng cay into không cay filter');

// ============================================================================
// 5. FoodVisionMatcher Honesty (confidence separation, blurry, multi-dish, allergy)
// ============================================================================
$blurryRes = FoodVisionMatcher::analyzeAndMatch(
    $pdo,
    $cfg,
    'https://chinh.alwaysdata.net/food-delivery-api/api',
    [
        'imageUrl' => 'https://res.cloudinary.com/demo/image/upload/v1/blurry.jpg',
        'message' => 'tìm món này',
        'budget' => 100000,
        'budgetScope' => 'food',
        'limit' => 5,
    ],
    15000.0,
    static fn(): array => [
        'isFood' => true,
        'dishName' => 'Cơm sườn nướng',
        'foodFamily' => 'com',
        'category' => 'Cơm',
        'mainIngredients' => ['cơm', 'sườn nướng'],
        'cookingMethod' => 'nuong',
        'flavorProfile' => ['mặn ngọt'],
        'servingType' => 'dĩa',
        'visualSummary' => 'Ảnh hơi mờ nhưng có dáng cơm sườn.',
        'searchKeywords' => ['cơm sườn'],
        'confidence' => 0.42,
        'imageQuality' => 'blurry',
        'dishCount' => 1,
        'detectedDishes' => ['Cơm sườn nướng'],
    ]
);
optAssert(($blurryRes['visionAnalysis']['imageQuality'] ?? '') === 'blurry', 'vision preserves blurry imageQuality');
optAssert(($blurryRes['visionAnalysis']['confidenceLevel'] ?? '') === 'low', 'vision marks 0.42 detectionConfidence as low');
optAssert(abs((float)($blurryRes['visionAnalysis']['detectionConfidence'] ?? 0) - 0.42) < 0.01, 'vision exposes detectionConfidence separately');
optAssert(!empty($blurryRes['visionAnalysis']['safetyDisclaimer']), 'vision attaches allergy safetyDisclaimer');
optAssert(str_contains(MealAdvisor::folded((string)$blurryRes['message']), 'mo') || str_contains(MealAdvisor::folded((string)$blurryRes['message']), 'chua chac chan'), 'blurry vision reply warns user honestly');
optAssert(str_contains(MealAdvisor::folded((string)$blurryRes['message']), 'di ung'), 'vision reply includes allergy caveat');
optAssert(isset($blurryRes['recommendations'][0]['similarityIndex']), 'vision recommendation separates heuristic similarityIndex');

$multiRes = FoodVisionMatcher::analyzeAndMatch(
    $pdo,
    $cfg,
    'https://chinh.alwaysdata.net/food-delivery-api/api',
    [
        'imageUrl' => 'https://res.cloudinary.com/demo/image/upload/v1/table.jpg',
        'message' => 'tìm món trong ảnh',
        'budget' => 100000,
        'budgetScope' => 'food',
        'limit' => 5,
    ],
    15000.0,
    static fn(): array => [
        'isFood' => true,
        'dishName' => 'Cơm Tấm Sườn',
        'foodFamily' => 'com',
        'category' => 'Cơm',
        'mainIngredients' => ['cơm', 'sườn nướng'],
        'cookingMethod' => 'nuong',
        'flavorProfile' => ['đậm đà'],
        'servingType' => 'dĩa',
        'visualSummary' => 'Bàn ăn có nhiều món.',
        'searchKeywords' => ['cơm tấm'],
        'confidence' => 0.88,
        'imageQuality' => 'clear',
        'dishCount' => 3,
        'detectedDishes' => ['Cơm tấm sườn', 'Gỏi cuốn', 'Trà đá'],
    ]
);
optAssert((int)($multiRes['visionAnalysis']['dishCount'] ?? 0) === 3, 'vision exposes dishCount=3 for multi-dish photo');
optAssert(str_contains(MealAdvisor::folded((string)$multiRes['message']), 'nhieu mon'), 'multi-dish vision reply asks user which dish they want');

// ============================================================================
// 6. AiQualityMonitor Extended Non-PII Telemetry
// ============================================================================
$tmpMetrics = sys_get_temp_dir() . DIRECTORY_SEPARATOR . 'foodhub-opt-metrics-' . bin2hex(random_bytes(4)) . '.json';
try {
    AiQualityMonitor::recordMetric($tmpMetrics, [
        'latencyMs' => 120.5,
        'providerMs' => 85.0,
        'promptTokens' => 420,
        'completionTokens' => 110,
        'totalTokens' => 530,
        'source' => 'groq',
        'branch' => 'meal_advisor_llm',
        'model' => MealAdvisor::GROQ_MODEL,
        'fewShotEnabled' => true,
        'fewShotCount' => 2,
        'retrievalHit' => true,
        'fallbackReason' => null,
        'providerCalls' => 1,
        'toolCalls' => 1,
        'taskOutcome' => 'completed',
    ]);
    AiQualityMonitor::recordMetric($tmpMetrics, [
        'latencyMs' => 18.2,
        'providerMs' => 0.0,
        'totalTokens' => 0,
        'source' => 'ordering_orchestrator',
        'branch' => 'ordering_orchestrator',
        'fewShotEnabled' => true,
        'fewShotCount' => 0,
        'retrievalHit' => true,
        'fallbackReason' => null,
        'providerCalls' => 0,
        'toolCalls' => 2,
        'taskOutcome' => 'awaiting_confirmation',
    ]);
    AiQualityMonitor::recordMetric($tmpMetrics, [
        'latencyMs' => 95.0,
        'providerMs' => 90.0,
        'totalTokens' => 0,
        'source' => 'local_fallback',
        'branch' => 'meal_advisor_fallback',
        'fewShotEnabled' => true,
        'fewShotCount' => 2,
        'retrievalHit' => false,
        'fallbackReason' => 'provider_timeout',
        'providerCalls' => 1,
        'toolCalls' => 0,
        'taskOutcome' => 'fallback',
        'providerError' => true,
    ]);

    $rep = AiQualityMonitor::report(null, $tmpMetrics);
    optAssert($rep['sampleSize'] === 3, 'telemetry sampleSize=3');
    optAssert(($rep['byBranch']['ordering_orchestrator'] ?? 0) === 1, 'telemetry tracks byBranch');
    optAssert(($rep['byFallbackReason']['provider_timeout'] ?? 0) === 1, 'telemetry tracks byFallbackReason');
    optAssert(($rep['byTaskOutcome']['awaiting_confirmation'] ?? 0) === 1, 'telemetry tracks byTaskOutcome');
    optAssert($rep['providerCallsTotal'] === 2, 'telemetry tracks providerCallsTotal');
    optAssert($rep['toolCallsTotal'] === 3, 'telemetry tracks toolCallsTotal');
    optAssert(abs((float)$rep['retrievalHitRate'] - 66.7) < 0.2, 'telemetry computes retrievalHitRate');
    optAssert(abs((float)$rep['fewShotUsageRate'] - 66.7) < 0.2, 'telemetry computes fewShotUsageRate');
    $rawFile = (string)file_get_contents($tmpMetrics);
    optAssert(!str_contains($rawFile, 'Minh Anh') && !str_contains($rawFile, '0901234567'), 'telemetry stores no PII');
} finally {
    if (is_file($tmpMetrics)) {
        @unlink($tmpMetrics);
    }
}

echo "FOODHUB_AI_OPTIMIZATION_TESTS: pass={$pass} fail={$fail}\n";
if ($fail > 0) {
    foreach ($failures as $f) {
        echo "  FAIL: {$f}\n";
    }
    exit(1);
}
echo "ALL {$pass} AI OPTIMIZATION REGRESSION CHECKS PASSED!\n";

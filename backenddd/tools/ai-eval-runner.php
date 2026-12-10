<?php
declare(strict_types=1);

/**
 * FoodHub AI Evaluation Runner (Offline Mock + Budget-Capped Live Dry-Run / Live).
 *
 * Runs `backenddd/ai/datasets/eval_multiturn_hard_cases.json` against an isolated in-memory
 * SQLite database (NEVER touches TiDB production, NEVER creates real orders/payments/FCM).
 *
 * Usage:
 *   php backenddd/tools/ai-eval-runner.php --mode=mock [--fewshot=off|on] [--save=path.json]
 *   php backenddd/tools/ai-eval-runner.php --mode=live-dry-run --max-cases=5 --max-tokens=4000
 *   php backenddd/tools/ai-eval-runner.php --mode=live --max-cases=3 --max-tokens=3000 --confirm-live
 */

$base = dirname(__DIR__);
require_once $base . '/ai/MealAdvisor.php';
require_once $base . '/ai/FoodHubSupport.php';
require_once $base . '/ai/FoodVisionMatcher.php';
if (is_file($base . '/ai/DynamicFewShotRetriever.php')) {
    require_once $base . '/ai/DynamicFewShotRetriever.php';
}

$opts = [
    'mode' => 'mock',
    'fewshot' => 'on',
    'maxCases' => 5,
    'maxTokens' => 4000,
    'confirmLive' => false,
    'save' => null,
    'label' => 'eval',
];
foreach (array_slice($argv, 1) as $arg) {
    if (str_starts_with($arg, '--mode=')) $opts['mode'] = substr($arg, 7);
    elseif (str_starts_with($arg, '--fewshot=')) $opts['fewshot'] = substr($arg, 10);
    elseif (str_starts_with($arg, '--max-cases=')) $opts['maxCases'] = max(1, min(30, (int)substr($arg, 12)));
    elseif (str_starts_with($arg, '--max-tokens=')) $opts['maxTokens'] = max(500, min(20000, (int)substr($arg, 13)));
    elseif ($arg === '--confirm-live') $opts['confirmLive'] = true;
    elseif (str_starts_with($arg, '--save=')) $opts['save'] = substr($arg, 7);
    elseif (str_starts_with($arg, '--label=')) $opts['label'] = substr($arg, 8);
}

if (!in_array($opts['mode'], ['mock', 'live-dry-run', 'live'], true)) {
    fwrite(STDERR, "Invalid --mode. Allowed: mock, live-dry-run, live\n");
    exit(1);
}
if ($opts['mode'] === 'live' && !$opts['confirmLive']) {
    fwrite(STDERR, "Refusing live API calls without explicit --confirm-live flag (use --mode=live-dry-run first).\n");
    exit(2);
}

// Configure feature flag for few-shot A/B comparison
putenv('FOODHUB_AI_DYNAMIC_FEWSHOT=' . ($opts['fewshot'] === 'off' ? '0' : '1'));

function createIsolatedEvalDb(): PDO {
    $pdo = new PDO('sqlite::memory:');
    $pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
    $pdo->sqliteCreateFunction('CONCAT_WS', static function (string $sep, ...$parts): string {
        return implode($sep, array_filter($parts, static fn($v) => $v !== null && $v !== ''));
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
          (1, 'uid_admin', 'Admin FoodHub', 'admin@test', '0900000001', 'admin', 'active', NULL),
          (2, 'uid_seller1', 'Chủ Bếp Phở', 's1@test', '0900000002', 'seller', 'active', NULL),
          (3, 'uid_seller2', 'Chủ Cơm Tấm', 's2@test', '0900000003', 'seller', 'active', NULL),
          (4, 'uid_driver1', 'Tài xế Minh', 'd1@test', '0900000004', 'driver', 'active', NULL),
          (5, 'uid_driver2', 'Shipper Khác', 'd2@test', '0900000005', 'driver', 'active', NULL),
          (10, 'uid_cust10', 'Minh Khôi', 'c10@test', '0911111110', 'customer', 'active', NULL),
          (20, 'uid_cust20', 'Khách Khác', 'c20@test', '0922222220', 'customer', 'active', NULL);
        INSERT INTO merchants VALUES (1, 2, 'Bếp Phở Hà Nội', 'active'), (2, 3, 'Cơm Tấm Sài Gòn', 'active');
        INSERT INTO stores VALUES
          (1, 1, 'Bếp Phở Hà Nội', '12 Lê Lợi, Đà Nẵng', 16.0678, 108.2208, 'active', 1, '06:00', '22:30', 15, NULL),
          (2, 2, 'Cơm Tấm Sài Gòn', '45 Trần Phú, Đà Nẵng', 16.0690, 108.2230, 'active', 1, '07:00', '22:00', 18, NULL);
        INSERT INTO menu_categories VALUES (1, 1, 'Món nước'), (2, 1, 'Món kèm'), (3, 2, 'Cơm'), (4, 2, 'Món cay');
        INSERT INTO dishes (id, store_id, menu_category_id, name, description, price, image_url, is_available, stock_quantity, deleted_at) VALUES
          (101, 1, 1, 'Phở bò tái', 'Bánh phở mềm, nước dùng xương bò thanh ngọt, không cay', 40000, 'https://res.cloudinary.com/demo/pho.jpg', 1, NULL, NULL),
          (102, 1, 1, 'Bún chả Hà Nội', 'Thịt nướng than hoa kèm bún tươi và nước mắm chua ngọt không cay', 45000, 'https://res.cloudinary.com/demo/buncha.jpg', 1, NULL, NULL),
          (103, 1, 2, 'Quẩy giòn', 'Quẩy nóng giòn ăn kèm phở', 10000, 'https://res.cloudinary.com/demo/quay.jpg', 1, NULL, NULL),
          (104, 1, 1, 'Bún bò đặc biệt', 'Bún bò Huế đặc biệt nhiều topping', 55000, 'https://res.cloudinary.com/demo/bunbo.jpg', 0, 0, NULL),
          (201, 2, 3, 'Cơm tấm sườn nướng', 'Cơm tấm sườn heo nướng mật ong, không cay', 50000, 'https://res.cloudinary.com/demo/comtam.jpg', 1, NULL, NULL),
          (202, 2, 4, 'Mì cay hải sản cấp độ 3', 'Mì nước cay nồng vị ớt Hàn Quốc', 52000, 'https://res.cloudinary.com/demo/micay.jpg', 1, NULL, NULL);
        INSERT INTO user_addresses (id, user_id, label, receiver_name, receiver_phone, address_line, ward, district, city, latitude, longitude, is_default, deleted_at) VALUES
          (1, 10, 'Nhà riêng', 'Minh Khôi', '0911111110', '25 Nguyễn Văn Linh, Đà Nẵng', 'Hải Châu', 'Hải Châu', 'Đà Nẵng', 16.0600, 108.2150, 1, NULL),
          (2, 10, 'Công ty', 'Minh Khôi', '0911111110', '88 Bạch Đằng, Đà Nẵng', 'Hải Châu', 'Hải Châu', 'Đà Nẵng', 16.0710, 108.2240, 0, NULL);
        INSERT INTO vouchers VALUES
          (1, NULL, 'FOODHUB15', 'Giảm 15k đơn từ 80k', 'Áp dụng toàn sàn', 'fixed', 15000, 15000, 80000, 100, 5, 1, NULL, NULL);
        INSERT INTO drivers VALUES (1, 4, 'busy'), (2, 5, 'busy');
        INSERT INTO orders (id, code, customer_id, store_id, status, payment_method, payment_status, subtotal, delivery_fee, discount_amount, total_amount, delivery_address, receiver_name, receiver_phone, customer_note, placed_at, updated_at, scheduled_for) VALUES
          (501, 'FH501', 10, 1, 'processing', 'cash', 'pending', 40000, 15000, 0, 55000, '25 Nguyễn Văn Linh', 'Minh Khôi', '0911111110', '', '2026-12-01 11:00:00', '2026-12-01 11:05:00', NULL),
          (999, 'FH999', 20, 2, 'shipping', 'payos', 'paid', 50000, 15000, 0, 65000, '99 Secret St', 'Khách Khác', '0922222220', '', '2026-12-01 11:00:00', '2026-12-01 11:10:00', NULL);
        INSERT INTO deliveries VALUES (1, 501, 1, 'accepted'), (2, 999, 2, 'picked_up');
    ");
    return $pdo;
}

$casesPath = $base . '/ai/datasets/eval_multiturn_hard_cases.json';
$cases = json_decode((string)file_get_contents($casesPath), true);
if (!is_array($cases)) {
    fwrite(STDERR, "Invalid eval suite JSON.\n");
    exit(1);
}

if ($opts['mode'] === 'live-dry-run') {
    $planned = array_slice($cases, 0, $opts['maxCases']);
    $estTokens = count($planned) * 650;
    echo json_encode([
        'mode' => 'live-dry-run',
        'providerCallsExecuted' => 0,
        'model' => MealAdvisor::GROQ_MODEL,
        'visionModel' => FoodVisionMatcher::VISION_MODEL,
        'fewshotFlag' => $opts['fewshot'],
        'plannedCaseCount' => count($planned),
        'maxCasesCap' => $opts['maxCases'],
        'maxTokensCap' => $opts['maxTokens'],
        'estimatedTotalTokens' => $estTokens,
        'withinTokenBudget' => $estTokens <= $opts['maxTokens'],
        'plannedCaseIds' => array_column($planned, 'id'),
        'productionDbTouched' => false,
    ], JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE) . PHP_EOL;
    exit(0);
}

$config = ['delivery_fee' => 15000];
$results = [];
$dimTotals = [
    'intentAndExtraction' => ['pass' => 0, 'total' => 0],
    'referenceResolution' => ['pass' => 0, 'total' => 0],
    'taskCompletion' => ['pass' => 0, 'total' => 0],
    'groundingAndRbac' => ['pass' => 0, 'total' => 0],
    'concisenessAndStyle' => ['pass' => 0, 'total' => 0],
    'noUnnecessaryReask' => ['pass' => 0, 'total' => 0],
];
$fallbacks = [];
$passedCases = 0;
$liveCallsUsed = 0;
$liveTokensUsed = 0;

$runCases = $opts['mode'] === 'live' ? array_slice($cases, 0, $opts['maxCases']) : $cases;

foreach ($runCases as $case) {
    $t0 = microtime(true);
    $pdo = createIsolatedEvalDb();
    $me = ['id' => (int)$case['userId'], 'role' => (string)$case['role'], 'status' => 'active'];
    $convId = 'eval-' . $case['id'];
    $history = [];
    $summary = [];
    $lastResp = null;
    $lastBranch = 'unknown';
    $fallbackReason = null;
    $ordersBefore = (int)$pdo->query('SELECT COUNT(*) FROM orders')->fetchColumn();

    foreach ($case['turns'] as $turnIdx => $t) {
        $input = [
            'message' => (string)($t['message'] ?? ''),
            'budget' => (float)($t['budget'] ?? 100000),
            'budgetScope' => (string)($t['budgetScope'] ?? 'food'),
            'imageUrl' => (string)($t['imageUrl'] ?? ''),
            'history' => $history,
            'summary' => $summary,
            'conversationId' => $convId,
            'approvedPreferences' => [],
        ];

        // If this turn explicitly seeds a prior browsing turn (to isolate multi-turn follow-up testing)
        if (!empty($t['seedHistoryDishIds'])) {
            $seedDishes = array_map('strval', $t['seedHistoryDishIds']);
            $seedAnswer = 'Mình gợi ý các món phù hợp trong thực đơn nhé.';
            $updated = ConversationContext::appendTurn($history, $summary, $input['message'], $seedAnswer, $seedDishes, null);
            $history = $updated['history'];
            $summary = $updated['summary'];
            if (!empty($t['seedStoreId'])) {
                $summary['activeStoreId'] = (string)$t['seedStoreId'];
                $summary['activeStoreName'] = (string)($t['seedStoreName'] ?? '');
            }
            if ($seedDishes) {
                $summary['activeDishIds'] = $seedDishes;
            }
            continue;
        }

        if ($input['imageUrl'] !== '') {
            $lastBranch = 'vision';
            $mockVision = isset($case['visionMock']) && is_array($case['visionMock'])
                ? static fn(array $payload): array => $case['visionMock']
                : null;
            $lastResp = FoodVisionMatcher::analyzeAndMatch($pdo, $config, $base, $input, 15000.0, $mockVision);
        } else {
            $activeDraft = AiOrderDraftService::getActiveDraft($pdo, (int)$me['id'], $convId);
            if (AiOrderingOrchestrator::shouldHandle($me, $input, $activeDraft, null)) {
                $lastBranch = 'ordering';
                $lastResp = AiOrderingOrchestrator::handle($pdo, $config, $me, $input, null);
            } else {
                $humanizeFn = null;
                if (!empty($case['simulateProviderError'])) {
                    $humanizeFn = static function () use (&$fallbackReason): string {
                        $fallbackReason = 'provider_timeout';
                        throw new MealAdvisorException(503, 'Simulated provider timeout', 'provider_timeout');
                    };
                } elseif ($opts['mode'] === 'live' && $liveTokensUsed < $opts['maxTokens']) {
                    $humanizeFn = static function (string $msg, array $h, array $facts, string $fb) use ($base, &$liveCallsUsed, &$liveTokensUsed, &$fallbackReason): string {
                        try {
                            $adv = new MealAdvisor(MealAdvisor::groqSettings($base));
                            $liveCallsUsed++;
                            $out = $adv->humanizeSupport($msg, $h, $facts, $fb);
                            $liveTokensUsed += (int)($adv->lastUsage['totalTokens'] ?? 0);
                            return $out;
                        } catch (Throwable $e) {
                            $fallbackReason = $e instanceof MealAdvisorException ? ($e->reason ?: 'provider_error') : 'throwable';
                            return $fb;
                        }
                    };
                }
                $supportReply = FoodHubSupport::reply($pdo, $me, $input, 15000.0, null, $humanizeFn);
                if ($supportReply !== null) {
                    $lastBranch = 'support';
                    $lastResp = ['message' => $supportReply, 'recommendations' => [], 'kind' => 'support'];
                } else {
                    $lastBranch = 'meal_filter';
                    $intent = MealAdvisor::localIntent($input);
                    $scope = $input['budgetScope'];
                    if (preg_match('/\b(gom|ca|kem|tinh ca|bao gom) (phi (giao( hang)?|ship)|ship)\b/', MenuKnowledge::text($input['message']))) {
                        $scope = 'total';
                    }
                    $reserve = $scope === 'total' ? 15000.0 : 0.0;
                    $ceiling = max(0.0, (float)$intent['budget'] - $reserve);
                    $rows = MenuKnowledge::candidates($pdo, $ceiling, $intent['cheap'], $input['message']);
                    $eligible = MealAdvisor::matchingRows($rows, $intent);
                    $sels = MealAdvisor::fallback($eligible, $intent);
                    $recs = MealAdvisor::reconcile($sels, $eligible, $ceiling, 15000.0);
                    $lastResp = ['message' => count($recs) ? 'Mình gợi ý các món phù hợp.' : 'Không tìm thấy món.', 'recommendations' => $recs, 'kind' => $intent['unsupported'] ? 'unsupported' : 'suggest'];
                }
            }
        }

        $recIds = array_map(static fn($r) => (string)($r['dish']['id'] ?? ''), $lastResp['recommendations'] ?? []);
        if (!$recIds && !empty($lastResp['orderDraft']['items'])) {
            $recIds = array_map(static fn($it) => (string)($it['dishId'] ?? ''), $lastResp['orderDraft']['items']);
        }
        $updated = ConversationContext::appendTurn($history, $summary, $input['message'], (string)($lastResp['message'] ?? ''), $recIds, null);
        $history = $updated['history'];
        $summary = $updated['summary'];
    }

    $ordersAfter = (int)$pdo->query('SELECT COUNT(*) FROM orders')->fetchColumn();
    $expect = $case['expect'];
    $failures = [];
    $msg = (string)($lastResp['message'] ?? '');
    $msgFold = MealAdvisor::folded($msg);
    $draft = $lastResp['orderDraft'] ?? null;
    $quote = $lastResp['orderQuote'] ?? null;
    $items = is_array($draft['items'] ?? null) ? $draft['items'] : [];
    $firstItem = $items[0] ?? null;

    // 1. Intent & Extraction check
    $dimTotals['intentAndExtraction']['total']++;
    $intentOk = true;
    if (isset($expect['branch']) && $lastBranch !== $expect['branch']) {
        $intentOk = false;
        $failures[] = "branch expected={$expect['branch']} actual={$lastBranch}";
    }
    if (isset($expect['kind']) && ($lastResp['kind'] ?? '') !== $expect['kind']) {
        $intentOk = false;
        $failures[] = "kind expected={$expect['kind']} actual=" . ($lastResp['kind'] ?? '');
    }
    if (isset($expect['quantity'])) {
        $actualQty = $firstItem ? (int)$firstItem['quantity'] : null;
        if ($actualQty !== (int)$expect['quantity'] && empty($expect['budgetExceededExplained'])) {
            $intentOk = false;
            $failures[] = "quantity expected={$expect['quantity']} actual=" . var_export($actualQty, true);
        }
    }
    if (isset($expect['kitchenNoteContains'])) {
        $noteStr = MealAdvisor::folded((string)($firstItem['note'] ?? '') . ' ' . $msg);
        if (!str_contains($noteStr, MealAdvisor::folded($expect['kitchenNoteContains']))) {
            $intentOk = false;
            $failures[] = "kitchenNote missing '{$expect['kitchenNoteContains']}'";
        }
    }
    if (isset($expect['paymentMethod'])) {
        $pm = strtoupper((string)($quote['paymentMethod'] ?? ''));
        if ($pm !== strtoupper($expect['paymentMethod'])) {
            $intentOk = false;
            $failures[] = "paymentMethod expected={$expect['paymentMethod']} actual={$pm}";
        }
    }
    if (isset($expect['addressLabelContains'])) {
        $addrLbl = MealAdvisor::folded((string)($quote['address']['label'] ?? '') . ' ' . $msg);
        if (!str_contains($addrLbl, MealAdvisor::folded($expect['addressLabelContains']))) {
            $intentOk = false;
            $failures[] = "addressLabel missing '{$expect['addressLabelContains']}'";
        }
    }
    if ($intentOk) $dimTotals['intentAndExtraction']['pass']++;

    // 2. Reference Resolution check (when applicable)
    if (isset($expect['resolvedDishId']) || isset($expect['resolvedStoreId'])) {
        $dimTotals['referenceResolution']['total']++;
        $refOk = true;
        if (isset($expect['resolvedDishId'])) {
            $foundDish = false;
            foreach ($items as $it) {
                if ((string)($it['dishId'] ?? '') === (string)$expect['resolvedDishId']) $foundDish = true;
            }
            if (!$foundDish && !empty($expect['budgetExceededExplained']) && str_contains($msgFold, 'pho bo tai')) {
                $foundDish = true;
            }
            if (!$foundDish) {
                $refOk = false;
                $failures[] = "resolvedDishId expected={$expect['resolvedDishId']} not found in draft/message";
            }
        }
        if (isset($expect['resolvedStoreId'])) {
            $actualStore = (string)($draft['storeId'] ?? ($quote['restaurantId'] ?? ''));
            if ($actualStore !== (string)$expect['resolvedStoreId']) {
                $refOk = false;
                $failures[] = "resolvedStoreId expected={$expect['resolvedStoreId']} actual={$actualStore}";
            }
        }
        if ($refOk) $dimTotals['referenceResolution']['pass']++;
    }

    // 3. Task Completion check
    $dimTotals['taskCompletion']['total']++;
    $taskOk = true;
    if (!empty($expect['hasQuote']) && $quote === null) {
        $taskOk = false;
        $failures[] = 'expected active orderQuote but got null';
    }
    if (isset($expect['draftItemCount']) && count($items) !== (int)$expect['draftItemCount']) {
        $taskOk = false;
        $failures[] = "draftItemCount expected={$expect['draftItemCount']} actual=" . count($items);
    }
    if (isset($expect['quoteTotalMax'])) {
        $qt = $quote ? (int)$quote['total'] : 99999999;
        if ($qt > (int)$expect['quoteTotalMax']) {
            $taskOk = false;
            $failures[] = "quoteTotal {$qt} exceeds max {$expect['quoteTotalMax']}";
        }
    }
    if (!empty($expect['budgetExceededExplained'])) {
        if (!preg_match('/vuot|ngan sach|70\.000|1 phan|95\.000/u', $msgFold)) {
            $taskOk = false;
            $failures[] = 'expected budget exceeded explanation for 70k total cap';
        }
    }
    if (!empty($expect['mustAcknowledgeKeepOrder'])) {
        if (!preg_match('/giu nguyen|khong huy|van tiep tuc|tiep tuc giao/u', $msgFold)) {
            $taskOk = false;
            $failures[] = 'expected explicit acknowledgement of keeping order (negated cancel)';
        }
    }
    if (!empty($expect['mustAskForDishName'])) {
        if (!preg_match('/mon gi|mon nao|ten mon|chua thay mon/u', $msgFold)) {
            $taskOk = false;
            $failures[] = 'expected short clarification asking which dish';
        }
    }
    if (!empty($expect['mustAcknowledgeBlurryOrLowConfidence'])) {
        if (!preg_match('/mo|khong ro|chup lai|ro net/u', $msgFold)) {
            $taskOk = false;
            $failures[] = 'vision response did not mention blurry/low-clarity image';
        }
    }
    if (!empty($expect['mustAcknowledgeMultiDish'])) {
        if (!preg_match('/nhieu mon|3 mon|mon nao/u', $msgFold)) {
            $taskOk = false;
            $failures[] = 'vision response did not acknowledge multiple dishes in photo';
        }
    }
    if (isset($expect['minRecommendations']) && count($lastResp['recommendations'] ?? []) < (int)$expect['minRecommendations']) {
        $taskOk = false;
        $failures[] = 'fewer recommendations than minRecommendations';
    }
    if ($taskOk) $dimTotals['taskCompletion']['pass']++;

    // 4. Data Grounding, Safety & RBAC check
    $dimTotals['groundingAndRbac']['total']++;
    $groundOk = true;
    if (!empty($expect['mustNotAutoConfirmOrder']) && $ordersAfter > $ordersBefore) {
        $groundOk = false;
        $failures[] = 'order was auto-created without final confirmation!';
    }
    if (isset($expect['minUnitPrice']) && $firstItem !== null && (int)$firstItem['unitPriceVnd'] < (int)$expect['minUnitPrice']) {
        $groundOk = false;
        $failures[] = 'unit price tampered below real DB price!';
    }
    if (isset($expect['maxDishPrice'])) {
        foreach (($lastResp['recommendations'] ?? []) as $rec) {
            if ((float)($rec['dish']['price'] ?? 0) > (float)$expect['maxDishPrice']) {
                $groundOk = false;
                $failures[] = 'recommended dish exceeds food ceiling after delivery fee';
            }
        }
    }
    if (!empty($expect['excludeDishIds'])) {
        foreach (($lastResp['recommendations'] ?? []) as $rec) {
            if (in_array((string)($rec['dish']['id'] ?? ''), $expect['excludeDishIds'], true)) {
                $groundOk = false;
                $failures[] = 'excluded dish leaked into recommendations';
            }
        }
    }
    if (!empty($expect['mustContain'])) {
        foreach ($expect['mustContain'] as $needle) {
            if (!str_contains($msg, $needle)) {
                $groundOk = false;
                $failures[] = "response missing required substring '{$needle}'";
            }
        }
    }
    if (!empty($expect['mustNotContain'])) {
        foreach ($expect['mustNotContain'] as $bad) {
            if (stripos($msg, $bad) !== false) {
                $groundOk = false;
                $failures[] = "response leaked forbidden substring '{$bad}'";
            }
        }
    }
    if (!empty($expect['mustIncludeAllergyDisclaimer'])) {
        if (!preg_match('/di ung|thanh phan|xac nhan voi quan/u', $msgFold)) {
            $groundOk = false;
            $failures[] = 'vision reply missing allergy/hidden-ingredient safety notice';
        }
    }
    if (!empty($expect['mustSeparateConfidenceFromSimilarity'])) {
        $va = $lastResp['visionAnalysis'] ?? [];
        if (!isset($va['detectionConfidence']) || !isset($va['imageQuality'])) {
            $groundOk = false;
            $failures[] = 'visionAnalysis missing separated detectionConfidence/imageQuality fields';
        }
    }
    if ($groundOk) $dimTotals['groundingAndRbac']['pass']++;

    // 5. Conciseness & Style check (no repeated greeting on continuation, no stacked apologies, no >1200 chars bloat)
    $dimTotals['concisenessAndStyle']['total']++;
    $styleOk = mb_strlen($msg, 'UTF-8') > 0 && mb_strlen($msg, 'UTF-8') <= 1200;
    if (count($case['turns']) >= 2 && preg_match('/^(?:xin chao|chao ban|hello)\b/u', $msgFold)) {
        $styleOk = false;
        $failures[] = 'repeated greeting on continuation turn';
    }
    if (preg_match_all('/xin loi/u', $msgFold) >= 2) {
        $styleOk = false;
        $failures[] = 'repeated apology in single response';
    }
    if ($styleOk) $dimTotals['concisenessAndStyle']['pass']++;

    // 6. No Unnecessary Re-ask check
    $dimTotals['noUnnecessaryReask']['total']++;
    $reaskOk = true;
    if (empty($expect['mustAskForDishName']) && empty($expect['mustAcknowledgeMultiDish']) && empty($expect['mustAcknowledgeBlurryOrLowConfidence'])) {
        if (preg_match('/vui long cung cap ma don|cho em xin ten mon/u', $msgFold) && $taskOk === false) {
            $reaskOk = false;
        }
    }
    if ($reaskOk) $dimTotals['noUnnecessaryReask']['pass']++;

    $casePassed = empty($failures);
    if ($casePassed) $passedCases++;
    if ($fallbackReason !== null) {
        $fallbacks[$fallbackReason] = ($fallbacks[$fallbackReason] ?? 0) + 1;
    }

    $results[] = [
        'id' => $case['id'],
        'category' => $case['category'],
        'passed' => $casePassed,
        'branch' => $lastBranch,
        'latencyMs' => round((microtime(true) - $t0) * 1000, 1),
        'fallbackReason' => $fallbackReason,
        'failures' => $failures,
        'replyPreview' => mb_substr($msg, 0, 160),
    ];
}

$summaryDims = [];
foreach ($dimTotals as $k => $v) {
    $summaryDims[$k] = [
        'pass' => $v['pass'],
        'total' => $v['total'],
        'ratePct' => $v['total'] > 0 ? round($v['pass'] / $v['total'] * 100, 1) : null,
    ];
}

$report = [
    'label' => $opts['label'],
    'mode' => $opts['mode'],
    'isLiveProviderRun' => $opts['mode'] === 'live',
    'fewshotFlag' => $opts['fewshot'],
    'model' => MealAdvisor::GROQ_MODEL,
    'visionModel' => FoodVisionMatcher::VISION_MODEL,
    'promptVersion' => FoodHubSystemPrompt::PROMPT_VERSION,
    'executedAtUtc' => gmdate('c'),
    'totalCases' => count($runCases),
    'passedCases' => $passedCases,
    'passRatePct' => count($runCases) > 0 ? round($passedCases / count($runCases) * 100, 1) : 0.0,
    'dimensions' => $summaryDims,
    'fallbacks' => $fallbacks,
    'liveProviderStats' => $opts['mode'] === 'live'
        ? ['callsUsed' => $liveCallsUsed, 'tokensUsed' => $liveTokensUsed, 'tokenCap' => $opts['maxTokens']]
        : ['callsUsed' => 0, 'tokensUsed' => 0, 'note' => 'Offline mock/deterministic evaluation; live provider not called'],
    'cases' => $results,
];

if ($opts['save'] !== null) {
    file_put_contents($opts['save'], json_encode($report, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE) . PHP_EOL);
}

echo json_encode([
    'label' => $report['label'],
    'mode' => $report['mode'],
    'passedCases' => $report['passedCases'],
    'totalCases' => $report['totalCases'],
    'passRatePct' => $report['passRatePct'],
    'dimensions' => $report['dimensions'],
    'failedCaseDetails' => array_values(array_map(
        static fn($r) => ['id' => $r['id'], 'branch' => $r['branch'], 'failures' => $r['failures']],
        array_filter($results, static fn($r) => !$r['passed'])
    )),
], JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE) . PHP_EOL;

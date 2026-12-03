<?php
declare(strict_types=1);

require_once __DIR__ . '/../ai/FoodVisionMatcher.php';

$pass = 0;
$fail = 0;
function check(bool $cond, string $label): void {
    global $pass, $fail;
    if ($cond) {
        $pass++;
    } else {
        $fail++;
        fwrite(STDERR, "FAIL: {$label}\n");
    }
}

// 1. In-memory SQLite catalog mimicking FoodHub TiDB dishes
$pdo = new PDO('sqlite::memory:');
$pdo->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_EXCEPTION);
$pdo->exec('
    CREATE TABLE stores (id INTEGER PRIMARY KEY, name TEXT, status TEXT, is_open INTEGER, deleted_at TEXT NULL);
    CREATE TABLE menu_categories (id INTEGER PRIMARY KEY, name TEXT);
    CREATE TABLE dishes (
        id INTEGER PRIMARY KEY, store_id INTEGER, menu_category_id INTEGER,
        name TEXT, description TEXT, price REAL, image_url TEXT,
        is_available INTEGER, stock_quantity INTEGER NULL, deleted_at TEXT NULL
    );
');
$pdo->exec("
    INSERT INTO stores VALUES (1, 'Bếp Việt AnChin', 'active', 1, NULL);
    INSERT INTO stores VALUES (2, 'Trà Sữa & Cafe Phố', 'active', 1, NULL);
    INSERT INTO menu_categories VALUES (1, 'Món nướng'), (2, 'Cơm'), (3, 'Món nước'), (4, 'Đồ uống');
    INSERT INTO dishes VALUES
      (10, 1, 1, 'Sườn nướng sốt BBQ', 'Sườn heo nướng than hoa phủ sốt BBQ ngọt mặn đậm đà', 65000, 'https://res.cloudinary.com/demo/suon.jpg', 1, NULL, NULL),
      (11, 1, 2, 'Cơm tấm sườn nướng trứng ốp la', 'Cơm tấm dẻo kèm sườn heo nướng và trứng ốp la', 48000, 'https://res.cloudinary.com/demo/comtam.jpg', 1, NULL, NULL),
      (12, 1, 3, 'Phở bò tái nạm', 'Bánh phở mềm, nước dùng xương bò ninh thơm thanh', 50000, 'https://res.cloudinary.com/demo/pho.jpg', 1, NULL, NULL),
      (13, 1, 3, 'Hủ tiếu Nam Vang', 'Hủ tiếu nước dùng ngọt thanh kèm tôm thịt', 45000, 'https://res.cloudinary.com/demo/hutieu.jpg', 1, NULL, NULL),
      (14, 1, 1, 'Cánh gà nướng muối ớt cay', 'Cánh gà nướng cay nồng vị ớt hiểm', 55000, 'https://res.cloudinary.com/demo/gacay.jpg', 1, NULL, NULL),
      (15, 2, 4, 'Trà sữa trân châu đường đen', 'Trà sữa đậm vị béo kèm trân châu đường đen dẻo', 35000, 'https://res.cloudinary.com/demo/trasua.jpg', 1, NULL, NULL),
      (16, 2, 4, 'Trà đào cam sả', 'Trà trái cây thanh mát giải nhiệt với đào miếng', 32000, 'https://res.cloudinary.com/demo/tradao.jpg', 1, NULL, NULL);
");

// Test 1: Validation accepts empty message when imageUrl provided + SSRF protection
$validated = MealAdvisor::validate([
    'message' => '',
    'budget' => 100000,
    'budgetScope' => 'food',
    'imageUrl' => 'https://res.cloudinary.com/dhscw17vq/image/upload/v1/ai_food_queries/test.jpg',
]);
check($validated['message'] !== '', 'Empty caption defaults cleanly when imageUrl provided');
check(FoodVisionMatcher::isAllowedImageUrl('https://res.cloudinary.com/demo/img.jpg'), 'HTTPS Cloudinary URL allowed');
check(!FoodVisionMatcher::isAllowedImageUrl('http://localhost/secret.png'), 'Localhost SSRF blocked');
check(!FoodVisionMatcher::isAllowedImageUrl('https://127.0.0.1/a.jpg'), 'Loopback IP SSRF blocked');
check(!FoodVisionMatcher::isAllowedImageUrl('https://192.168.1.5/a.jpg'), 'Private LAN IP SSRF blocked');

// Test 2: Grilled ribs photo -> exact BBQ ribs #1, cơm sườn #2, NO milk tea
$bbqResult = FoodVisionMatcher::analyzeAndMatch(
    $pdo,
    ['delivery_fee' => 15000],
    dirname(__DIR__),
    $validated,
    15000.0,
    static fn(array $payload): array => [
        'isFood' => true,
        'confidence' => 0.96,
        'dishName' => 'Sườn nướng sốt BBQ',
        'dishFamily' => 'nuong',
        'category' => 'Món nướng',
        'mainProtein' => 'heo',
        'cookingMethod' => 'nuong',
        'isDrink' => false,
        'isBroth' => false,
        'ingredients' => ['sườn heo', 'sốt BBQ', 'xà lách'],
        'flavorProfile' => ['đậm đà', 'mặn ngọt', 'thơm khói'],
        'searchKeywords' => ['sườn nướng', 'sốt BBQ', 'cơm sườn', 'thịt nướng'],
        'similarDishes' => ['cơm tấm sườn nướng', 'ba chỉ nướng'],
        'visualSummary' => 'Đĩa sườn heo nướng phủ sốt BBQ bóng đẹp.',
    ]
);
check($bbqResult['kind'] === 'visual_match' && $bbqResult['source'] === 'vision_ai', 'BBQ photo returns visual_match');
check(count($bbqResult['recommendations']) >= 2, 'BBQ photo finds >= 2 matching dishes');
check($bbqResult['recommendations'][0]['dish']['id'] === '10', 'Top BBQ match is Sườn nướng sốt BBQ (#10)');
check(($bbqResult['recommendations'][0]['matchScore'] ?? 0) >= 85, 'Exact BBQ match score >= 85%');
check($bbqResult['recommendations'][1]['dish']['id'] === '11', 'Second BBQ match is Cơm tấm sườn nướng (#11)');
$bbqIds = array_map(static fn($r) => $r['dish']['id'], $bbqResult['recommendations']);
check(!in_array('15', $bbqIds, true) && !in_array('16', $bbqIds, true), 'Food photo never recommends beverages');

// Test 3: Bún bò Huế photo (not directly in catalog) -> Culinary Taxonomy Graph finds Phở bò & Hủ tiếu
$bunBoResult = FoodVisionMatcher::analyzeAndMatch(
    $pdo,
    ['delivery_fee' => 15000],
    dirname(__DIR__),
    array_merge($validated, ['message' => 'Tìm món nước giống ảnh này']),
    15000.0,
    static fn(array $payload): array => [
        'isFood' => true,
        'confidence' => 0.93,
        'dishName' => 'Bún bò Huế',
        'dishFamily' => 'bun_nuoc',
        'category' => 'Món nước',
        'mainProtein' => 'bo',
        'cookingMethod' => 'nuoc',
        'isDrink' => false,
        'isBroth' => true,
        'ingredients' => ['bún', 'thịt bò', 'giò heo', 'hành lá'],
        'flavorProfile' => ['đậm đà', 'nóng hổi'],
        'searchKeywords' => ['bún bò', 'phở bò', 'hủ tiếu', 'món nước'],
        'similarDishes' => ['phở bò', 'hủ tiếu'],
        'visualSummary' => 'Tô bún bò Huế nóng hổi với thịt bò và nước dùng đậm màu.',
    ]
);
check(count($bunBoResult['recommendations']) >= 2, 'Bún bò Huế finds similar broth noodles via taxonomy graph');
check($bunBoResult['recommendations'][0]['dish']['id'] === '12', 'Phở bò tái nạm (#12) ranked #1 for Bún bò Huế photo');

// Test 4: Drink photo (Trà sữa) -> ONLY matches beverages, #1 is Trà sữa trân châu
$drinkResult = FoodVisionMatcher::analyzeAndMatch(
    $pdo,
    ['delivery_fee' => 15000],
    dirname(__DIR__),
    $validated,
    15000.0,
    static fn(array $payload): array => [
        'isFood' => true,
        'confidence' => 0.95,
        'dishName' => 'Trà sữa trân châu kem cheese',
        'dishFamily' => 'tra_sua',
        'category' => 'Đồ uống',
        'mainProtein' => 'none',
        'cookingMethod' => 'pha_che',
        'isDrink' => true,
        'isBroth' => false,
        'ingredients' => ['trà sữa', 'trân châu', 'kem cheese'],
        'flavorProfile' => ['ngọt béo', 'mát lạnh'],
        'searchKeywords' => ['trà sữa', 'trân châu', 'trà đào'],
        'similarDishes' => ['trà đào cam sả', 'matcha latte'],
        'visualSummary' => 'Ly trà sữa mát lạnh có lớp trân châu dưới đáy.',
    ]
);
check($drinkResult['recommendations'][0]['dish']['id'] === '15', 'Drink photo ranks Trà sữa trân châu (#15) #1');
$drinkIds = array_map(static fn($r) => $r['dish']['id'], $drinkResult['recommendations']);
check(!in_array('10', $drinkIds, true) && !in_array('11', $drinkIds, true), 'Drink photo never suggests meat dishes');

// Test 5: Caption constraint "không cay" excludes spicy dish #14
$noSpicyResult = FoodVisionMatcher::analyzeAndMatch(
    $pdo,
    ['delivery_fee' => 15000],
    dirname(__DIR__),
    array_merge($validated, ['message' => 'Tìm món nướng giống ảnh nhưng không cay dưới 55k']),
    15000.0,
    static fn(array $payload): array => [
        'isFood' => true,
        'confidence' => 0.91,
        'dishName' => 'Gà nướng mật ong',
        'dishFamily' => 'nuong',
        'category' => 'Món nướng',
        'mainProtein' => 'ga',
        'cookingMethod' => 'nuong',
        'isDrink' => false,
        'isBroth' => false,
        'ingredients' => ['thịt gà', 'sốt nướng'],
        'flavorProfile' => ['ngọt thơm'],
        'searchKeywords' => ['gà nướng', 'sườn nướng', 'cơm tấm'],
        'similarDishes' => ['cơm tấm sườn nướng'],
        'visualSummary' => 'Đĩa gà nướng vàng óng.',
    ]
);
$noSpicyIds = array_map(static fn($r) => $r['dish']['id'], $noSpicyResult['recommendations']);
check(!in_array('14', $noSpicyIds, true), 'Caption "không cay" strictly excludes spicy dish #14');
check(!in_array('10', $noSpicyIds, true), 'Caption "dưới 55k" strictly excludes 65k dish #10');
check(in_array('11', $noSpicyIds, true), 'In-budget non-spicy grilled dish #11 is included');

// Test 6: Non-food guardrail
$nonFood = FoodVisionMatcher::analyzeAndMatch(
    $pdo,
    ['delivery_fee' => 15000],
    dirname(__DIR__),
    $validated,
    15000.0,
    static fn(array $payload): array => [
        'isFood' => false,
        'confidence' => 0.98,
        'dishName' => '',
        'visualSummary' => 'một chiếc xe máy trên đường phố',
    ]
);
check($nonFood['kind'] === 'visual_non_food', 'Non-food image returns visual_non_food kind');
check(count($nonFood['recommendations']) === 0, 'Non-food image returns zero dish recommendations');
check(str_contains($nonFood['message'], 'chưa phải món ăn'), 'Non-food image returns polite Vietnamese guidance');

echo "VISION_AI_TEST_RESULTS: pass={$pass} fail={$fail}\n";
exit($fail > 0 ? 1 : 0);

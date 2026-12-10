<?php
declare(strict_types=1);

require_once __DIR__ . '/MealAdvisor.php';
require_once __DIR__ . '/MenuKnowledge.php';

/**
 * FoodHub Multimodal Food Vision & Culinary Similarity Engine.
 *
 * Uses Groq Qwen 3.8 27B Vision (`qwen/qwen3.8-27b`) guided by Vietnamese/FoodHub
 * culinary prompt instructions to inspect customer food photos, then runs a
 * deterministic 6-axis Vietnamese culinary similarity ranker against live TiDB dishes.
 */
final class FoodVisionMatcher
{
    public const VISION_MODEL = 'qwen/qwen3.8-27b';

    /**
     * Domain Vietnamese & Asian culinary taxonomy graph.
     * Maps each food family to visual/textual keywords and closely related families
     * so AI finds genuinely similar dishes even when the exact dish name differs.
     */
    private const CULINARY_FAMILIES = [
        'pho' => [
            'keywords' => ['pho', 'pho bo', 'pho ga', 'pho tai', 'pho nam', 'pho tron', 'banh pho'],
            'related' => ['bun_nuoc', 'hu_tieu', 'mi_nuoc'],
            'isDrink' => false,
            'isBroth' => true,
        ],
        'bun_nuoc' => [
            'keywords' => ['bun bo', 'bun bo hue', 'bun rieu', 'bun cha ca', 'bun thai', 'bun moc', 'bun ca', 'bun mang', 'bun'],
            'related' => ['pho', 'hu_tieu', 'mi_nuoc', 'banh_canh'],
            'isDrink' => false,
            'isBroth' => true,
        ],
        'bun_kho' => [
            'keywords' => ['bun thit nuong', 'bun dau', 'bun dau mam tom', 'bun cha', 'bun tron', 'bun nem'],
            'related' => ['com', 'cuon', 'bun_nuoc'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'hu_tieu' => [
            'keywords' => ['hu tieu', 'hu tieu nam vang', 'hu tieu go', 'hu tieu kho', 'banh canh', 'mi quang'],
            'related' => ['pho', 'bun_nuoc', 'mi_nuoc'],
            'isDrink' => false,
            'isBroth' => true,
        ],
        'banh_canh' => [
            'keywords' => ['banh canh', 'banh canh cua', 'banh canh gio heo', 'banh canh ca loc'],
            'related' => ['hu_tieu', 'bun_nuoc', 'chao'],
            'isDrink' => false,
            'isBroth' => true,
        ],
        'mi_nuoc' => [
            'keywords' => ['mi cay', 'my cay', 'ramen', 'udon', 'mi van than', 'mi hoanh thanh', 'mi tom', 'mi nuoc'],
            'related' => ['mi_kho', 'pho', 'bun_nuoc', 'hu_tieu'],
            'isDrink' => false,
            'isBroth' => true,
        ],
        'mi_kho' => [
            'keywords' => ['mi xao', 'my xao', 'mi y', 'spaghetti', 'pasta', 'mi tron', 'mi tuong den', 'pad thai', 'nui xao'],
            'related' => ['mi_nuoc', 'com', 'an_nhanh'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'com' => [
            'keywords' => ['com', 'com tam', 'com suon', 'com ga', 'com chien', 'com rang', 'com tho', 'com nieu', 'com bo', 'com ca', 'com van phong', 'com trua', 'com binh dan'],
            'related' => ['nuong', 'ga_ran', 'bun_kho'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'chao' => [
            'keywords' => ['chao', 'chao ga', 'chao suon', 'chao long', 'chao ech', 'chao hai san', 'sup', 'sup cua'],
            'related' => ['pho', 'banh_canh'],
            'isDrink' => false,
            'isBroth' => true,
        ],
        'banh_mi' => [
            'keywords' => ['banh mi', 'banh my', 'banh mi thit', 'banh mi pate', 'banh mi op la', 'banh mi cha', 'banh mi que', 'sandwich'],
            'related' => ['an_nhanh', 'xoi'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'xoi' => [
            'keywords' => ['xoi', 'xoi man', 'xoi ga', 'xoi xeo', 'xoi thit'],
            'related' => ['com', 'banh_mi'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'nuong' => [
            'keywords' => ['suon nuong', 'thit nuong', 'bbq', 'ba chi nuong', 'bo nuong', 'ga nuong', 'hai san nuong', 'bach tuoc nuong', 'tom nuong', 'ca nuong', 'nuong', 'xien nuong'],
            'related' => ['com', 'ga_ran', 'lau', 'hai_san'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'ga_ran' => [
            'keywords' => ['ga ran', 'ga chien', 'ga sot', 'canh ga', 'dui ga', 'ga vien', 'ga cay', 'ga khong xuong', 'kfc'],
            'related' => ['an_nhanh', 'nuong', 'com'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'an_nhanh' => [
            'keywords' => ['pizza', 'burger', 'hamburger', 'khoai tay chien', 'hotdog', 'xuc xich', 'tokbokki', 'banh gao', 'kimbap', 'sushi'],
            'related' => ['ga_ran', 'banh_mi', 'mi_kho', 'an_vat'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'lau' => [
            'keywords' => ['lau', 'lau thai', 'lau bo', 'lau ga', 'lau hai san', 'lau nam', 'lau ech', 'lau nuong'],
            'related' => ['nuong', 'hai_san', 'mi_nuoc'],
            'isDrink' => false,
            'isBroth' => true,
        ],
        'hai_san' => [
            'keywords' => ['hai san', 'tom', 'cua', 'ghe', 'muc', 'bach tuoc', 'ngao', 'oc', 'so', 'ca hoi', 'ca'],
            'related' => ['nuong', 'lau', 'com'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'cuon' => [
            'keywords' => ['goi cuon', 'nem cuon', 'cha gio', 'nem ran', 'banh cuon', 'banh uot', 'banh xeo', 'banh khot', 'salad', 'goi'],
            'related' => ['bun_kho', 'an_vat'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'an_vat' => [
            'keywords' => ['banh trang', 'banh trang tron', 'banh trang nuong', 'nem chua ran', 'ca vien chien', 'xien que', 'khoai lac', 'banh bao', 'ha cao', 'dimsum', 'banh beo', 'banh bot loc'],
            'related' => ['an_nhanh', 'cuon', 'ga_ran'],
            'isDrink' => false,
            'isBroth' => false,
        ],
        'tra_sua' => [
            'keywords' => ['tra sua', 'tran chau', 'kem cheese', 'sua tuoi tran chau', 'matcha', 'matcha latte', 'oolong sua', 'hong tra sua', 'milk tea'],
            'related' => ['tra_trai_cay', 'ca_phe', 'trang_mieng'],
            'isDrink' => true,
            'isBroth' => false,
        ],
        'tra_trai_cay' => [
            'keywords' => ['tra dao', 'tra vai', 'tra tac', 'tra chanh', 'tra trai cay', 'tra sen', 'tra o long', 'tra dau', 'nuoc ep', 'sinh to', 'soda', 'da xay', 'nuoc ngot'],
            'related' => ['tra_sua', 'ca_phe', 'trang_mieng'],
            'isDrink' => true,
            'isBroth' => false,
        ],
        'ca_phe' => [
            'keywords' => ['ca phe', 'cafe', 'coffee', 'bac xiu', 'espresso', 'latte', 'cappuccino', 'americano', 'ca phe sua', 'ca phe muoi', 'ca cao'],
            'related' => ['tra_sua', 'tra_trai_cay', 'trang_mieng'],
            'isDrink' => true,
            'isBroth' => false,
        ],
        'trang_mieng' => [
            'keywords' => ['che', 'kem', 'banh ngot', 'banh kem', 'tiramisu', 'flan', 'caramen', 'sua chua', 'tau hu', 'banh su', 'croissant', 'waffle', 'donut'],
            'related' => ['tra_sua', 'tra_trai_cay', 'ca_phe'],
            'isDrink' => false,
            'isBroth' => false,
        ],
    ];

    private const PROTEIN_MAP = [
        'heo' => ['heo', 'suon', 'ba chi', 'thit quay', 'xa xiu', 'gio heo', 'chan gio', 'cha lua', 'nem', 'pate'],
        'ga' => ['ga', 'canh ga', 'dui ga', 'uc ga', 'ga xe', 'ga nuong', 'ga ran', 'ga luoc'],
        'bo' => ['bo', 'thit bo', 'bo tai', 'bo kho', 'bo vien', 'bo luc lac', 'bap bo', 'gau bo', 'bit tet', 'steak'],
        'hai_san' => ['hai san', 'tom', 'cua', 'muc', 'bach tuoc', 'ca', 'ca hoi', 'ngao', 'oc', 'so', 'cha ca'],
        'trung' => ['trung', 'op la', 'trung lon', 'trung muoi', 'trung cut'],
        'chay' => ['chay', 'dau hu', 'dau phu', 'nam', 'rau cu', 'salad'],
    ];

    private const METHOD_MAP = [
        'nuong' => ['nuong', 'bbq', 'quay', 'ap chao', 'than'],
        'chien' => ['chien', 'ran', 'xoi mo', 'gion', 'chiên', 'rán'],
        'xao' => ['xao', 'rang', 'luc lac', 'sot'],
        'nuoc' => ['nuoc', 'sup', 'ham', 'lau', 'chao', 'canh'],
        'tron' => ['tron', 'goi', 'salad', 'cuon'],
        'pha_che' => ['da xay', 'pha', 'uong', 'latte', 'ep', 'sinh to', 'tra'],
    ];

    /**
     * Full end-to-end visual food search:
     * 1. Inspect image via Qwen 3.8 27B Vision (or test transport)
     * 2. Fetch live FoodHub menu candidates within budget
     * 3. Score & rank by 6-axis culinary-visual similarity
     * 4. Reconcile strictly against live DB rows (never trusting AI prices/IDs)
     */
    public static function analyzeAndMatch(
        PDO $pdo,
        array $config,
        string $base,
        array $input,
        float $fee,
        ?callable $visionTransport = null
    ): array {
        $imageUrl = trim((string)($input['imageUrl'] ?? ''));
        if ($imageUrl === '' || !self::isAllowedImageUrl($imageUrl)) {
            throw new MealAdvisorException(422, 'Đường dẫn hình ảnh món ăn chưa hợp lệ.');
        }

        $userCaption = trim((string)($input['message'] ?? ''));
        $intent = MealAdvisor::localIntent($input);
        if (preg_match('/\b(gom|ca|kem|tinh ca|bao gom) (phi (giao( hang)?|ship)|ship)\b/', MenuKnowledge::text($userCaption))) {
            $input['budgetScope'] = 'total';
        }
        $reserve = $input['budgetScope'] === 'total' ? $fee : 0.0;
        $ceiling = max(0.0, (float)$intent['budget'] - $reserve);

        // Step 1: Analyze photo with Vision AI
        $vision = self::inspectFoodImage($imageUrl, $userCaption, $base, $visionTransport);

        // Non-food guardrail
        if (empty($vision['isFood'])) {
            $summary = trim((string)($vision['visualSummary'] ?? ''));
            $msg = 'Mình đã xem ảnh bạn gửi'
                . ($summary !== '' ? " ({$summary})" : '')
                . ', nhưng ảnh này có vẻ chưa phải món ăn hay đồ uống. '
                . 'Bạn hãy gửi ảnh món ăn/thức uống rõ nét hơn hoặc nhắn món bạn đang thèm để mình tìm trên FoodHub nhé!';
            return [
                'message' => $msg,
                'preferences' => 'Nhận diện hình ảnh (không phải món ăn)',
                'budget' => $intent['budget'],
                'budgetScope' => $input['budgetScope'],
                'deliveryFee' => $fee,
                'catalogLimited' => false,
                'recommendations' => [],
                'source' => 'vision_ai',
                'kind' => 'visual_non_food',
                'hasMore' => false,
                'visionAnalysis' => $vision,
            ];
        }

        // Step 2: Load ALL available menu items within budget (up to 250 dishes for deep similarity scan)
        $allRows = self::loadCatalogForVisualMatch($pdo, $ceiling);
        if (!$allRows) {
            return [
                'message' => "Mình nhận ra ảnh của bạn là **{$vision['dishName']}**"
                    . ($vision['visualSummary'] !== '' ? " — {$vision['visualSummary']}" : '')
                    . '. Tiếc là hiện chưa có món nào đang mở bán nằm trong mức ngân sách bạn chọn. Bạn thử nâng ngân sách hoặc bỏ giới hạn giá để mình tìm lại nhé!',
                'preferences' => $vision['dishName'],
                'budget' => $intent['budget'],
                'budgetScope' => $input['budgetScope'],
                'deliveryFee' => $fee,
                'catalogLimited' => false,
                'recommendations' => [],
                'source' => 'vision_ai',
                'kind' => 'visual_match',
                'hasMore' => false,
                'visionAnalysis' => $vision,
            ];
        }

        // Step 3: Score & rank by 6-axis culinary-visual similarity
        $ranked = self::rankSimilarDishes($allRows, $vision, $userCaption, $intent);
        $topMatches = array_slice($ranked, 0, 4);

        // Step 4: Reconcile strictly against live DB rows & attach matchScore
        $selections = array_map(
            static fn(array $m): array => ['id' => (string)$m['row']['id'], 'reason' => $m['reason']],
            $topMatches
        );
        $reconciled = MealAdvisor::reconcile($selections, $allRows, $ceiling, $fee, 4);

        $scoreById = [];
        $tierById = [];
        foreach ($topMatches as $m) {
            $id = (string)$m['row']['id'];
            $scoreById[$id] = (int)$m['matchScore'];
            $tierById[$id] = (string)$m['matchTier'];
        }
        foreach ($reconciled as &$rec) {
            $dId = (string)($rec['dish']['id'] ?? '');
            $rec['matchScore'] = $scoreById[$dId] ?? 70;
            $rec['similarityIndex'] = $scoreById[$dId] ?? 70; // Heuristic catalog similarity (NOT measured model accuracy)
            $rec['matchTier'] = $tierById[$dId] ?? 'similar';
        }
        unset($rec);

        $reply = self::composeVietnameseReply($vision, $reconciled, $userCaption);

        return [
            'message' => $reply,
            'preferences' => trim($vision['dishName'] . ($vision['category'] !== '' ? ' · ' . $vision['category'] : '')),
            'budget' => $intent['budget'],
            'budgetScope' => $input['budgetScope'],
            'deliveryFee' => $fee,
            'catalogLimited' => count($allRows) >= 250,
            'recommendations' => $reconciled,
            'source' => 'vision_ai',
            'kind' => 'visual_match',
            'hasMore' => false,
            'visionAnalysis' => $vision,
        ];
    }

    public static function isAllowedImageUrl(string $url): bool
    {
        if (strlen($url) > 1024) {
            return false;
        }
        if (str_starts_with($url, 'data:image/')) {
            return strlen($url) <= 2_500_000;
        }
        if (!preg_match('#^https://[a-z0-9.-]+/.+#i', $url)) {
            return false;
        }
        $host = strtolower((string)parse_url($url, PHP_URL_HOST));
        // Block private/loopback SSRF hosts
        if ($host === '' || $host === 'localhost' || str_ends_with($host, '.local') || preg_match('/^(127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.)/', $host)) {
            return false;
        }
        return true;
    }

    /**
     * Domain-trained Multimodal Vision Inspection using Groq Qwen 3.8 27B Vision.
     */
    public static function inspectFoodImage(
        string $imageUrl,
        string $userCaption,
        string $base,
        ?callable $visionTransport = null
    ): array {
        $systemPrompt = implode("\n", [
            'Bạn là chuyên gia AI thị giác ẩm thực Việt Nam & Châu Á được huấn luyện riêng cho ứng dụng đặt đồ ăn FoodHub.',
            'Nhiệm vụ: Quan sát thật kỹ hình ảnh khách hàng gửi (kèm ghi chú nếu có), nhận diện chính xác món ăn/đồ uống, nguyên liệu nhìn thấy, phương pháp chế biến, hương vị đặc trưng và danh sách từ khóa tìm kiếm tương đồng trong thực đơn quán ăn Việt Nam.',
            '',
            'HƯỚNG DẪN NHẬN DIỆN THỊ GIÁC ẨM THỰC:',
            '- Phân biệt rõ món nước (phở, bún bò Huế, bún riêu, hủ tiếu, bánh canh, mì cay, ramen, cháo, lẩu) vs món khô (cơm tấm sườn bì chả, cơm gà, cơm chiên, bún thịt nướng, bún đậu, bánh mì, mì xào/mì Ý, gà rán, burger, pizza, sườn nướng BBQ, gỏi cuốn, ăn vặt) vs đồ uống (trà sữa trân châu, trà đào/trái cây, cà phê sữa đá/bạc xỉu, matcha, nước ép, sinh tố) vs tráng miệng (chè, kem, bánh ngọt, flan).',
            '- Nếu là ảnh KHÔNG PHẢI đồ ăn/thức uống (người, phong cảnh, tài liệu, bài tập, xe cộ, vật dụng...), đặt "isFood": false và mô tả ngắn 1 câu ở "visualSummary".',
            '- `dishFamily` PHẢI chọn 1 trong các mã sau: pho, bun_nuoc, bun_kho, hu_tieu, banh_canh, mi_nuoc, mi_kho, com, chao, banh_mi, xoi, nuong, ga_ran, an_nhanh, lau, hai_san, cuon, an_vat, tra_sua, tra_trai_cay, ca_phe, trang_mieng, other.',
            '- `mainProtein` chọn 1 trong: heo, ga, bo, hai_san, trung, chay, none.',
            '- `cookingMethod` chọn 1 trong: nuong, chien, xao, nuoc, tron, pha_che, other.',
            '- `searchKeywords` gồm 4–8 cụm từ tiếng Việt ngắn giúp tìm món giống nhất trên FoodHub (ví dụ: ["cơm tấm", "sườn nướng", "cơm sườn", "trứng ốp la", "thịt nướng"]).',
            '- `similarDishes` gồm 3–5 món thay thế cùng gu nếu quán không có đúng món y hệt.',
            '- Đánh giá chất lượng ảnh `imageQuality`: "clear" (rõ nét), "blurry" (mờ/nhòe/thiếu sáng), hoặc "partial" (bị cắt góc/che khuất).',
            '- Nếu trong ảnh có nhiều món khác nhau trên bàn, ghi số lượng vào `dishCount` (số nguyên >= 1), liệt kê các món vào `detectedDishes`, và đặt món chính/nổi bật nhất vào `dishName`.',
            '- KHÔNG suy luận thành phần ẩn, gia vị chìm hay cam kết an toàn dị ứng chỉ từ hình ảnh.',
            '- CHỈ trả về duy nhất 1 đối tượng JSON hợp lệ bằng tiếng Việt theo đúng cấu trúc:',
            '{"isFood":boolean,"confidence":number,"imageQuality":"clear|blurry|partial","dishCount":number,"detectedDishes":[string],"dishName":string,"dishFamily":string,"category":string,"mainProtein":string,"cookingMethod":string,"isDrink":boolean,"isBroth":boolean,"ingredients":[string],"flavorProfile":[string],"searchKeywords":[string],"similarDishes":[string],"visualSummary":string}',
        ]);

        $userText = $userCaption !== '' && MealAdvisor::folded($userCaption) !== 'tim mon an tuong dong voi hinh anh nay'
            ? "Hãy phân tích ảnh món ăn này. Ghi chú thêm của khách: \"{$userCaption}\". Trả về JSON đúng chuẩn."
            : 'Hãy phân tích ảnh món ăn/đồ uống này để tìm món giống và tương đồng nhất trên FoodHub. Trả về JSON đúng chuẩn.';

        $payload = [
            'model' => self::VISION_MODEL,
            'temperature' => 0.2,
            'max_completion_tokens' => 700,
            'response_format' => ['type' => 'json_object'],
            'messages' => [
                ['role' => 'system', 'content' => $systemPrompt],
                [
                    'role' => 'user',
                    'content' => [
                        ['type' => 'text', 'text' => $userText],
                        ['type' => 'image_url', 'image_url' => ['url' => $imageUrl]],
                    ],
                ],
            ],
        ];

        if ($visionTransport !== null) {
            $decoded = $visionTransport($payload);
            return self::normalizeVisionResult(is_array($decoded) ? $decoded : []);
        }

        $settings = MealAdvisor::groqSettings($base);
        $apiKey = trim((string)($settings['api_key'] ?? ''));
        if ($apiKey === '') {
            throw new MealAdvisorException(503, 'Tính năng nhận diện ảnh món ăn đang chờ cấu hình khóa AI trên máy chủ.', 'vision_unconfigured');
        }

        $ch = curl_init('https://api.groq.com/openai/v1/chat/completions');
        curl_setopt_array($ch, [
            CURLOPT_POST => true,
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_CONNECTTIMEOUT => 5,
            CURLOPT_TIMEOUT => 20,
            CURLOPT_HTTPHEADER => [
                'Content-Type: application/json',
                'Authorization: Bearer ' . $apiKey,
            ],
            CURLOPT_POSTFIELDS => json_encode($payload, JSON_UNESCAPED_UNICODE | JSON_THROW_ON_ERROR),
        ]);
        $raw = curl_exec($ch);
        $status = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
        $errno = curl_errno($ch);
        curl_close($ch);

        if ($status !== 200 || !is_string($raw)) {
            $reason = $errno === CURLE_OPERATION_TIMEDOUT ? 'vision_timeout' : 'vision_http_' . $status;
            throw new MealAdvisorException(503, 'AI nhận diện hình ảnh đang bận, bạn thử gửi lại ảnh sau vài giây nhé.', $reason);
        }

        $outer = json_decode($raw, true);
        $content = (string)($outer['choices'][0]['message']['content'] ?? '');
        $parsed = json_decode($content, true);
        if (!is_array($parsed)) {
            // Try extracting JSON object if wrapped in markdown fences
            if (preg_match('/\{[\s\S]*\}/', $content, $m)) {
                $parsed = json_decode($m[0], true);
            }
        }
        if (!is_array($parsed)) {
            throw new MealAdvisorException(502, 'AI chưa đọc trọn vẹn hình ảnh này. Bạn thử chụp rõ món ăn hơn nhé.', 'vision_invalid_json');
        }

        return self::normalizeVisionResult($parsed);
    }

    public static function normalizeVisionResult(array $raw): array
    {
        $cleanList = static function ($v, int $max = 8): array {
            if (!is_array($v)) return [];
            $out = [];
            foreach ($v as $item) {
                $s = trim((string)$item);
                if ($s !== '' && !in_array($s, $out, true)) {
                    $out[] = mb_substr($s, 0, 80);
                    if (count($out) >= $max) break;
                }
            }
            return $out;
        };

        $family = strtolower(trim((string)($raw['dishFamily'] ?? 'other')));
        if (!isset(self::CULINARY_FAMILIES[$family]) && $family !== 'other') {
            $family = self::inferFamilyFromText(
                (string)($raw['dishName'] ?? '') . ' ' . (string)($raw['category'] ?? '')
            );
        }
        $dishName = trim((string)($raw['dishName'] ?? ''));
        if ($family === 'other' && $dishName !== '') {
            $family = self::inferFamilyFromText($dishName . ' ' . (string)($raw['category'] ?? ''));
        }

        $confidence = is_numeric($raw['confidence'] ?? null) ? (float)$raw['confidence'] : 0.85;
        $confidence = max(0.0, min(1.0, $confidence));
        $imageQuality = strtolower(trim((string)($raw['imageQuality'] ?? 'clear')));
        if (!in_array($imageQuality, ['clear', 'blurry', 'partial'], true)) {
            $imageQuality = $confidence < 0.55 ? 'blurry' : 'clear';
        }
        $detectedDishes = $cleanList($raw['detectedDishes'] ?? [], 6);
        $dishCount = max(1, (int)($raw['dishCount'] ?? max(1, count($detectedDishes))));
        if ($dishCount > 1 && !$detectedDishes && $dishName !== '') {
            $detectedDishes = [$dishName];
        }
        $confidenceLevel = ($imageQuality === 'blurry' || $confidence < 0.55)
            ? 'low'
            : ($confidence >= 0.80 ? 'high' : 'medium');

        $famMeta = self::CULINARY_FAMILIES[$family] ?? null;
        $isDrink = isset($raw['isDrink']) ? (bool)$raw['isDrink'] : (bool)($famMeta['isDrink'] ?? false);
        $isBroth = isset($raw['isBroth']) ? (bool)$raw['isBroth'] : (bool)($famMeta['isBroth'] ?? false);

        return [
            'isFood' => (bool)($raw['isFood'] ?? ($dishName !== '')),
            'confidence' => round($confidence, 2),
            'detectionConfidence' => round($confidence, 2),
            'confidenceLevel' => $confidenceLevel,
            'imageQuality' => $imageQuality,
            'dishCount' => $dishCount,
            'detectedDishes' => $detectedDishes,
            'dishName' => mb_substr($dishName !== '' ? $dishName : 'Món ăn trong ảnh', 0, 120),
            'dishFamily' => $family,
            'category' => mb_substr(trim((string)($raw['category'] ?? '')), 0, 60),
            'mainProtein' => strtolower(trim((string)($raw['mainProtein'] ?? 'none'))),
            'cookingMethod' => strtolower(trim((string)($raw['cookingMethod'] ?? 'other'))),
            'isDrink' => $isDrink,
            'isBroth' => $isBroth,
            'ingredients' => $cleanList($raw['ingredients'] ?? [], 8),
            'flavorProfile' => $cleanList($raw['flavorProfile'] ?? [], 5),
            'searchKeywords' => $cleanList($raw['searchKeywords'] ?? [], 10),
            'similarDishes' => $cleanList($raw['similarDishes'] ?? [], 6),
            'visualSummary' => mb_substr(trim((string)($raw['visualSummary'] ?? '')), 0, 260),
            'safetyDisclaimer' => 'AI chỉ quan sát bên ngoài ảnh, không thể kiểm chứng thành phần ẩn hoặc chất gây dị ứng — vui lòng xác nhận với quán trước khi đặt.',
        ];
    }

    public static function inferFamilyFromText(string $text): string
    {
        $folded = MealAdvisor::folded($text);
        if ($folded === '') return 'other';
        $bestFam = 'other';
        $bestScore = 0;
        foreach (self::CULINARY_FAMILIES as $fam => $meta) {
            $score = 0;
            foreach ($meta['keywords'] as $kw) {
                if (preg_match('/\b' . preg_quote($kw, '/') . '\b/u', $folded)) {
                    $score += strlen($kw) >= 6 ? 4 : 2;
                }
            }
            if ($score > $bestScore) {
                $bestScore = $score;
                $bestFam = $fam;
            }
        }
        return $bestFam;
    }

    private static function loadCatalogForVisualMatch(PDO $pdo, float $ceiling): array
    {
        $stmt = $pdo->prepare(
            "SELECT d.id, d.store_id, d.name, d.description, d.price, d.image_url,
                    COALESCE(mc.name, '') AS category, s.name AS restaurant_name
             FROM dishes d
             JOIN stores s ON s.id = d.store_id
             LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id
             WHERE d.deleted_at IS NULL
               AND d.is_available = 1
               AND (d.stock_quantity IS NULL OR d.stock_quantity > 0)
               AND s.deleted_at IS NULL
               AND s.status = 'active'
               AND s.is_open = 1
               AND d.price <= ?
             ORDER BY d.id ASC
             LIMIT 250"
        );
        $stmt->execute([$ceiling]);
        return $stmt->fetchAll(PDO::FETCH_ASSOC);
    }

    /**
     * 6-Axis Culinary-Visual Similarity Ranker.
     * Returns sorted list of `['row' => ..., 'rawScore' => ..., 'matchScore' => 55..99, 'matchTier' => 'exact'|'similar'|'fallback', 'reason' => ...]`.
     */
    public static function rankSimilarDishes(
        array $rows,
        array $vision,
        string $userCaption = '',
        ?array $intent = null
    ): array {
        $captionFolded = MealAdvisor::folded($userCaption);
        $wantNoSpicy = (bool)preg_match('/\b(khong cay|khong ot|it cay)\b/u', $captionFolded);
        $wantVeg = (bool)preg_match('/\b(chay|thuan chay)\b/u', $captionFolded);
        $wantCheap = (bool)($intent['cheap'] ?? false);

        $visionNameFolded = MealAdvisor::folded((string)$vision['dishName']);
        $visionNameTokens = self::significantTokens($visionNameFolded);
        $visionKeywords = array_values(array_unique(array_filter(array_map(
            static fn($k) => MealAdvisor::folded((string)$k),
            array_merge([$vision['dishName'], $vision['category']], $vision['searchKeywords'], $vision['similarDishes'])
        ))));
        $visionIngredients = array_map(static fn($i) => MealAdvisor::folded((string)$i), $vision['ingredients']);
        $visionFamily = (string)($vision['dishFamily'] ?? 'other');
        $relatedFamilies = self::CULINARY_FAMILIES[$visionFamily]['related'] ?? [];
        $visionIsDrink = (bool)($vision['isDrink'] ?? false);
        $visionIsBroth = (bool)($vision['isBroth'] ?? false);
        $visionProtein = (string)($vision['mainProtein'] ?? 'none');
        $visionMethod = (string)($vision['cookingMethod'] ?? 'other');

        $scored = [];
        foreach ($rows as $row) {
            $nameFolded = MealAdvisor::folded((string)($row['name'] ?? ''));
            $catFolded = MealAdvisor::folded((string)($row['category'] ?? ''));
            $descFolded = MealAdvisor::folded((string)($row['description'] ?? ''));
            $fullText = trim($nameFolded . ' ' . $catFolded . ' ' . $descFolded);

            // Hard caption constraints
            if ($wantNoSpicy && preg_match('/\b(cay|ot|sate|sa te)\b/u', $fullText) && !preg_match('/\bkhong cay\b/u', $fullText)) {
                continue;
            }
            if ($wantVeg && !preg_match('/\b(chay|rau|dau hu|dau phu|nam|salad|trai cay)\b/u', $fullText)) {
                continue;
            }

            $dishFamily = self::inferFamilyFromText($nameFolded . ' ' . $catFolded);
            $dishIsDrink = (bool)(self::CULINARY_FAMILIES[$dishFamily]['isDrink'] ?? false)
                || (bool)preg_match('/\b(tra sua|tra dao|tra vai|tra tac|ca phe|cafe|nuoc ep|sinh to|soda|nuoc ngot|matcha|latte|do uong|thuc uong)\b/u', $nameFolded . ' ' . $catFolded);

            // Strong cross-modality guardrail: drink photo shouldn't match meat rice dish, and vice versa
            if ($visionIsDrink !== $dishIsDrink) {
                continue;
            }

            $score = 0.0;
            $reasons = [];

            // Axis 1: Direct dish name & search keyword overlap (max 42 pts)
            $kwScore = 0.0;
            $matchedKw = [];
            if ($visionNameFolded !== '' && (str_contains($nameFolded, $visionNameFolded) || str_contains($visionNameFolded, $nameFolded))) {
                $kwScore += 34.0;
                $matchedKw[] = (string)$vision['dishName'];
            }
            $tokenHits = 0;
            foreach ($visionNameTokens as $tok) {
                if (preg_match('/\b' . preg_quote($tok, '/') . '\b/u', $nameFolded)) {
                    $tokenHits++;
                }
            }
            if ($visionNameTokens) {
                $ratio = $tokenHits / count($visionNameTokens);
                $kwScore = max($kwScore, round($ratio * 34.0, 1));
            }
            foreach ($visionKeywords as $kw) {
                if (strlen($kw) < 3) continue;
                if (str_contains($nameFolded, $kw)) {
                    $kwScore += 10.0;
                    $matchedKw[] = $kw;
                } elseif (str_contains($catFolded . ' ' . $descFolded, $kw)) {
                    $kwScore += 4.5;
                }
            }
            $kwScore = min(42.0, $kwScore);
            $score += $kwScore;

            // Axis 2: Culinary Family Taxonomy Graph (max 24 pts)
            $famScore = 0.0;
            if ($visionFamily !== 'other' && $dishFamily === $visionFamily) {
                $famScore = 24.0;
                $reasons[] = 'cùng nhóm món ' . ($vision['category'] !== '' ? mb_strtolower($vision['category']) : 'tương đồng');
            } elseif ($visionFamily !== 'other' && in_array($dishFamily, $relatedFamilies, true)) {
                $famScore = 14.0;
                $reasons[] = 'phong cách ẩm thực tương đồng gần';
            }
            $score += $famScore;

            // Axis 3: Main Protein & Visible Ingredients Match (max 16 pts)
            $ingScore = 0.0;
            $matchedIngredients = [];
            if ($visionProtein !== 'none' && isset(self::PROTEIN_MAP[$visionProtein])) {
                foreach (self::PROTEIN_MAP[$visionProtein] as $pKw) {
                    if (preg_match('/\b' . preg_quote($pKw, '/') . '\b/u', $fullText)) {
                        $ingScore += 10.0;
                        $matchedIngredients[] = $pKw;
                        break;
                    }
                }
            }
            foreach ($visionIngredients as $ing) {
                if (strlen($ing) < 3) continue;
                if (str_contains($fullText, $ing)) {
                    $ingScore += 4.0;
                    $matchedIngredients[] = $ing;
                } else {
                    foreach (self::significantTokens($ing) as $it) {
                        if (strlen($it) >= 3 && preg_match('/\b' . preg_quote($it, '/') . '\b/u', $nameFolded)) {
                            $ingScore += 2.5;
                            $matchedIngredients[] = $it;
                            break;
                        }
                    }
                }
            }
            $ingScore = min(16.0, $ingScore);
            $score += $ingScore;
            if ($matchedIngredients) {
                $reasons[] = 'chung nguyên liệu nổi bật (' . implode(', ', array_slice(array_unique($matchedIngredients), 0, 2)) . ')';
            }

            // Axis 4: Cooking Method & Broth/Dry consistency (max 12 pts)
            $methodScore = 0.0;
            if ($visionMethod !== 'other' && isset(self::METHOD_MAP[$visionMethod])) {
                foreach (self::METHOD_MAP[$visionMethod] as $mKw) {
                    if (preg_match('/\b' . preg_quote($mKw, '/') . '\b/u', $fullText)) {
                        $methodScore += 8.0;
                        $reasons[] = 'cùng kiểu chế biến ' . self::vietnameseMethodLabel($visionMethod);
                        break;
                    }
                }
            }
            $dishIsBroth = (bool)(self::CULINARY_FAMILIES[$dishFamily]['isBroth'] ?? false);
            if (!$visionIsDrink && $visionIsBroth === $dishIsBroth && $dishFamily !== 'other') {
                $methodScore += 4.0;
            }
            $score += min(12.0, $methodScore);

            // Axis 5: Price / Budget friendliness tie-breaker (max 6 pts)
            if ($wantCheap) {
                $price = (float)($row['price'] ?? 0);
                if ($price > 0 && $price <= 45000) {
                    $score += 6.0;
                } elseif ($price <= 65000) {
                    $score += 3.0;
                }
            }

            // Filter out completely unrelated dishes (minimum culinary similarity threshold)
            if ($score < 12.0) {
                continue;
            }

            $matchPct = (int)max(58, min(99, round(48 + ($score * 0.54))));
            $tier = $matchPct >= 82 ? 'exact' : ($matchPct >= 68 ? 'similar' : 'fallback');

            $reasonText = self::buildDishReason($tier, $matchPct, $reasons, (string)$vision['dishName']);

            $scored[] = [
                'row' => $row,
                'rawScore' => $score,
                'matchScore' => $matchPct,
                'matchTier' => $tier,
                'reason' => $reasonText,
            ];
        }

        usort($scored, static function (array $a, array $b) use ($wantCheap): int {
            $cmp = $b['rawScore'] <=> $a['rawScore'];
            if ($cmp !== 0) return $cmp;
            if ($wantCheap) {
                return (float)$a['row']['price'] <=> (float)$b['row']['price'];
            }
            return (int)$a['row']['id'] <=> (int)$b['row']['id'];
        });

        return $scored;
    }

    private static function significantTokens(string $folded): array
    {
        $stop = [
            'mon', 'an', 'do', 'uong', 'nuoc', 'co', 'va', 'voi', 'kem', 'sot',
            'dia', 'to', 'bat', 'phan', 'ly', 'coc', 'trong', 'anh', 'cua', 'mot',
        ];
        $parts = preg_split('/[^a-z0-9]+/u', $folded, -1, PREG_SPLIT_NO_EMPTY) ?: [];
        $out = [];
        foreach ($parts as $p) {
            if (strlen($p) >= 2 && !in_array($p, $stop, true)) {
                $out[] = $p;
            }
        }
        return array_values(array_unique($out));
    }

    private static function vietnameseMethodLabel(string $method): string
    {
        return match ($method) {
            'nuong' => 'nướng thơm',
            'chien' => 'chiên/rán giòn',
            'xao' => 'xào/sốt đậm đà',
            'nuoc' => 'món nước nóng hổi',
            'tron' => 'trộn/cuốn thanh mát',
            'pha_che' => 'pha chế giải khát',
            default => 'tương đồng',
        };
    }

    private static function buildDishReason(string $tier, int $matchPct, array $reasons, string $detectedName): string
    {
        $prefix = $tier === 'exact'
            ? "Mức tương đồng thực đơn cao ({$matchPct}/100)"
            : "Tương đồng thực đơn ({$matchPct}/100)";
        if ($reasons) {
            return $prefix . ' · ' . ucfirst(implode(', ', array_slice(array_unique($reasons), 0, 2))) . '.';
        }
        return "{$prefix} với món {$detectedName} trong ảnh bạn gửi.";
    }

    private static function composeVietnameseReply(array $vision, array $recommendations, string $userCaption): string
    {
        $name = (string)$vision['dishName'];
        $summary = trim((string)$vision['visualSummary']);
        $flavors = $vision['flavorProfile'] ?? [];
        $flavorNote = $flavors ? ' (gợi ý hương vị bề ngoài: ' . implode(', ', array_slice($flavors, 0, 3)) . ')' : '';
        $quality = (string)($vision['imageQuality'] ?? 'clear');
        $confLevel = (string)($vision['confidenceLevel'] ?? 'high');
        $dishCount = (int)($vision['dishCount'] ?? 1);
        $detectedList = is_array($vision['detectedDishes'] ?? null) ? $vision['detectedDishes'] : [];
        $allergyNote = 'Lưu ý: AI chỉ nhận diện bề ngoài từ ảnh, không thể kiểm chứng thành phần ẩn hay dị ứng — nếu cần tránh nguyên liệu, mình hãy xác nhận với quán trước khi đặt nhé.';

        $prefixParts = [];
        if ($quality === 'blurry' || $confLevel === 'low') {
            $prefixParts[] = "Ảnh hơi mờ hoặc thiếu sáng nên mình chưa chắc chắn 100% — tạm đoán gần giống {$name}. Bạn có thể chụp rõ nét hơn hoặc nhắn tên món để mình tìm chuẩn hơn nhé.";
        } elseif ($dishCount > 1) {
            $listStr = $detectedList ? (' (' . implode(', ', array_slice($detectedList, 0, 4)) . ')') : '';
            $prefixParts[] = "Mình thấy trong ảnh có nhiều món ({$dishCount} món){$listStr}. Tạm thời mình đang đối chiếu theo món nổi bật nhất là {$name} — nếu bạn muốn tìm món nào khác trong bàn ăn, cứ nhắn tên món đó nhé!";
        } else {
            $prefixParts[] = "Mình nhận diện món trong ảnh gần giống {$name}{$flavorNote}.";
        }

        if (!$recommendations) {
            $body = implode(' ', $prefixParts)
                . ($summary !== '' ? ' ' . $summary : '')
                . ' Hiện thực đơn đang mở bán chưa có món tương đồng sát (hoặc vượt ngân sách bạn chọn). Bạn thử nới ngân sách hoặc nhắn thêm món muốn đổi sang nhé!'
                . "\n" . $allergyNote;
            return $body;
        }

        $count = count($recommendations);
        $lead = implode(' ', $prefixParts)
            . " Mình gợi ý {$count} món tương đồng đang mở bán trên FoodHub (điểm tương đồng thực đơn chỉ mang tính tham khảo từ tên/mô tả món):";
        if ($summary !== '' && $quality !== 'blurry') {
            $lead .= "\n" . $summary;
        }
        $lead .= "\n" . $allergyNote;
        return $lead;
    }
}

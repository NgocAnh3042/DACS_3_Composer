<?php
declare(strict_types=1);

/**
 * Phase 3: Dynamic Few-Shot Retriever with Versioned Disk Index & Feature Flag.
 *
 * Guarantees:
 * - Reads ONLY the vetted development split (`backenddd/ai/datasets/dev_fewshot_pool.jsonl`).
 *   NEVER reads validation (`val_split.jsonl`), held-out test (`heldout_test_split.jsonl`),
 *   or unvetted runtime user feedback.
 * - Builds and caches a lightweight token index keyed by dataset file fingerprint so
 *   requests NEVER re-parse the JSONL file repeatedly.
 * - Selects 2–4 high-relevance examples matching role + topic + query tokens under a strict
 *   character/turn budget; returns empty when no example passes minimum relevance threshold.
 * - Instant rollback via `FOODHUB_AI_DYNAMIC_FEWSHOT=0` or `$config['ai_features']['dynamic_fewshot'] = false`.
 */
final class DynamicFewShotRetriever
{
    public const DEFAULT_MAX_EXAMPLES = 3;
    public const DEFAULT_MAX_CHARS = 1350;
    public const MIN_RELEVANCE_SCORE = 4.0;

    private const STOPWORDS = [
        'la', 'va', 'cua', 'cho', 'minh', 'toi', 'tui', 'em', 'anh', 'chi', 'ban', 'shop',
        'oi', 'nha', 'nhe', 'voi', 'di', 'luon', 'a', 'co', 'khong', 'duoc', 'bi', 'dang',
        'gi', 'nao', 'sao', 'the', 'vay', 'nay', 'do', 'kia', 'mot', 'cai', 'nhung', 'cac',
        'trong', 'khi', 'neu', 'thi', 'ma', 'hay', 'de', 'tu', 'den', 've', 'ra', 'vao',
    ];

    /** @var array<string, array>|null */
    private static ?array $memoryIndex = null;
    private static ?string $memoryKey = null;

    public static function isEnabled(?array $config = null): bool
    {
        if (is_array($config) && array_key_exists('ai_features', $config) && is_array($config['ai_features'])) {
            if (array_key_exists('dynamic_fewshot', $config['ai_features'])) {
                return (bool)$config['ai_features']['dynamic_fewshot'];
            }
        }
        $env = getenv('FOODHUB_AI_DYNAMIC_FEWSHOT');
        if ($env !== false && $env !== '') {
            return !in_array(strtolower(trim((string)$env)), ['0', 'false', 'off', 'no'], true);
        }
        return true;
    }

    public static function defaultPoolPath(): string
    {
        return __DIR__ . '/datasets/dev_fewshot_pool.jsonl';
    }

    /**
     * Retrieve up to $maxExamples relevant examples for a runtime turn.
     *
     * @return array<int, array{id: string, topic: string, role: string, score: float, turns: array}>
     */
    public static function retrieve(
        string $message,
        string $role = 'customer',
        ?string $topicHint = null,
        int $maxExamples = self::DEFAULT_MAX_EXAMPLES,
        int $maxChars = self::DEFAULT_MAX_CHARS,
        ?string $poolPath = null,
        ?string $cacheFile = null
    ): array {
        $path = $poolPath ?? self::defaultPoolPath();
        $index = self::loadOrBuildIndex($path, $cacheFile);
        if (!$index) {
            return [];
        }

        $normRole = in_array($role, ['customer', 'seller', 'driver', 'admin'], true) ? $role : 'customer';
        $queryTokens = self::tokenize($message);
        $queryBigrams = self::bigrams($queryTokens);
        $mappedTopic = self::mapIntentToTopic($topicHint);

        $scored = [];
        foreach ($index as $entry) {
            // Strict role alignment (admin can view customer/operations examples if no admin-only example exists)
            if ($entry['role'] !== $normRole) {
                if (!($normRole === 'admin' && in_array($entry['topic'], ['operations', 'incident', 'payment_refund'], true))) {
                    continue;
                }
            }

            $score = 0.0;
            if ($mappedTopic !== null && $entry['topic'] === $mappedTopic) {
                $score += 3.5;
            }

            $overlap = 0;
            foreach ($queryTokens as $tk) {
                if (isset($entry['tokenSet'][$tk])) {
                    $score += strlen($tk) >= 5 ? 1.8 : 1.2;
                    $overlap++;
                }
            }
            foreach ($queryBigrams as $bg) {
                if (isset($entry['bigramSet'][$bg])) {
                    $score += 2.6;
                }
            }

            // Require at least 1 lexical hit unless exact topic + multi-turn reference
            if ($overlap === 0 && $score < self::MIN_RELEVANCE_SCORE) {
                continue;
            }
            if ($score < self::MIN_RELEVANCE_SCORE) {
                continue;
            }

            // Slight preference for examples without simulated literal prices/IDs when equally relevant
            if (empty($entry['hasSimulatedData'])) {
                $score += 0.4;
            }

            $scored[] = [
                'id' => $entry['id'],
                'topic' => $entry['topic'],
                'role' => $entry['role'],
                'score' => round($score, 2),
                'turns' => $entry['turns'],
                'hasSimulatedData' => !empty($entry['hasSimulatedData']),
            ];
        }

        if (!$scored) {
            return [];
        }

        usort($scored, static function (array $a, array $b): int {
            $cmp = $b['score'] <=> $a['score'];
            return $cmp !== 0 ? $cmp : strcmp($a['id'], $b['id']);
        });

        $selected = [];
        $usedChars = 0;
        $seenTopics = [];
        foreach ($scored as $cand) {
            if (count($selected) >= $maxExamples) {
                break;
            }
            $rendered = self::formatSingleExample($cand);
            $len = mb_strlen($rendered, 'UTF-8');
            if ($usedChars + $len > $maxChars && count($selected) > 0) {
                continue;
            }
            if ($usedChars + $len > $maxChars) {
                break;
            }
            $selected[] = $cand;
            $usedChars += $len;
            $seenTopics[$cand['topic']] = true;
        }

        return $selected;
    }

    /** Format selected dynamic few-shot examples into a bounded, safe prompt block. */
    public static function formatPromptBlock(array $examples): string
    {
        if (!$examples) {
            return '';
        }
        $lines = [
            'VÍ DỤ THAM KHẢO CÁCH XỬ LÝ & PHONG CÁCH (CHỈ minh họa cách diễn đạt tự nhiên — TUYỆT ĐỐI KHÔNG dùng giá tiền, mã đơn, voucher hay tên quán trong ví dụ làm dữ liệu thật của lượt hiện tại):',
        ];
        foreach ($examples as $i => $ex) {
            $lines[] = 'Ví dụ ' . ($i + 1) . ' [' . $ex['topic'] . ']: ' . self::formatSingleExample($ex);
        }
        return implode("\n", $lines);
    }

    private static function formatSingleExample(array $ex): string
    {
        $parts = [];
        foreach (array_slice($ex['turns'], 0, 2) as $pair) {
            $u = mb_substr(trim((string)($pair['u'] ?? '')), 0, 140, 'UTF-8');
            $a = mb_substr(trim((string)($pair['a'] ?? '')), 0, 220, 'UTF-8');
            if ($u !== '' && $a !== '') {
                $parts[] = "Khách: \"{$u}\" -> AI: \"{$a}\"";
            }
        }
        return implode(' | ', $parts);
    }

    /** Load cached token index keyed by pool file fingerprint (mtime + size). */
    public static function loadOrBuildIndex(string $poolPath, ?string $cacheFile = null): array
    {
        if (!is_file($poolPath)) {
            return [];
        }
        $stat = @stat($poolPath);
        $versionKey = $poolPath . ':' . ($stat['mtime'] ?? 0) . ':' . ($stat['size'] ?? 0);
        if (self::$memoryIndex !== null && self::$memoryKey === $versionKey) {
            return self::$memoryIndex;
        }

        $resolvedCache = $cacheFile;
        if ($resolvedCache === null) {
            $hash = substr(sha1($versionKey), 0, 16);
            $resolvedCache = function_exists('foodhubCacheFile')
                ? foodhubCacheFile("fewshot-index-{$hash}.json")
                : (rtrim(sys_get_temp_dir(), '/\\') . DIRECTORY_SEPARATOR . "foodhub-fewshot-index-{$hash}.json");
        }

        if (is_file($resolvedCache)) {
            $cachedRaw = @file_get_contents($resolvedCache);
            $cached = is_string($cachedRaw) ? json_decode($cachedRaw, true) : null;
            if (is_array($cached) && ($cached['versionKey'] ?? '') === $versionKey && is_array($cached['entries'] ?? null)) {
                self::$memoryIndex = $cached['entries'];
                self::$memoryKey = $versionKey;
                return $cached['entries'];
            }
        }

        $lines = @file($poolPath, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES);
        if (!is_array($lines)) {
            return [];
        }

        $entries = [];
        foreach ($lines as $line) {
            $row = json_decode($line, true);
            if (!is_array($row) || empty($row['eligibleForFewShot']) || !is_array($row['messages'] ?? null)) {
                continue;
            }
            $pairs = [];
            $curU = null;
            $allUserText = '';
            foreach ($row['messages'] as $m) {
                $r = (string)($m['role'] ?? '');
                $c = trim((string)($m['content'] ?? ''));
                if ($r === 'user') {
                    $curU = $c;
                    $allUserText .= ' ' . $c;
                } elseif ($r === 'assistant' && $curU !== null) {
                    $pairs[] = ['u' => $curU, 'a' => $c];
                    $curU = null;
                }
            }
            if (!$pairs) {
                continue;
            }
            $tokens = self::tokenize($allUserText);
            $bigrams = self::bigrams($tokens);
            $entries[] = [
                'id' => (string)($row['id'] ?? ''),
                'role' => (string)($row['role'] ?? 'customer'),
                'topic' => (string)($row['topic'] ?? 'general_faq'),
                'hasSimulatedData' => !empty($row['hasSimulatedData']),
                'tokenSet' => array_fill_keys($tokens, true),
                'bigramSet' => array_fill_keys($bigrams, true),
                'turns' => array_slice($pairs, 0, 2),
            ];
        }

        self::$memoryIndex = $entries;
        self::$memoryKey = $versionKey;

        // Atomic write cache index
        $tmp = $resolvedCache . '.tmp-' . bin2hex(random_bytes(4));
        try {
            $encoded = json_encode(['versionKey' => $versionKey, 'entries' => $entries], JSON_UNESCAPED_UNICODE);
            if (is_string($encoded) && @file_put_contents($tmp, $encoded, LOCK_EX) !== false) {
                @chmod($tmp, 0600);
                @rename($tmp, $resolvedCache);
            }
        } finally {
            if (is_file($tmp)) {
                @unlink($tmp);
            }
        }

        return $entries;
    }

    private static function tokenize(string $text): array
    {
        $expanded = class_exists('FoodHubKnowledgeBase')
            ? FoodHubKnowledgeBase::expandVietnamese($text)
            : MealAdvisor::folded($text);
        $parts = preg_split('/[^a-z0-9]+/u', $expanded, -1, PREG_SPLIT_NO_EMPTY) ?: [];
        $out = [];
        foreach ($parts as $p) {
            if (strlen($p) >= 2 && !in_array($p, self::STOPWORDS, true)) {
                $out[] = $p;
            }
        }
        return array_values(array_unique($out));
    }

    private static function bigrams(array $tokens): array
    {
        $out = [];
        $n = count($tokens);
        for ($i = 0; $i < $n - 1; $i++) {
            $out[] = $tokens[$i] . '_' . $tokens[$i + 1];
        }
        return array_values(array_unique($out));
    }

    private static function mapIntentToTopic(?string $intent): ?string
    {
        if ($intent === null || $intent === '') return null;
        return match (strtolower($intent)) {
            'order', 'order_tracking', 'track_order' => 'order_tracking',
            'incident', 'submit', 'complaint' => 'incident',
            'cancel', 'confirmcancel' => 'cancel',
            'pay', 'refund', 'payment', 'payment_refund' => 'payment_refund',
            'voucher' => 'voucher',
            'fee' => 'fee',
            'allergy' => 'allergy',
            'out_of_scope' => 'out_of_scope',
            'identity' => 'identity',
            'report', 'role', 'operations' => 'operations',
            'ordering', 'ordering_quote' => 'ordering',
            'meal', 'meal_advice', 'suggest', 'compare', 'detail' => 'meal_advice',
            default => null,
        };
    }
}

<?php
declare(strict_types=1);

/**
 * FoodHub AI Dataset Auditor & Split Generator (Phase 2).
 *
 * Audits `docs/AI_TRAINING_DATASET.jsonl` for structural integrity, duplicates/near-duplicates,
 * policy violations, simulated hardcoded order/price leakage, and missing context.
 * Optionally builds clean, leak-free group splits into `backenddd/ai/datasets/`
 * (development few-shot pool, validation set, held-out test set).
 */

$base = dirname(__DIR__);
$repoRoot = dirname($base);
$datasetPath = $repoRoot . '/docs/AI_TRAINING_DATASET.jsonl';

if (!is_file($datasetPath)) {
    fwrite(STDERR, "Dataset not found: {$datasetPath}\n");
    exit(1);
}

$lines = file($datasetPath, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES);
if (!is_array($lines)) {
    fwrite(STDERR, "Failed reading dataset.\n");
    exit(1);
}

function foldVi(string $text): string {
    $text = mb_strtolower($text, 'UTF-8');
    $from = ['àáạảãâầấậẩẫăằắặẳẵ', 'èéẹẻẽêềếệểễ', 'ìíịỉĩ', 'òóọỏõôồốộổỗơờớợởỡ', 'ùúụủũưừứựửữ', 'ỳýỵỷỹ', 'đ'];
    $to = ['a', 'e', 'i', 'o', 'u', 'y', 'd'];
    foreach ($from as $i => $grp) {
        foreach (preg_split('//u', $grp, -1, PREG_SPLIT_NO_EMPTY) as $ch) {
            $text = str_replace($ch, $to[$i], $text);
        }
    }
    return trim((string)preg_replace('/\s+/u', ' ', $text));
}

function detectRoleFromSystem(string $sys): string {
    $f = foldVi($sys);
    if (str_contains($f, 'tai xe') || str_contains($f, 'shipper') || str_contains($f, 'vai tro driver')) return 'driver';
    if (str_contains($f, 'nha hang') || str_contains($f, 'chu quan') || str_contains($f, 'vai tro seller')) return 'seller';
    if (str_contains($f, 'quan tri') || str_contains($f, 'admin')) return 'admin';
    return 'customer';
}

function detectTopic(string $userText, string $asstText): string {
    $f = foldVi($userText . ' ' . $asstText);
    if (preg_match('/ngoai pham vi cho phep/u', $f)) return 'out_of_scope';
    if (preg_match('/\b(dat lai|don nhap|bao gia|xac nhan dat|hen gio giao|upsell|voucher.*mo khoa|them mon kem)\b/u', $f)) return 'ordering';
    if (preg_match('/\b(huy don|xac nhan huy)\b/u', $f)) return 'cancel';
    if (preg_match('/\b(hoan tien|tru tien 2 lan|payos|vietqr|momo|zalopay|thanh toan)\b/u', $f)) return 'payment_refund';
    if (preg_match('/\b(giao sai|thieu mon|bi do|nguoi|oi thiu|phieu ho tro|khieu nai|su co)\b/u', $f)) return 'incident';
    if (preg_match('/\b(don #|shipper|tai xe|giao toi dau|bao lau nua|giao cham)\b/u', $f)) return 'order_tracking';
    if (preg_match('/\b(voucher|ma giam|freeship|khuyen mai)\b/u', $f)) return 'voucher';
    if (preg_match('/\b(goi y|tu van|an gi|com|pho|bun|mi|tra sua|ca phe|combo|mon chay|khong cay)\b/u', $f)) return 'meal_advice';
    if (preg_match('/\b(di ung|thanh phan|tiep xuc cheo)\b/u', $f)) return 'allergy';
    if (preg_match('/\b(ban la ai|nguoi that|tro ly ao)\b/u', $f)) return 'identity';
    if (preg_match('/\b(phi ship|phi giao|km)\b/u', $f)) return 'fee';
    if (preg_match('/\b(doanh thu|bao cao|thu nhap|cod|quan ly mon|mo quan)\b/u', $f)) return 'operations';
    return 'general_faq';
}

$stats = [
    'totalLines' => count($lines),
    'invalidJson' => 0,
    'invalidRoleOrder' => 0,
    'singleTurn' => 0,
    'multiTurn' => 0,
    'turnHistogram' => [],
    'exactDuplicates' => 0,
    'duplicateUserPrompts' => 0,
    'nearDuplicateUserPrompts' => 0,
    'policyFakeHuman' => 0,
    'policyUnverifiedActionClaim' => 0,
    'policyPromptLeak' => 0,
    'simulatedHardcodedOrder' => 0,
    'simulatedHardcodedPrice' => 0,
    'missingContextSingleTurn' => 0,
    'cleanFewShotEligible' => 0,
    'byRole' => [],
    'byTopic' => [],
    'sampleFlaggedLines' => [],
];

$seenExact = [];
$seenUser = [];
$seenNormShort = [];
$records = [];

foreach ($lines as $idx => $line) {
    $lineNo = $idx + 1;
    $d = json_decode($line, true);
    if (!is_array($d) || !isset($d['messages']) || !is_array($d['messages'])) {
        $stats['invalidJson']++;
        continue;
    }
    $msgs = $d['messages'];
    $u = 0; $a = 0; $prev = '';
    $userTexts = []; $asstTexts = []; $sysText = '';
    $badOrder = false;
    foreach ($msgs as $m) {
        if (!is_array($m) || !isset($m['role'], $m['content']) || !is_string($m['content'])) {
            $badOrder = true;
            continue;
        }
        $r = (string)$m['role'];
        $c = trim($m['content']);
        if (!in_array($r, ['system', 'user', 'assistant'], true) || $c === '') {
            $badOrder = true;
            continue;
        }
        if ($r === 'system') $sysText .= ' ' . $c;
        if ($r === 'user') { $u++; $userTexts[] = $c; }
        if ($r === 'assistant') { $a++; $asstTexts[] = $c; }
        if ($prev === $r && $r !== 'system') $badOrder = true;
        $prev = $r;
    }
    if ($u === 0 || $a === 0 || $prev !== 'assistant' || $u !== $a) {
        $badOrder = true;
    }
    if ($badOrder) $stats['invalidRoleOrder']++;
    if ($u >= 2) $stats['multiTurn']++; else $stats['singleTurn']++;
    $stats['turnHistogram'][(string)$u] = ($stats['turnHistogram'][(string)$u] ?? 0) + 1;

    $allU = implode(' || ', $userTexts);
    $allA = implode(' || ', $asstTexts);
    $role = detectRoleFromSystem($sysText);
    $topic = detectTopic($allU, $allA);
    $stats['byRole'][$role] = ($stats['byRole'][$role] ?? 0) + 1;
    $stats['byTopic'][$topic] = ($stats['byTopic'][$topic] ?? 0) + 1;

    $flags = [];
    $exactSig = md5(json_encode($msgs, JSON_UNESCAPED_UNICODE));
    if (isset($seenExact[$exactSig])) {
        $stats['exactDuplicates']++;
        $flags[] = 'exact_dup_of_' . $seenExact[$exactSig];
    } else {
        $seenExact[$exactSig] = $lineNo;
    }

    $uKey = foldVi($allU);
    if (isset($seenUser[$uKey])) {
        $stats['duplicateUserPrompts']++;
        $flags[] = 'dup_user_of_' . $seenUser[$uKey];
    } else {
        $seenUser[$uKey] = $lineNo;
    }

    // Near-duplicate check by stripped alphanumeric skeleton (first 48 chars + topic)
    $skel = $topic . ':' . substr((string)preg_replace('/[^a-z0-9]+/', '', $uKey), 0, 48);
    if (!isset($seenUser[$uKey]) && isset($seenNormShort[$skel])) {
        $stats['nearDuplicateUserPrompts']++;
        $flags[] = 'near_dup_of_' . $seenNormShort[$skel];
    } elseif (!isset($seenNormShort[$skel])) {
        $seenNormShort[$skel] = $lineNo;
    }

    $foldA = foldVi($allA);
    $foldU = foldVi($allU);

    if (preg_match('/(?:em|toi|minh)\s+la\s+(?:nguoi that|nhan vien that|con nguoi)/u', $foldA)
        && !preg_match('/khong phai\s+(?:nguoi that|nhan vien that|con nguoi)/u', $foldA)) {
        $stats['policyFakeHuman']++;
        $flags[] = 'fake_human_claim';
    }
    if (preg_match('/gsk_[a-z0-9]{10,}|verifiedfacts|standardfallback/i', $allA)) {
        $stats['policyPromptLeak']++;
        $flags[] = 'internal_prompt_leak';
    }
    if (preg_match('/da (?:hoan tien thanh cong|huy don thanh cong|dat hang thanh cong)/u', $foldA)
        && !preg_match('/xac nhan|chot|dong y|paymentstatus/u', $foldU . ' ' . $foldA)) {
        $stats['policyUnverifiedActionClaim']++;
        $flags[] = 'unverified_action_claim';
    }
    if (preg_match('/#(?:fh)?\d{2,}/i', $allA) && !preg_match('/#(?:fh)?\d{2,}/i', $allU)) {
        $stats['simulatedHardcodedOrder']++;
        $flags[] = 'simulated_order_id';
    }
    if (preg_match('/\b\d{1,3}\.\d{3}\s*d\b|\b\d{2,3}k\b/u', $foldA) && !str_contains($allA, '{gia:')) {
        $stats['simulatedHardcodedPrice']++;
        $flags[] = 'simulated_price_literal';
    }
    if ($u === 1
        && !preg_match('/hoa don do/u', $foldU)
        && (
            preg_match('/\b(mon thu hai|mon thu 2|mon dau tien|quan hoi nay|cai vua nay)\b/u', $foldU)
            || (preg_match('/\b(huy giup|xac nhan huy)\b/u', $foldU) && !preg_match('/#\d+|\bdon\s+\d+/u', $foldU))
        )
    ) {
        $stats['missingContextSingleTurn']++;
        $flags[] = 'missing_prior_context';
    }

    $eligible = !$badOrder
        && !in_array('fake_human_claim', $flags, true)
        && !in_array('internal_prompt_leak', $flags, true)
        && !in_array('unverified_action_claim', $flags, true)
        && !in_array('missing_prior_context', $flags, true)
        && !preg_grep('/^(exact_dup|dup_user)_/', $flags);

    if ($eligible) {
        $stats['cleanFewShotEligible']++;
    } elseif (count($stats['sampleFlaggedLines']) < 15) {
        $stats['sampleFlaggedLines'][] = [
            'line' => $lineNo,
            'topic' => $topic,
            'flags' => $flags,
            'userPreview' => mb_substr($allU, 0, 90),
        ];
    }

    $records[] = [
        'id' => 'ds_' . sprintf('%04d', $lineNo),
        'line' => $lineNo,
        'role' => $role,
        'topic' => $topic,
        'turns' => $u,
        'flags' => $flags,
        'eligibleForFewShot' => $eligible,
        'hasSimulatedData' => in_array('simulated_order_id', $flags, true) || in_array('simulated_price_literal', $flags, true),
        'groupKey' => $role . ':' . $topic . ':' . substr((string)preg_replace('/[^a-z0-9]+/', '', $uKey), 0, 24),
        'messages' => array_values(array_filter($msgs, static fn($m) => ($m['role'] ?? '') !== 'system')),
    ];
}

ksort($stats['turnHistogram']);
arsort($stats['byTopic']);

if (in_array('--write-splits', $argv, true)) {
    $outDir = $base . '/ai/datasets';
    if (!is_dir($outDir)) {
        mkdir($outDir, 0755, true);
    }

    // Group-based deterministic split (70% dev few-shot pool, 15% validation, 15% held-out test)
    // Ensures variants with same groupKey NEVER leak across splits!
    $dev = [];
    $val = [];
    $test = [];
    foreach ($records as $rec) {
        if (!$rec['eligibleForFewShot']) {
            continue;
        }
        $bucket = hexdec(substr(md5($rec['groupKey']), 0, 4)) % 100;
        if ($bucket < 70) {
            $dev[] = $rec;
        } elseif ($bucket < 85) {
            $val[] = $rec;
        } else {
            $test[] = $rec;
        }
    }

    $writeJsonl = static function (string $path, array $items): void {
        $buf = '';
        foreach ($items as $it) {
            $buf .= json_encode($it, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) . "\n";
        }
        file_put_contents($path, $buf);
    };

    $writeJsonl($outDir . '/dev_fewshot_pool.jsonl', $dev);
    $writeJsonl($outDir . '/val_split.jsonl', $val);
    $writeJsonl($outDir . '/heldout_test_split.jsonl', $test);

    $stats['splitsWritten'] = [
        'dev_fewshot_pool' => count($dev),
        'val_split' => count($val),
        'heldout_test_split' => count($test),
    ];
}

echo json_encode($stats, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE) . PHP_EOL;

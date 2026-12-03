"""Atomically deploy FoodHub AI Optimization files (Phases 2-6) to Alwaysdata with backup, SHA-256, lint, and safe live HTTPS checks."""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import sys
import time
import urllib.error
import urllib.request

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

PHP_FILES = [
    'ai/DynamicFewShotRetriever.php',
    'ai/FoodHubSystemPrompt.php',
    'ai/MealAdvisor.php',
    'ai/FoodHubSupport.php',
    'ai/ConversationContext.php',
    'ai/AiOrderingOrchestrator.php',
    'ai/FoodVisionMatcher.php',
    'ai/AiQualityMonitor.php',
    'ai/meal-advisor-route.php',
]

DATA_FILES = [
    'ai/datasets/dev_fewshot_pool.jsonl',
    'ai/datasets/.htaccess',
]

ALL_FILES = PHP_FILES + DATA_FILES

BASE_API = 'https://chinh.alwaysdata.net/food-delivery-api/api'
PUBLIC_DATASET_URL = 'https://chinh.alwaysdata.net/food-delivery-api/ai/datasets/dev_fewshot_pool.jsonl'

MINT_TOKENS_PHP = r"""<?php
declare(strict_types=1);
require '/home/chinh/www/food-delivery-api/database/connection.php';
$cfg = require '/home/chinh/private/foodhub/config.local.php';
$pdo = foodhubConnectDatabase($cfg['mysql'], true);
$sa = json_decode((string)file_get_contents($cfg['firebase_service_account_file']), true);
$webKey = $argv[1] ?? '';
function b64u(string $s): string { return rtrim(strtr(base64_encode($s), '+/', '-_'), '='); }
function mint(array $sa, string $webKey, string $uid): string {
    $now = time();
    $unsigned = b64u(json_encode(['alg' => 'RS256', 'typ' => 'JWT'])) . '.' . b64u(json_encode([
        'iss' => $sa['client_email'], 'sub' => $sa['client_email'],
        'aud' => 'https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit',
        'iat' => $now, 'exp' => $now + 600, 'uid' => $uid,
    ]));
    openssl_sign($unsigned, $sig, $sa['private_key'], OPENSSL_ALGO_SHA256);
    $ctx = stream_context_create(['http' => [
        'method' => 'POST', 'timeout' => 15,
        'header' => "Content-Type: application/json\r\n",
        'content' => json_encode(['token' => $unsigned . '.' . b64u($sig), 'returnSecureToken' => true]),
    ]]);
    $resp = json_decode((string)file_get_contents('https://identitytoolkit.googleapis.com/v1/accounts:signInWithCustomToken?key=' . urlencode($webKey), false, $ctx), true);
    return (string)($resp['idToken'] ?? '');
}
$adminUid = (string)$pdo->query("SELECT firebase_uid FROM users WHERE role = 'admin' AND status = 'active' AND deleted_at IS NULL ORDER BY id ASC LIMIT 1")->fetchColumn();
$custUid = (string)$pdo->query("SELECT firebase_uid FROM users WHERE role = 'customer' AND status = 'active' AND deleted_at IS NULL ORDER BY id ASC LIMIT 1")->fetchColumn();
echo json_encode([
    'adminToken' => $adminUid !== '' ? mint($sa, $webKey, $adminUid) : '',
    'customerToken' => $custUid !== '' ? mint($sa, $webKey, $custUid) : '',
]);
"""

REMOTE_FEWSHOT_CHECK_PHP = r"""<?php
declare(strict_types=1);
require_once '/home/chinh/www/food-delivery-api/runtime.php';
require_once '/home/chinh/www/food-delivery-api/ai/FoodHubKnowledgeBase.php';
require_once '/home/chinh/www/food-delivery-api/ai/MealAdvisor.php';
require_once '/home/chinh/www/food-delivery-api/ai/DynamicFewShotRetriever.php';
require_once '/home/chinh/www/food-delivery-api/ai/FoodHubSystemPrompt.php';
$ex = DynamicFewShotRetriever::retrieve('đơn giao thiếu món xử lý sao shop', 'customer', 'incident');
echo json_encode([
    'promptVersion' => FoodHubSystemPrompt::PROMPT_VERSION,
    'dynamicFewShotEnabled' => DynamicFewShotRetriever::isEnabled(),
    'retrievedCount' => count($ex),
    'poolFileExists' => is_file(DynamicFewShotRetriever::defaultPoolPath()),
    'heldoutNotInPublic' => !is_file('/home/chinh/www/food-delivery-api/ai/datasets/heldout_test_split.jsonl'),
]);
"""


def http_json(url: str, method: str = 'GET', token: str | None = None, payload: dict | None = None) -> tuple[int, dict]:
    headers = {'Accept': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    data = None
    if payload is not None:
        headers['Content-Type'] = 'application/json; charset=utf-8'
        data = json.dumps(payload).encode('utf-8')
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode('utf-8'))
    except urllib.error.HTTPError as err:
        raw = err.read().decode('utf-8', errors='replace')
        try:
            parsed = json.loads(raw)
        except Exception:
            parsed = {'raw': raw[:200]}
        return err.code, parsed


def main():
    verify_only = '--verify-only' in sys.argv
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/ai-opt-' + ts if not verify_only else '(verify-only; prior backup created)'

        if not verify_only:
            # Prepare backup, candidate, and remote public datasets dirs
            deploy.run(
                client,
                'mkdir -p '
                + shlex.quote(backup + '/public/ai/datasets') + ' '
                + shlex.quote(backup + '/candidate/ai/datasets') + ' '
                + shlex.quote(deploy.PUBLIC + '/ai/datasets')
                + ' && chmod 700 ' + shlex.quote(backup),
            )

            # 1. Backup existing remote files before modifying
            for name in ALL_FILES:
                src_remote = deploy.PUBLIC + '/' + name
                dst_bkp = backup + '/public/' + name
                deploy.run(
                    client,
                    f'if [ -f {shlex.quote(src_remote)} ]; then cp -p {shlex.quote(src_remote)} {shlex.quote(dst_bkp)} && chmod 600 {shlex.quote(dst_bkp)}; fi',
                )

            # 2. Stage candidate files & run remote php -l BEFORE touching public web root
            for name in ALL_FILES:
                local_src = deploy.ROOT / 'backenddd' / name
                if not local_src.is_file():
                    raise FileNotFoundError(f'Missing local file: {local_src}')
                stage = backup + '/candidate/' + name
                deploy.upload_atomic(sftp, local_src, stage, 0o600)
                if name.endswith('.php'):
                    deploy.run(client, 'php -l ' + shlex.quote(stage))

        # 3. Atomically deploy (unless verify-only) + verify SHA-256 + verify remote php -l
        checksums = {}
        for name in ALL_FILES:
            local_src = deploy.ROOT / 'backenddd' / name
            dest = deploy.PUBLIC + '/' + name
            if not verify_only:
                deploy.upload_atomic(sftp, local_src, dest, 0o644)
            expected = hashlib.sha256(local_src.read_bytes()).hexdigest()
            actual = deploy.run(client, 'sha256sum ' + shlex.quote(dest)).strip().split()[0]
            if actual != expected:
                raise RuntimeError(f'SHA-256 mismatch for {name}')
            if name.endswith('.php'):
                deploy.run(client, 'php -l ' + shlex.quote(dest))
            checksums[name] = actual[:16]

        # List most recent ai-opt backup directory name for accurate reporting
        latest_bkp = deploy.run(
            client,
            'ls -1dt ' + shlex.quote(deploy.PRIVATE + '/backups') + '/ai-opt-* 2>/dev/null | head -n 1',
        ).strip()
        if latest_bkp:
            backup = latest_bkp

        # 4. Remote CLI verification of DynamicFewShotRetriever (0 API calls, 0 DB writes)
        fewshot_raw = deploy.run(
            client,
            'php -d display_errors=0 -r ' + shlex.quote(REMOTE_FEWSHOT_CHECK_PHP.removeprefix('<?php')),
            timeout=30,
        )
        fewshot_check = json.loads(fewshot_raw.strip().splitlines()[-1])

        # 5. Mint temporary Firebase tokens for read-only live HTTPS checks
        gs = json.loads((deploy.ROOT / 'app/google-services.json').read_text(encoding='utf-8'))
        web_api_key = gs['client'][0]['api_key'][0]['current_key']
        tok_raw = deploy.run(
            client,
            'php -d display_errors=0 -r ' + shlex.quote(MINT_TOKENS_PHP.removeprefix('<?php')) + ' ' + shlex.quote(web_api_key),
            timeout=45,
        )
        tokens = json.loads(tok_raw.strip().splitlines()[-1])
    finally:
        client.close()

    # 6. Live HTTPS checks (0 DB writes, deterministic route for chat)
    health_status, health_body = http_json(BASE_API + '/')
    assert health_status == 200 and health_body.get('database') == 'connected', f'Health check failed: {health_status} {health_body}'

    # Verify dataset file is blocked from public HTTP download (403)
    ds_status, _ = http_json(PUBLIC_DATASET_URL)
    assert ds_status == 403, f'Expected 403 for public dataset URL, got {ds_status}'

    # Verify Admin GET /ai/metrics exposes upgraded promptVersion & telemetry schema
    metrics_status, metrics_body = http_json(BASE_API + '/ai/metrics', token=tokens['adminToken'])
    assert metrics_status == 200, f'GET /ai/metrics failed: {metrics_status} {metrics_body}'
    mdata = metrics_body.get('data', {})
    assert mdata.get('promptVersion') == '3.1.0', f'Unexpected promptVersion: {mdata.get("promptVersion")}'
    assert mdata.get('dynamicFewShotEnabled') is True, f'Expected dynamicFewShotEnabled=true: {mdata}'
    assert 'byBranch' in mdata and 'byFallbackReason' in mdata and 'byTaskOutcome' in mdata, f'Missing extended telemetry keys: {mdata.keys()}'

    # Verify deterministic negated-cancel rule live on POST /ai/meal-advisor (0 DB writes, 0 Groq calls)
    chat_status, chat_body = http_json(
        BASE_API + '/ai/meal-advisor',
        method='POST',
        token=tokens['customerToken'],
        payload={
            'message': 'Thôi đừng hủy đơn nữa, để đó giúp mình nha',
            'budget': 100000,
            'budgetScope': 'food',
            'history': [],
        },
    )
    assert chat_status == 200, f'POST /ai/meal-advisor failed: {chat_status} {chat_body}'
    cdata = chat_body.get('data', {})
    reply_text = str(cdata.get('message') or '')
    assert 'giữ nguyên' in reply_text.lower() or 'không hủy' in reply_text.lower() or 'chưa hủy' in reply_text.lower(), (
        f'Unexpected negated-cancel reply: {reply_text}'
    )

    print(json.dumps({
        'ok': True,
        'backup_directory': backup,
        'deployed_files': ALL_FILES,
        'checksum_prefixes': checksums,
        'remote_fewshot_check': fewshot_check,
        'live_https_checks': {
            'health_status': health_status,
            'dataset_http_block_status': ds_status,
            'ai_metrics_status': metrics_status,
            'ai_metrics_promptVersion': mdata.get('promptVersion'),
            'ai_metrics_model': mdata.get('model'),
            'ai_metrics_visionModel': mdata.get('visionModel'),
            'ai_metrics_dynamicFewShotEnabled': mdata.get('dynamicFewShotEnabled'),
            'negated_cancel_chat_status': chat_status,
            'negated_cancel_source': cdata.get('source'),
            'negated_cancel_reply_preview': reply_text[:140],
        },
    }, indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()

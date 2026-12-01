"""Atomically sync Phase 1 & Phase 2 updates to TiDB Cloud + Alwaysdata.

- Backs up existing Alwaysdata PHP files & TiDB `deliveries` DDL/counts to `/home/chinh/private/foodhub/backups/phase12-<ts>`
- Applies additive migration (`deliveries.proof_image_url`, `deliveries.proof_uploaded_at`) idempotently on TiDB Cloud `food_delivery_app`
- Stages, lints (`php -l`), atomically swaps 6 PHP files (dependencies first, `api/index.php` last), verifies SHA-256
- Clears stale JSON/schema caches and runs `tools/cron-maintenance.php --dry-run` on Alwaysdata CLI
- Verifies live HTTPS endpoints for all 4 roles including Phase 1 & Phase 2 routes (zero fake orders/payments, zero printed secrets)
"""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import time
import urllib.error
import urllib.request

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

# Dependencies & tools FIRST, router entrypoint LAST
FILES = [
    'domain/CatalogVoucherService.php',
    'domain/MerchantCopilotService.php',
    'domain/OrderDomainService.php',
    'domain/OrderLifecycleService.php',
    'tools/cron-maintenance.php',
    'api/index.php',
]

BASE_PUBLIC = 'https://chinh.alwaysdata.net/food-delivery-api'
BASE_API = BASE_PUBLIC + '/api'

TIDB_MIGRATE_PHP = r"""<?php
declare(strict_types=1);
require '/home/chinh/www/food-delivery-api/database/connection.php';
$cfg = require '/home/chinh/private/foodhub/config.local.php';
$pdo = foodhubConnectDatabase($cfg['mysql'], true);
$dbName = (string)$pdo->query('SELECT DATABASE()')->fetchColumn();
if ($dbName !== 'food_delivery_app') {
    throw new RuntimeException('Unexpected database: ' . $dbName);
}

$backupPath = $argv[1] ?? '';
$tables = ['users', 'stores', 'dishes', 'orders', 'payments', 'vouchers', 'deliveries', 'platform_categories'];
$countsBefore = [];
foreach ($tables as $t) {
    $countsBefore[$t] = (int)$pdo->query("SELECT COUNT(*) FROM `$t`")->fetchColumn();
}
$ddlRow = $pdo->query('SHOW CREATE TABLE deliveries')->fetch(PDO::FETCH_ASSOC);
$beforeSnapshot = [
    'database' => $dbName,
    'captured_at_utc' => gmdate('c'),
    'counts_before' => $countsBefore,
    'deliveries_ddl_before' => $ddlRow['Create Table'] ?? '',
];
if ($backupPath !== '') {
    file_put_contents($backupPath, json_encode($beforeSnapshot, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE));
    chmod($backupPath, 0600);
}

$colCheck = $pdo->prepare(
    "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'deliveries'"
);
$colCheck->execute();
$existingCols = array_flip($colCheck->fetchAll(PDO::FETCH_COLUMN));

$applied = [];
if (!isset($existingCols['proof_image_url'])) {
    $pdo->exec("ALTER TABLE deliveries ADD COLUMN proof_image_url VARCHAR(1024) NULL AFTER otp_override_reason");
    $applied[] = 'deliveries.proof_image_url';
}
if (!isset($existingCols['proof_uploaded_at'])) {
    $pdo->exec("ALTER TABLE deliveries ADD COLUMN proof_uploaded_at DATETIME NULL AFTER proof_image_url");
    $applied[] = 'deliveries.proof_uploaded_at';
}

$colCheck->execute();
$afterCols = $colCheck->fetchAll(PDO::FETCH_COLUMN);
$hasProofUrl = in_array('proof_image_url', $afterCols, true);
$hasProofAt = in_array('proof_uploaded_at', $afterCols, true);
if (!$hasProofUrl || !$hasProofAt) {
    throw new RuntimeException('Migration verification failed: deliveries proof columns missing after ALTER.');
}

$countsAfter = [];
foreach ($tables as $t) {
    $countsAfter[$t] = (int)$pdo->query("SELECT COUNT(*) FROM `$t`")->fetchColumn();
}

$tableCount = (int)$pdo->query(
    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'"
)->fetchColumn();

echo json_encode([
    'database' => $dbName,
    'table_count' => $tableCount,
    'applied_columns' => $applied,
    'deliveries_has_proof_image_url' => $hasProofUrl,
    'deliveries_has_proof_uploaded_at' => $hasProofAt,
    'counts_before' => $countsBefore,
    'counts_after' => $countsAfter,
], JSON_UNESCAPED_UNICODE);
"""

MINT_TOKENS_PHP = r"""<?php
declare(strict_types=1);
require '/home/chinh/www/food-delivery-api/database/connection.php';
$cfg = require '/home/chinh/private/foodhub/config.local.php';
$pdo = foodhubConnectDatabase($cfg['mysql'], true);
$sa = json_decode((string)file_get_contents($cfg['firebase_service_account_file']), true);
$googleJson = $argv[1] ?? '';
if (!$sa || $googleJson === '') throw new RuntimeException('Missing SA or Web API key');

function b64u(string $s): string { return rtrim(strtr(base64_encode($s), '+/', '-_'), '='); }

$roles = ['admin', 'customer', 'seller', 'driver'];
$tokens = [];
foreach ($roles as $r) {
    $st = $pdo->prepare("SELECT firebase_uid FROM users WHERE role = ? AND status = 'active' AND deleted_at IS NULL ORDER BY id ASC LIMIT 1");
    $st->execute([$r]);
    $uid = (string)$st->fetchColumn();
    if ($uid === '') continue;
    $now = time();
    $hdr = b64u(json_encode(['alg' => 'RS256', 'typ' => 'JWT']));
    $clm = b64u(json_encode([
        'iss' => $sa['client_email'],
        'sub' => $sa['client_email'],
        'aud' => 'https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit',
        'iat' => $now,
        'exp' => $now + 600,
        'uid' => $uid,
    ]));
    $unsigned = $hdr . '.' . $clm;
    openssl_sign($unsigned, $sig, $sa['private_key'], OPENSSL_ALGO_SHA256);
    $customToken = $unsigned . '.' . b64u($sig);

    $ctx = stream_context_create(['http' => [
        'method' => 'POST',
        'timeout' => 15,
        'header' => "Content-Type: application/json\r\n",
        'content' => json_encode(['token' => $customToken, 'returnSecureToken' => true]),
    ]]);
    $resp = json_decode((string)file_get_contents('https://identitytoolkit.googleapis.com/v1/accounts:signInWithCustomToken?key=' . urlencode($googleJson), false, $ctx), true);
    if (!empty($resp['idToken'])) {
        $tokens[$r] = $resp['idToken'];
    }
}
echo json_encode(['tokens' => $tokens]);
"""


def http_call(url: str, method: str = 'GET', headers: dict | None = None, payload: dict | None = None):
    req_headers = {'Accept': 'application/json', 'User-Agent': 'FoodHub-Phase12Check/1.0'}
    if headers:
        req_headers.update(headers)
    data = None
    if payload is not None:
        data = json.dumps(payload).encode('utf-8')
        req_headers['Content-Type'] = 'application/json; charset=utf-8'
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=25) as resp:
            raw = resp.read().decode('utf-8', errors='replace')
            return resp.status, (json.loads(raw) if raw.strip().startswith('{') else raw)
    except urllib.error.HTTPError as err:
        raw = err.read().decode('utf-8', errors='replace')
        parsed = None
        if raw.strip().startswith('{'):
            try:
                parsed = json.loads(raw)
            except Exception:
                parsed = raw
        return err.code, parsed


def main():
    print('1) Connecting to Alwaysdata SSH (SHA-256 hostkey verified)...', flush=True)
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/phase12-' + ts
        deploy.run(
            client,
            'mkdir -p '
            + shlex.quote(backup + '/public')
            + ' '
            + shlex.quote(backup + '/candidate')
            + ' && chmod 700 '
            + shlex.quote(backup)
        )
        print(f'   Backup directory ready: {backup}', flush=True)

        # 2) Apply additive TiDB migration (idempotent + pre-migration DDL/counts backup)
        print('2) Backing up TiDB snapshot & applying additive migration (deliveries proof columns)...', flush=True)
        tidb_bkp = backup + '/tidb-before-phase12.json'
        raw_mig = deploy.run(
            client,
            'php -d display_errors=0 -r '
            + shlex.quote(TIDB_MIGRATE_PHP.removeprefix('<?php'))
            + ' '
            + shlex.quote(tidb_bkp),
            timeout=60
        )
        mig_result = json.loads(raw_mig.strip().splitlines()[-1])
        print('   TiDB migration result:', json.dumps(mig_result, ensure_ascii=False), flush=True)

        # 3) Fast server-side backup of existing PHP files
        print('3) Backing up existing Alwaysdata PHP files...', flush=True)
        for name in FILES:
            src_remote = deploy.PUBLIC + '/' + name
            dst_bkp = backup + '/public/' + name
            dst_dir = dst_bkp.rsplit('/', 1)[0]
            deploy.run(
                client,
                f'mkdir -p {shlex.quote(dst_dir)} && if [ -f {shlex.quote(src_remote)} ]; then cp -p {shlex.quote(src_remote)} {shlex.quote(dst_bkp)} && chmod 600 {shlex.quote(dst_bkp)}; fi'
            )

        # 4) Stage candidates & lint on target PHP version first
        print('4) Staging candidates & running remote php -l...', flush=True)
        for name in FILES:
            local_src = deploy.ROOT / 'backenddd' / name
            stage = backup + '/candidate/' + name
            deploy.upload_atomic(sftp, local_src, stage, 0o600)
            deploy.run(client, 'php -l ' + shlex.quote(stage))
            print(f'   Linted candidate: {name}', flush=True)

        # 5) Atomic swap into public web root + SHA-256 checksum + live php -l
        print('5) Atomically swapping 6 PHP files into web root...', flush=True)
        for name in FILES:
            local_src = deploy.ROOT / 'backenddd' / name
            dest = deploy.PUBLIC + '/' + name
            deploy.upload_atomic(sftp, local_src, dest, 0o644)
            expected = hashlib.sha256(local_src.read_bytes()).hexdigest()
            out_hash = deploy.run(client, 'sha256sum ' + shlex.quote(dest)).strip().split()[0]
            if out_hash != expected:
                raise RuntimeError(f'SHA-256 mismatch for {name}: expected={expected} actual={out_hash}')
            deploy.run(client, 'php -l ' + shlex.quote(dest))
            print(f'   Swapped & verified: {name}', flush=True)

        # 6) Invalidate stale caches
        print('6) Clearing stale catalog/live/schema caches...', flush=True)
        deploy.run(
            client,
            'rm -f /home/chinh/private/foodhub/cache/catalog-*.json '
            '/home/chinh/private/foodhub/cache/live-*.json '
            '/home/chinh/private/foodhub/cache/schema-map-v1.json '
            '/tmp/foodhub-cache/catalog-*.json '
            '/tmp/foodhub-cache/live-*.json '
            '/tmp/foodhub-cache/schema-map-v1.json 2>/dev/null || true'
        )

        # 7) Dry-run new CLI cron-maintenance.php against live TiDB
        print('7) Running CLI dry-run of tools/cron-maintenance.php...', flush=True)
        cron_out = deploy.run(
            client,
            'php /home/chinh/www/food-delivery-api/tools/cron-maintenance.php --dry-run',
            timeout=60
        )
        cron_json = json.loads(cron_out.strip().splitlines()[-1])
        print('   Cron dry-run output:', json.dumps(cron_json, ensure_ascii=False), flush=True)

        # 8) Mint short-lived Firebase tokens in memory to smoke-test new Phase 1 & Phase 2 endpoints
        gs = json.loads((deploy.ROOT / 'app/google-services.json').read_text(encoding='utf-8'))
        web_api_key = gs['client'][0]['api_key'][0]['current_key']
        raw_tok = deploy.run(
            client,
            'php -d display_errors=0 -r '
            + shlex.quote(MINT_TOKENS_PHP.removeprefix('<?php'))
            + ' '
            + shlex.quote(web_api_key),
            timeout=60
        )
        tokens = json.loads(raw_tok.strip().splitlines()[-1])['tokens']
    finally:
        client.close()

    print('8) Verifying live HTTPS Phase 1 & Phase 2 endpoints...', flush=True)
    checks = {}

    st_cron_http, _ = http_call(BASE_PUBLIC + '/tools/cron-maintenance.php')
    assert st_cron_http == 403, f'Expected 403 on HTTP tools/cron-maintenance.php, got {st_cron_http}'
    checks['cron_maintenance_http_blocked_403'] = True

    h_admin = {'Authorization': 'Bearer ' + tokens['admin']}
    st_pc, b_pc = http_call(BASE_API + '/platform-categories', headers=h_admin)
    assert st_pc == 200 and isinstance(b_pc.get('data'), list), f'Admin /platform-categories failed: {st_pc} {b_pc}'
    checks['admin_platform_categories_count'] = len(b_pc['data'])

    h_cust = {'Authorization': 'Bearer ' + tokens['customer']}
    st_cpc, b_cpc = http_call(BASE_API + '/platform-categories', headers=h_cust)
    assert st_cpc == 200 and isinstance(b_cpc.get('data'), list), f'Customer /platform-categories failed: {st_cpc}'
    checks['customer_platform_categories_count'] = len(b_cpc['data'])

    st_ord, b_ord = http_call(BASE_API + '/orders', headers=h_cust)
    assert st_ord == 200 and isinstance(b_ord.get('data'), list), f'Customer /orders failed: {st_ord}'
    has_pod_keys = True
    if b_ord['data']:
        sample_order = b_ord['data'][0]
        has_pod_keys = ('proofImageUrl' in sample_order and 'proofUploadedAt' in sample_order)
        assert has_pod_keys, f'Missing POD keys on /orders item: {list(sample_order.keys())}'
    checks['orders_has_pod_fields'] = has_pod_keys

    if 'seller' in tokens:
        h_sel = {'Authorization': 'Bearer ' + tokens['seller']}
        st_sv, b_sv = http_call(BASE_API + '/stores/mine/vouchers', headers=h_sel)
        assert st_sv == 200 and isinstance(b_sv.get('data'), list), f'Seller /stores/mine/vouchers failed: {st_sv} {b_sv}'
        st_cop, b_cop = http_call(BASE_API + '/stores/mine/copilot', headers=h_sel)
        cop_data = b_cop.get('data', {}) if isinstance(b_cop, dict) else {}
        assert st_cop == 200 and 'kpis' in cop_data and 'peakHours' in cop_data and 'insights' in cop_data, (
            f'Seller /stores/mine/copilot failed: {st_cop} {b_cop}'
        )
        checks['seller_phase12'] = {
            'store_vouchers_count': len(b_sv['data']),
            'copilot_store': cop_data.get('storeName'),
            'copilot_insights_count': len(cop_data.get('insights', [])),
            'copilot_peak_hours_count': len(cop_data.get('peakHours', [])),
            'copilot_unanswered_reviews': len(cop_data.get('unansweredReviews', [])),
        }

    if 'driver' in tokens:
        h_drv = {'Authorization': 'Bearer ' + tokens['driver']}
        st_avl, b_avl = http_call(BASE_API + '/orders/available', headers=h_drv)
        assert st_avl == 200 and isinstance(b_avl.get('data'), list), f'Driver /orders/available failed: {st_avl}'
        checks['driver_available_orders_count'] = len(b_avl['data'])

    print(json.dumps({
        'ok': True,
        'backup_directory': backup,
        'tidb_migration': mig_result,
        'deployed_files': FILES,
        'checksums_verified': True,
        'php_lint_verified': True,
        'caches_cleared': True,
        'cron_dry_run_ok': bool(cron_json.get('ok')),
        'phase12_live_https_checks': checks,
    }, indent=2, ensure_ascii=False), flush=True)


if __name__ == '__main__':
    main()

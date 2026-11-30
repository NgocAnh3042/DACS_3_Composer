"""Safely backup, apply additive 20261130 Restaurant Operations TiDB migration, and sync 6 PHP files to Alwaysdata."""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import time

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

FILES_TO_DEPLOY = [
    'domain/StoreHoursService.php',
    'domain/MerchantSettlementService.php',
    'domain/OrderDomainService.php',
    'domain/OrderLifecycleService.php',
    'ai/AiOrderDraftService.php',
    # Always deploy entrypoint LAST!
    'api/index.php',
]

MIGRATION_PHP = r"""<?php
declare(strict_types=1);

$backupDir = $argv[1] ?? '';
if ($backupDir === '' || !is_dir($backupDir)) {
    fwrite(STDERR, "Missing backup directory\n");
    exit(2);
}

require '/home/chinh/www/food-delivery-api/database/connection.php';
$cfg = require '/home/chinh/private/foodhub/config.local.php';
date_default_timezone_set((string)($cfg['timezone'] ?? 'Asia/Ho_Chi_Minh'));
$pdo = foodhubConnectDatabase($cfg['mysql'], true);

$dbName = (string)$pdo->query('SELECT DATABASE()')->fetchColumn();
if ($dbName !== 'food_delivery_app') {
    throw new RuntimeException('Refusing migration: unexpected database ' . $dbName);
}

function rowCounts(PDO $pdo): array {
    $tables = ['users', 'stores', 'store_staff', 'dishes', 'orders', 'payments', 'vouchers', 'deliveries'];
    $out = [];
    foreach ($tables as $t) {
        $out[$t] = (int)$pdo->query("SELECT COUNT(*) FROM `$t`")->fetchColumn();
    }
    return $out;
}

function existingColumns(PDO $pdo, string $table): array {
    $s = $pdo->prepare("SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ?");
    $s->execute([$table]);
    $out = [];
    foreach ($s->fetchAll(PDO::FETCH_COLUMN) as $c) {
        $out[strtolower((string)$c)] = true;
    }
    return $out;
}

// 1. Backup DDL + row counts of target tables BEFORE migration
$beforeCounts = rowCounts($pdo);
$ddlBefore = [];
foreach (['orders', 'dishes', 'store_staff', 'stores'] as $t) {
    $row = $pdo->query("SHOW CREATE TABLE `$t`")->fetch(PDO::FETCH_NUM);
    $ddlBefore[$t] = $row[1] ?? '';
}
file_put_contents(
    $backupDir . '/tidb-before-20261130.json',
    json_encode(['captured_at' => date('c'), 'database' => $dbName, 'counts' => $beforeCounts, 'ddl' => $ddlBefore], JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE)
);
@chmod($backupDir . '/tidb-before-20261130.json', 0600);

// 2. Batch missing additive columns per table (3 fast ALTER TABLE statements on TiDB)
$byTable = [
    'orders' => [
        ['prep_minutes', 'SMALLINT UNSIGNED NULL'],
        ['estimated_ready_at', 'DATETIME NULL'],
        ['handover_code', 'VARCHAR(16) NULL'],
        ['handover_bag_count', 'TINYINT UNSIGNED NOT NULL DEFAULT 1'],
        ['handover_confirmed_at', 'DATETIME NULL'],
        ['handover_confirmed_by_user_id', 'BIGINT UNSIGNED NULL'],
        ['handover_checklist_json', 'TEXT NULL'],
    ],
    'dishes' => [
        ['paused_until', 'DATETIME NULL'],
        ['is_hidden', 'TINYINT(1) NOT NULL DEFAULT 0'],
        ['sort_order', 'INT NOT NULL DEFAULT 0'],
    ],
    'store_staff' => [
        ['can_manage_orders', 'TINYINT(1) NULL'],
        ['can_manage_menu', 'TINYINT(1) NULL'],
        ['can_view_finance', 'TINYINT(1) NULL'],
        ['can_manage_staff', 'TINYINT(1) NULL'],
    ],
];

$added = [];
$alreadyPresent = [];
foreach ($byTable as $table => $cols) {
    $exist = existingColumns($pdo, $table);
    $addClauses = [];
    foreach ($cols as [$col, $def]) {
        if (isset($exist[strtolower($col)])) {
            $alreadyPresent[] = "$table.$col";
        } else {
            $addClauses[] = "ADD COLUMN `$col` $def";
            $added[] = "$table.$col";
        }
    }
    if ($addClauses) {
        $pdo->exec("ALTER TABLE `$table` " . implode(', ', $addClauses));
    }
}

// 3. Verify row counts & AUTO_INCREMENT integrity AFTER migration
$afterCounts = rowCounts($pdo);
$missingAutoInc = (int)$pdo->query(
    "SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND column_name = 'id'
       AND column_key = 'PRI'
       AND data_type IN ('int', 'bigint', 'mediumint', 'smallint')
       AND extra NOT LIKE '%auto_increment%'"
)->fetchColumn();

$totalTables = (int)$pdo->query(
    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'"
)->fetchColumn();

echo json_encode([
    'database' => $dbName,
    'total_tables' => $totalTables,
    'missing_auto_increment' => $missingAutoInc,
    'added_columns' => $added,
    'already_present_columns' => $alreadyPresent,
    'counts_before' => $beforeCounts,
    'counts_after' => $afterCounts,
    'rows_preserved' => ($beforeCounts === $afterCounts),
], JSON_UNESCAPED_UNICODE);
"""


def main():
    client = deploy.connect()
    try:
        transport = client.get_transport()
        if transport is not None:
            transport.set_keepalive(15)
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/restaurant-ops-' + ts
        deploy.mkdir(sftp, backup, 0o700)

        # 1. Fast server-side backup of existing PHP files (no WAN round-trip!)
        backed_up = []
        for name in FILES_TO_DEPLOY:
            src_remote = deploy.PUBLIC + '/' + name
            dst_bkp = backup + '/public/' + name
            deploy.run(
                client,
                f"mkdir -p {shlex.quote(dst_bkp.rsplit('/', 1)[0])} && cp -p {shlex.quote(src_remote)} {shlex.quote(dst_bkp)} && chmod 600 {shlex.quote(dst_bkp)}",
            )
            backed_up.append(name)

        # 2. Stage & lint all 6 candidate PHP files BEFORE touching TiDB or live web root
        for name in FILES_TO_DEPLOY:
            local_src = deploy.ROOT / 'backenddd' / name
            stage = backup + '/candidate/' + name
            deploy.mkdir(sftp, stage.rsplit('/', 1)[0], 0o700)
            deploy.upload_atomic(sftp, local_src, stage, 0o600)
            deploy.run(client, 'php -l ' + shlex.quote(stage))

        # 3. Run idempotent batched additive TiDB migration
        mig_script_remote = backup + '/run-migration-20261130.php'
        with sftp.open(mig_script_remote, 'wb') as f:
            f.write(MIGRATION_PHP.encode('utf-8'))
        sftp.chmod(mig_script_remote, 0o600)
        mig_raw = deploy.run(
            client,
            'php -d display_errors=0 ' + shlex.quote(mig_script_remote) + ' ' + shlex.quote(backup),
            timeout=180,
        )
        mig_result = json.loads(mig_raw.strip().splitlines()[-1])

        # 4. Atomically move verified staged files into live web root (api/index.php LAST) + SHA-256 + php -l
        for name in FILES_TO_DEPLOY:
            local_src = deploy.ROOT / 'backenddd' / name
            stage = backup + '/candidate/' + name
            dest = deploy.PUBLIC + '/' + name
            tmp_dest = dest + '.tmp-upgrade'
            deploy.run(
                client,
                f"cp {shlex.quote(stage)} {shlex.quote(tmp_dest)} && chmod 644 {shlex.quote(tmp_dest)} && mv -f {shlex.quote(tmp_dest)} {shlex.quote(dest)}",
            )
            expected = hashlib.sha256(local_src.read_bytes()).hexdigest()
            actual = deploy.run(client, f"sha256sum {shlex.quote(dest)}").strip().split()[0]
            if actual != expected:
                raise RuntimeError(f'SHA-256 mismatch for {name}: expected {expected}, got {actual}')
            deploy.run(client, 'php -l ' + shlex.quote(dest))

        # 5. Clear stale schema-map & catalog/live JSON caches so new columns take effect immediately
        clear_php = r"""<?php
        require '/home/chinh/www/food-delivery-api/runtime.php';
        foodhubInvalidateJsonCache(
            'schema-map-v1.json',
            'catalog-stores.json',
            'catalog-dishes.json',
            'catalog-categories',
            'catalog-vouchers.json',
            'live-orders',
            'live-avail',
            'live-driver',
            'live-finance'
        );
        echo json_encode(['cache_cleared' => true], JSON_UNESCAPED_UNICODE);
        """
        clear_res = json.loads(deploy.run(client, 'php -d display_errors=0 -r ' + shlex.quote(clear_php.removeprefix('<?php'))))

        print(json.dumps({
            'ok': True,
            'backup_directory': backup,
            'backed_up_files': backed_up,
            'deployed_files': FILES_TO_DEPLOY,
            'checksums_verified': True,
            'php_lint_verified': True,
            'tidb_migration': mig_result,
            'post_deploy': clear_res,
        }, indent=2, ensure_ascii=False))
    finally:
        client.close()


if __name__ == '__main__':
    main()

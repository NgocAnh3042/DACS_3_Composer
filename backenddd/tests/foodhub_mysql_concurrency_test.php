<?php
declare(strict_types=1);

/**
 * FoodHub Mandatory Scenario #18:
 * Genuine Two-Process / Two-Connection Concurrent Transaction Test on MySQL/MariaDB (InnoDB).
 *
 * Uses an isolated disposable database `foodhub_concurrency_test_tmp` on 127.0.0.1:3306
 * (NEVER touches `food_delivery` or `food_delivery_app`) and drops it on exit.
 */

date_default_timezone_set('Asia/Ho_Chi_Minh');

require_once dirname(__DIR__) . '/runtime.php';
require_once dirname(__DIR__) . '/domain/DomainException.php';
require_once dirname(__DIR__) . '/domain/DishOptionService.php';
require_once dirname(__DIR__) . '/domain/StoreHoursService.php';
require_once dirname(__DIR__) . '/domain/FinancialEngineService.php';
require_once dirname(__DIR__) . '/domain/MerchantSettlementService.php';
require_once dirname(__DIR__) . '/domain/AdminFinanceService.php';
require_once dirname(__DIR__) . '/domain/PaymentRefundService.php';
require_once dirname(__DIR__) . '/domain/ShipperLedgerService.php';
require_once dirname(__DIR__) . '/domain/OrderDomainService.php';
require_once dirname(__DIR__) . '/domain/OrderLifecycleService.php';

if (!function_exists('notifyUser')) {
    function notifyUser(PDO $pdo, array $config, int $userId, ?int $orderId, string $type, string $title, string $message): void {}
}
if (!function_exists('notifyUsers')) {
    function notifyUsers(PDO $pdo, array $config, array $userIds, ?int $orderId, string $type, string $title, string $message): void {}
}

const TEST_DB_NAME = 'foodhub_concurrency_test_tmp';

function openMysql(?string $dbName = TEST_DB_NAME): PDO {
    $dsn = 'mysql:host=127.0.0.1;port=3306;charset=utf8mb4' . ($dbName !== null ? ";dbname=$dbName" : '');
    $pdo = new PDO($dsn, 'root', '', [
        PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
        PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
    ]);
    $pdo->exec("SET time_zone = '+07:00'");
    $pdo->exec("SET SESSION innodb_lock_wait_timeout = 15");
    return $pdo;
}

// ============================================================================
// CHILD WORKER ENTRYPOINT (`--worker <scenario> <slot> <barrierDir> <arg1>`)
// ============================================================================
if (($argv[1] ?? '') === '--worker') {
    $scenario = (string)($argv[2] ?? '');
    $slot = (string)($argv[3] ?? 'A');
    $barrierDir = (string)($argv[4] ?? '');
    $targetId = (int)($argv[5] ?? 0);

    $pdo = openMysql(TEST_DB_NAME);
    $admin = ['id' => 1, 'name' => 'Admin', 'phone' => '0900000001', 'role' => 'admin', 'status' => 'active'];
    $driver = ['id' => 3, 'name' => 'Driver', 'phone' => '0900000003', 'role' => 'driver', 'status' => 'active'];
    $config = ['delivery_fee' => 15000];

    // Signal ready AFTER DB connection is warmed up, then spin-wait for GO file so both workers collide simultaneously!
    file_put_contents($barrierDir . "/ready_$slot", '1');
    $deadline = microtime(true) + 10.0;
    while (!is_file($barrierDir . '/go') && microtime(true) < $deadline) {
        usleep(1000);
    }

    try {
        if ($scenario === 'payout_overpay') {
            $res = MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $targetId, [
                'idempotencyKey' => "mpay_race_$slot",
                'amountVnd' => 50000,
                'referenceCode' => "UNC_RACE_$slot",
                'note' => "Concurrent payout worker $slot",
            ]);
            echo json_encode(['ok' => true, 'result' => $res]);
        } elseif ($scenario === 'payout_same_idem') {
            $res = MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $targetId, [
                'idempotencyKey' => 'mpay_shared_idem_key',
                'amountVnd' => 10000,
                'referenceCode' => 'UNC_SHARED_IDEM',
                'note' => 'Concurrent duplicate click',
            ]);
            echo json_encode(['ok' => true, 'result' => $res]);
        } elseif ($scenario === 'driver_remit_overpay') {
            $res = ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
                'idempotencyKey' => "drv_remit_race_$slot",
                'driverId' => $targetId,
                'action' => 'remit_cod',
                'amount' => 80000,
                'referenceCode' => "PT_RACE_$slot",
                'note' => "Concurrent COD remit worker $slot",
            ]);
            echo json_encode(['ok' => true, 'result' => $res]);
        } elseif ($scenario === 'complete_order_race') {
            $res = OrderLifecycleService::transitionOrder($pdo, $config, $driver, $targetId, ['status' => 'COMPLETED']);
            echo json_encode(['ok' => true, 'result' => $res]);
        }
        exit(0);
    } catch (FoodHubDomainException $de) {
        echo json_encode(['ok' => false, 'http' => $de->httpStatus, 'code' => $de->errorCode, 'msg' => $de->getMessage()]);
        exit(0);
    } catch (Throwable $t) {
        echo json_encode(['ok' => false, 'fatal' => $t->getMessage()]);
        exit(1);
    }
}

// ============================================================================
// PARENT COORDINATOR
// ============================================================================
$passed = 0;
function ok(bool $cond, string $label): void {
    global $passed;
    if (!$cond) {
        throw new RuntimeException("CONCURRENCY ASSERTION FAILED: $label");
    }
    $passed++;
}

function runTwoWorkers(string $scenario, int $targetId): array {
    $barrierDir = sys_get_temp_dir() . DIRECTORY_SEPARATOR . 'fh_race_' . bin2hex(random_bytes(5));
    mkdir($barrierDir, 0777, true);

    $phpBin = PHP_BINARY;
    $extDir = dirname($phpBin) . DIRECTORY_SEPARATOR . 'ext';
    $script = __FILE__;

    $procs = [];
    $pipes = [];
    foreach (['A', 'B'] as $slot) {
        $cmd = [
            $phpBin,
            '-d', 'extension_dir=' . $extDir,
            '-d', 'extension=mbstring',
            '-d', 'extension=pdo_mysql',
            $script,
            '--worker',
            $scenario,
            $slot,
            $barrierDir,
            (string)$targetId,
        ];
        $spec = [
            0 => ['pipe', 'r'],
            1 => ['pipe', 'w'],
            2 => ['pipe', 'w'],
        ];
        $procs[$slot] = proc_open($cmd, $spec, $pipes[$slot], dirname(__DIR__, 2));
        fclose($pipes[$slot][0]);
    }

    // Wait for both workers to open their separate MySQL connections and hit the barrier
    $waitUntil = microtime(true) + 10.0;
    while ((!is_file("$barrierDir/ready_A") || !is_file("$barrierDir/ready_B")) && microtime(true) < $waitUntil) {
        usleep(2000);
    }
    // Release both workers simultaneously!
    file_put_contents("$barrierDir/go", '1');

    $results = [];
    foreach (['A', 'B'] as $slot) {
        $stdout = (string)stream_get_contents($pipes[$slot][1]);
        $stderr = (string)stream_get_contents($pipes[$slot][2]);
        fclose($pipes[$slot][1]);
        fclose($pipes[$slot][2]);
        $exitCode = proc_close($procs[$slot]);
        $decoded = json_decode($stdout, true);
        if (!is_array($decoded)) {
            throw new RuntimeException("Worker $slot ($scenario) failed (exit=$exitCode): stdout=$stdout stderr=$stderr");
        }
        $results[$slot] = $decoded;
    }

    @unlink("$barrierDir/ready_A");
    @unlink("$barrierDir/ready_B");
    @unlink("$barrierDir/go");
    @rmdir($barrierDir);

    return $results;
}

$startedTempMysqld = false;
$mysqldProc = null;
try {
    $rootPdo = openMysql(null);
} catch (PDOException $connEx) {
    $mysqldExe = 'C:\\xampp\\mysql\\bin\\mysqld.exe';
    $myIni = 'C:\\xampp\\mysql\\bin\\my.ini';
    if (!is_file($mysqldExe)) {
        throw $connEx;
    }
    echo "Starting temporary local MariaDB ($mysqldExe) for InnoDB concurrency verification...\n";
    $desc = [0 => ['pipe', 'r'], 1 => ['file', 'NUL', 'w'], 2 => ['file', 'NUL', 'w']];
    $cmd = is_file($myIni) ? [$mysqldExe, "--defaults-file=$myIni", '--console'] : [$mysqldExe, '--console'];
    $mysqldProc = proc_open($cmd, $desc, $mPipes, 'C:\\xampp\\mysql\\bin');
    if (isset($mPipes[0]) && is_resource($mPipes[0])) {
        fclose($mPipes[0]);
    }
    $startedTempMysqld = true;

    $rootPdo = null;
    $bootDeadline = microtime(true) + 20.0;
    while (microtime(true) < $bootDeadline) {
        usleep(400000);
        try {
            $rootPdo = openMysql(null);
            break;
        } catch (PDOException) {
            // still booting
        }
    }
    if ($rootPdo === null) {
        throw new RuntimeException('Failed to connect to temporary local MariaDB within 20s');
    }
}

$serverVersion = (string)$rootPdo->query('SELECT VERSION()')->fetchColumn();
echo "Connected to MySQL/MariaDB server: $serverVersion\n";

$rootPdo->exec('DROP DATABASE IF EXISTS ' . TEST_DB_NAME);
$rootPdo->exec('CREATE DATABASE ' . TEST_DB_NAME . ' CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci');

try {
    $pdo = openMysql(TEST_DB_NAME);

    // Load canonical schema.sql into the disposable MySQL/MariaDB database!
    $schemaSql = (string)file_get_contents(dirname(__DIR__) . '/database/schema.sql');
    // Strip single-line SQL comments and any CREATE DATABASE / USE statements so execution stays strictly inside TEST_DB_NAME!
    $cleanLines = [];
    foreach (preg_split('/\R/', $schemaSql) as $ln) {
        if (preg_match('/^\s*--/', $ln)) continue;
        if (preg_match('/^\s*(CREATE\s+DATABASE|USE\s+)/i', $ln)) continue;
        $cleanLines[] = $ln;
    }
    foreach (explode(';', implode("\n", $cleanLines)) as $stmt) {
        $s = trim($stmt);
        if ($s !== '') {
            $pdo->exec($s);
        }
    }

    FinancialEngineService::ensureSeedPolicies($pdo);
    $admin = ['id' => 1, 'name' => 'Admin', 'phone' => '0900000001', 'role' => 'admin', 'status' => 'active'];
    $cust = ['id' => 2, 'name' => 'Customer', 'phone' => '0900000002', 'role' => 'customer', 'status' => 'active'];
    $driver = ['id' => 3, 'name' => 'Driver', 'phone' => '0900000003', 'role' => 'driver', 'status' => 'active'];
    $seller = ['id' => 4, 'name' => 'Seller', 'phone' => '0900000004', 'role' => 'seller', 'status' => 'active'];
    $config = ['delivery_fee' => 15000];

    $pdo->exec("INSERT INTO users (id, firebase_uid, name, phone, role, status) VALUES
        (1, 'u_adm', 'Admin', '0900000001', 'admin', 'active'),
        (2, 'u_cus', 'Customer', '0900000002', 'customer', 'active'),
        (3, 'u_drv', 'Driver', '0900000003', 'driver', 'active'),
        (4, 'u_sel', 'Seller', '0900000004', 'seller', 'active')");
    $pdo->exec("INSERT INTO drivers (id, user_id, work_status) VALUES (1, 3, 'available')");
    $pdo->exec("INSERT INTO merchants (id, owner_user_id, brand_name, status) VALUES (1, 4, 'Quán Test', 'active')");
    $pdo->exec("INSERT INTO stores (id, merchant_id, name, address_line, latitude, longitude, is_open, status) VALUES (1, 1, 'Quán Test Concurrency', '10 Trần Phú', 16.06, 108.22, 1, 'active')");
    $pdo->exec("INSERT INTO store_staff (store_id, user_id, staff_role, is_active) VALUES (1, 4, 'owner', 1)");
    $pdo->exec("INSERT INTO dishes (id, store_id, name, price, is_available) VALUES (101, 1, 'Cơm Gà', 50000, 1)");

    // Activate FH_STD_2026_V1 (10% commission, 2.000đ service fee, 85% driver payout)
    $polId = (int)$pdo->query("SELECT id FROM fee_policy_versions WHERE policy_code = 'FH_STD_2026_V1'")->fetchColumn();
    AdminFinanceService::activateFeePolicy($pdo, $admin, $polId, ['reason' => 'Kích hoạt kiểm thử đồng thời MySQL']);

    // Create an order in SHIPPING state and run Race 18.4: Two concurrent COMPLETED transitions!
    $ord = OrderDomainService::createOrder($pdo, $config, $cust, [
        'idempotencyKey' => 'idem_mysql_race_ord1',
        'restaurantId' => 1,
        'customerName' => 'Customer',
        'customerPhone' => '0900000002',
        'customerAddress' => '20 Lê Lợi',
        'customerLat' => 16.07,
        'customerLng' => 108.22,
        'paymentMethod' => 'CASH',
        'items' => [['dishId' => 101, 'quantity' => 2]], // 100.000 items -> 10k comm, 90k merchant payable; 15k ship, 2k svc -> 117k COD!
    ]);
    $orderId = (int)$ord['id'];
    OrderLifecycleService::transitionOrder($pdo, $config, $seller, $orderId, ['status' => 'PROCESSING']);
    OrderLifecycleService::transitionOrder($pdo, $config, $seller, $orderId, ['status' => 'ACCEPTED']);
    OrderLifecycleService::acceptDelivery($pdo, $config, $driver, $orderId);
    OrderLifecycleService::transitionOrder($pdo, $config, $driver, $orderId, ['status' => 'SHIPPING']);
    $pdo->prepare("UPDATE deliveries SET otp_hash = NULL WHERE order_id = ?")->execute([$orderId]);

    $raceComplete = runTwoWorkers('complete_order_race', $orderId);
    ok($raceComplete['A']['ok'] === true && $raceComplete['B']['ok'] === true, 'Race 18.4: Both concurrent completion calls returned cleanly without error');
    $commCount = (int)$pdo->query("SELECT COUNT(*) FROM platform_financial_entries WHERE order_id = $orderId AND entry_category = 'merchant_commission_rev'")->fetchColumn();
    $merchRecCount = (int)$pdo->query("SELECT COUNT(*) FROM merchant_ledger_entries WHERE order_id = $orderId AND entry_type = 'order_receivable'")->fetchColumn();
    $drvEarnCount = (int)$pdo->query("SELECT COUNT(*) FROM driver_ledger_entries WHERE order_id = $orderId AND entry_type = 'delivery_earning'")->fetchColumn();
    $trips = (int)$pdo->query("SELECT completed_trips FROM drivers WHERE id = 1")->fetchColumn();
    ok($commCount === 1 && $merchRecCount === 1 && $drvEarnCount === 1 && $trips === 1, 'Race 18.4: Concurrent order completion recognized revenue, merchant receivable, driver earning & trip count ONCE ONLY');

    // Close merchant settlement period (`net_payable_vnd == 90.000`). First pay `30.000` so `remaining_payable_vnd == 60.000`.
    $closed = MerchantSettlementService::createOrCloseSettlementPeriod($pdo, $admin, ['storeId' => 1, 'note' => 'Close for concurrency test']);
    $periodId = (int)$closed['periodId'];
    ok((int)$closed['netPayableVnd'] === 90000, 'Store 1 net payable == 90.000 before payout race');
    MerchantSettlementService::recordOrReverseMerchantPayout($pdo, $admin, $periodId, [
        'idempotencyKey' => 'mpay_seed_30k',
        'amountVnd' => 30000,
        'referenceCode' => 'UNC_SEED_30K',
        'note' => 'Seed 30k leaving 60k remaining',
    ]);

    // Race 18.1: Two workers simultaneously attempt to pay `50.000` each when only `60.000` remains!
    $raceOverpay = runTwoWorkers('payout_overpay', $periodId);
    $succCount = ($raceOverpay['A']['ok'] ? 1 : 0) + ($raceOverpay['B']['ok'] ? 1 : 0);
    $failCodes = array_values(array_filter([
        $raceOverpay['A']['code'] ?? null,
        $raceOverpay['B']['code'] ?? null,
    ]));
    ok($succCount === 1 && $failCodes === ['PAYOUT_EXCEEDS_REMAINING'], 'Race 18.1: InnoDB row lock let exactly 1 payout of 50k win and blocked the concurrent 50k with PAYOUT_EXCEEDS_REMAINING');

    $perAfter181 = $pdo->query("SELECT paid_amount_vnd, remaining_payable_vnd, status FROM merchant_settlement_periods WHERE id = $periodId")->fetch();
    ok((int)$perAfter181['paid_amount_vnd'] === 80000 && (int)$perAfter181['remaining_payable_vnd'] === 10000 && $perAfter181['status'] === 'partially_paid', 'Race 18.1: Period balance exact (paid=80k, remaining=10k)');

    // Race 18.2: Two workers simultaneously send the EXACT SAME `idempotencyKey` for the remaining `10.000`!
    $raceSameIdem = runTwoWorkers('payout_same_idem', $periodId);
    ok($raceSameIdem['A']['ok'] === true && $raceSameIdem['B']['ok'] === true, 'Race 18.2: Both concurrent same-idempotencyKey payouts returned 200 OK');
    $perAfter182 = $pdo->query("SELECT paid_amount_vnd, remaining_payable_vnd, status FROM merchant_settlement_periods WHERE id = $periodId")->fetch();
    $payoutRowsSameIdem = (int)$pdo->query("SELECT COUNT(*) FROM merchant_payouts WHERE idempotency_key = 'mpay_shared_idem_key'")->fetchColumn();
    ok((int)$perAfter182['paid_amount_vnd'] === 90000 && (int)$perAfter182['remaining_payable_vnd'] === 0 && $perAfter182['status'] === 'paid' && $payoutRowsSameIdem === 1, 'Race 18.2: Concurrent duplicate idempotencyKey inserted 1 row and paid 10k ONCE ONLY');

    // Race 18.3: Driver 1 has `117.000` COD debt (`100k` food + `15k` ship + `2k` service fee).
    // First remit `17.000` so `100.000` COD remains; then two workers simultaneously remit `80.000` each!
    ShipperLedgerService::recordAdminReconciliation($pdo, $admin, [
        'idempotencyKey' => 'drv_seed_17k',
        'driverId' => 1,
        'action' => 'remit_cod',
        'amount' => 17000,
        'referenceCode' => 'PT_SEED_17K',
        'note' => 'Seed 17k leaving 100k COD',
    ]);
    $raceDrv = runTwoWorkers('driver_remit_overpay', 1);
    $drvSuccCount = ($raceDrv['A']['ok'] ? 1 : 0) + ($raceDrv['B']['ok'] ? 1 : 0);
    $drvFailCodes = array_values(array_filter([
        $raceDrv['A']['code'] ?? null,
        $raceDrv['B']['code'] ?? null,
    ]));
    ok($drvSuccCount === 1 && $drvFailCodes === ['OVERPAYMENT_BLOCKED'], 'Race 18.3: Drivers row lock let 1 COD remittance of 80k win and blocked the concurrent 80k with OVERPAYMENT_BLOCKED');

    $drvAfter183 = ShipperLedgerService::getDriverLedgerReport($pdo, $admin, 1);
    ok((int)round($drvAfter183['summary']['driverPayableToPlatform']) === 20000, 'Race 18.3: Remaining COD debt is exact 20.000đ');

    echo "ALL_MYSQL_CONCURRENCY_TESTS_PASSED: $passed assertions on $serverVersion\n";
} finally {
    try {
        $rootPdo->exec('DROP DATABASE IF EXISTS ' . TEST_DB_NAME);
    } catch (Throwable) {}
    if ($startedTempMysqld) {
        $mysqlAdmin = 'C:\\xampp\\mysql\\bin\\mysqladmin.exe';
        if (is_file($mysqlAdmin)) {
            @exec('"' . $mysqlAdmin . '" -h 127.0.0.1 -P 3306 -u root shutdown');
        }
        if (is_resource($mysqldProc)) {
            @proc_close($mysqldProc);
        }
        echo "Stopped temporary local MariaDB cleanly.\n";
    }
}

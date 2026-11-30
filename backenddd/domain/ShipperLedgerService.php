<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';

/**
 * Stage 6 (8.2 & 8.3) Service:
 * - Separates air distance (Haversine), road distance / ETA (cached & fallback-safe), and locked order delivery fee.
 * - Separates Customer Shipping Fee, Shipper Net Earning, COD Cash Collected, Driver Payable (COD to remit),
 *   Platform Payable (unsettled shipper earnings), Adjustments, and Settlement Periods.
 * - Idempotent ledger recording (`UNIQUE(order_id, entry_type)`) so repeated completion/events never double-credit.
 * - Optional Delivery OTP generation, hashed storage (never logged in plaintext), attempt cap, expiry, and audited override.
 */
final class ShipperLedgerService {
    public const DEFAULT_DRIVER_EARNING_RATE = 0.85; // 85% to shipper, 15% platform fee
    public const OTP_MAX_ATTEMPTS = 5;
    public const OTP_TTL_SECONDS = 21600; // 6 hours

    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    public static function calculateDriverEarning(float $shippingFeeCustomerPaid, array $config = []): float {
        $rate = isset($config['driver_earning_rate']) && is_numeric($config['driver_earning_rate'])
            ? max(0.0, min(1.0, (float)$config['driver_earning_rate']))
            : self::DEFAULT_DRIVER_EARNING_RATE;
        return round(max(0.0, $shippingFeeCustomerPaid) * $rate, 2);
    }

    /**
     * Stage 6.2: Distinguish Haversine air distance, road distance, and ETA with local cache & deterministic fallback.
     * Never depends on public demo OSRM as a production SLA, never calls paid APIs, and NEVER mutates locked `delivery_fee`.
     */
    public static function estimateRouteAndEta(
        ?float $storeLat,
        ?float $storeLng,
        ?float $custLat,
        ?float $custLng,
        ?int $prepMinutes = 20,
        array $config = []
    ): array {
        $airKm = function_exists('foodhubDistanceKm')
            ? foodhubDistanceKm($storeLat, $storeLng, $custLat, $custLng)
            : self::haversineKm($storeLat, $storeLng, $custLat, $custLng);

        $prep = max(10, min(90, $prepMinutes ?? 20));
        if ($airKm === null) {
            return [
                'airDistanceKm' => null,
                'roadDistanceKm' => null,
                'estimatedMinutes' => $prep + 15,
                'etaSource' => 'default_prep_buffer',
            ];
        }

        $roadKm = round(max($airKm, $airKm * 1.28), 2);
        $travelMins = max(5, (int)ceil(($roadKm / 24.0) * 60.0)); // ~24 km/h urban motorbike average
        $source = 'haversine_road_factor';

        // Optional OSRM lookup ONLY when explicitly enabled in config (disabled by default so public demo OSRM is never a production dependency)
        if (!empty($config['routing']['osrm_base_url'])) {
            $cacheKey = sprintf(
                'route-%.4f-%.4f-%.4f-%.4f.json',
                round((float)$storeLat, 4),
                round((float)$storeLng, 4),
                round((float)$custLat, 4),
                round((float)$custLng, 4)
            );
            $cached = function_exists('foodhubReadJsonCache') ? foodhubReadJsonCache($cacheKey, 86400) : null;
            if (is_array($cached) && isset($cached['roadDistanceKm'], $cached['travelMinutes'])) {
                $roadKm = (float)$cached['roadDistanceKm'];
                $travelMins = (int)$cached['travelMinutes'];
                $source = 'osrm_cache';
            } else {
                $base = rtrim((string)$config['routing']['osrm_base_url'], '/');
                $url = sprintf('%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=false', $base, $storeLng, $storeLat, $custLng, $custLat);
                $ctx = stream_context_create(['http' => ['method' => 'GET', 'timeout' => 2.5, 'ignore_errors' => true]]);
                $raw = @file_get_contents($url, false, $ctx);
                $json = $raw ? json_decode($raw, true) : null;
                $route0 = $json['routes'][0] ?? null;
                if (is_array($route0) && isset($route0['distance'], $route0['duration'])) {
                    $roadKm = round(((float)$route0['distance']) / 1000.0, 2);
                    $travelMins = max(4, (int)ceil(((float)$route0['duration']) / 60.0));
                    $source = 'osrm_live';
                    if (function_exists('foodhubWriteJsonCache')) {
                        foodhubWriteJsonCache($cacheKey, ['roadDistanceKm' => $roadKm, 'travelMinutes' => $travelMins]);
                    }
                }
            }
        }

        return [
            'airDistanceKm' => $airKm,
            'roadDistanceKm' => $roadKm,
            'estimatedMinutes' => $prep + $travelMins,
            'etaSource' => $source,
        ];
    }

    private static function haversineKm(?float $lat1, ?float $lng1, ?float $lat2, ?float $lng2): ?float {
        if ($lat1 === null || $lng1 === null || $lat2 === null || $lng2 === null) return null;
        if (($lat1 == 0.0 && $lng1 == 0.0) || ($lat2 == 0.0 && $lng2 == 0.0)) return null;
        $dLat = deg2rad($lat2 - $lat1);
        $dLng = deg2rad($lng2 - $lng1);
        $a = sin($dLat / 2) ** 2 + cos(deg2rad($lat1)) * cos(deg2rad($lat2)) * sin($dLng / 2) ** 2;
        return round(6371.0 * 2 * atan2(sqrt($a), sqrt(max(0.0, 1.0 - $a))), 2);
    }

    /**
     * Record Shipper Earnings and COD Cash-Collected entries idempotently inside the order completion transaction.
     */
    public static function recordOrderCompletedOnce(
        PDO $pdo,
        array $config,
        int $orderId,
        int $driverId,
        string $orderCode,
        float $shippingFeeCustomerPaid,
        float $totalOrderAmount,
        string $paymentMethod,
        ?int $actorUserId = null,
        ?int $nowTs = null,
        ?float $lockedDriverEarningOverride = null
    ): array {
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $driverEarning = $lockedDriverEarningOverride !== null
            ? round(max(0.0, $lockedDriverEarningOverride), 2)
            : self::calculateDriverEarning($shippingFeeCustomerPaid, $config);
        $isCod = strtolower($paymentMethod) === 'cash';
        $codCollected = $isCod ? round(max(0.0, $totalOrderAmount), 2) : 0.0;

        // Always update `deliveries.driver_earning` if present
        if (SchemaInspector::hasColumn($pdo, 'deliveries', 'driver_earning')) {
            $pdo->prepare('UPDATE deliveries SET driver_earning = ? WHERE order_id = ?')
                ->execute([$driverEarning, $orderId]);
        }

        if (!SchemaInspector::hasTable($pdo, 'driver_ledger_entries') || $driverId <= 0) {
            return [
                'recorded' => false,
                'driverEarning' => $driverEarning,
                'codCollected' => $codCollected,
            ];
        }

        // Check idempotency via (order_id, entry_type)
        $chk = $pdo->prepare("SELECT id FROM driver_ledger_entries WHERE order_id = ? AND entry_type = 'delivery_earning' LIMIT 1");
        $chk->execute([$orderId]);
        if ($chk->fetchColumn()) {
            return [
                'recorded' => false,
                'duplicate' => true,
                'driverEarning' => $driverEarning,
                'codCollected' => $codCollected,
            ];
        }

        $periodId = self::getOrCreateOpenSettlementPeriod($pdo, $driverId, $now);

        // 1. Record net delivery earning (Platform owes Driver)
        $pdo->prepare(
            'INSERT INTO driver_ledger_entries
             (driver_id, order_id, settlement_period_id, entry_type, shipping_fee_paid_by_customer,
              driver_earning_amount, cod_collected_amount, driver_payable_delta, platform_payable_delta,
              description, created_by_user_id, created_at)
             VALUES (?, ?, ?, \'delivery_earning\', ?, ?, 0, 0, ?, ?, ?, ?)'
        )->execute([
            $driverId,
            $orderId,
            $periodId,
            round($shippingFeeCustomerPaid, 2),
            $driverEarning,
            $driverEarning,
            'Thu nhập chuyến giao đơn #' . $orderCode,
            $actorUserId,
            $nowStr,
        ]);

        // 2. Record COD cash collected (Driver holds cash & owes Platform/Store settlement)
        if ($isCod && $codCollected > 0) {
            $pdo->prepare(
                'INSERT INTO driver_ledger_entries
                 (driver_id, order_id, settlement_period_id, entry_type, shipping_fee_paid_by_customer,
                  driver_earning_amount, cod_collected_amount, driver_payable_delta, platform_payable_delta,
                  description, created_by_user_id, created_at)
                 VALUES (?, ?, ?, \'cod_collected\', 0, 0, ?, ?, 0, ?, ?, ?)'
            )->execute([
                $driverId,
                $orderId,
                $periodId,
                $codCollected,
                $codCollected,
                'Thu hộ tiền mặt COD đơn #' . $orderCode,
                $actorUserId,
                $nowStr,
            ]);
        }

        if ($periodId !== null) {
            self::recomputeSettlementPeriod($pdo, $periodId, $nowStr);
        }

        return [
            'recorded' => true,
            'driverEarning' => $driverEarning,
            'codCollected' => $codCollected,
        ];
    }

    private static function getOrCreateOpenSettlementPeriod(PDO $pdo, int $driverId, int $nowTs): ?int {
        if (!SchemaInspector::hasTable($pdo, 'settlement_periods')) {
            return null;
        }
        $periodCode = date('o-\WW', $nowTs); // ISO week, e.g. 2026-W48
        $find = $pdo->prepare('SELECT id, status FROM settlement_periods WHERE driver_id = ? AND period_code = ? LIMIT 1');
        $find->execute([$driverId, $periodCode]);
        $row = $find->fetch(PDO::FETCH_ASSOC);
        if ($row) {
            if ($row['status'] === 'open') {
                return (int)$row['id'];
            }
            $periodCode .= '-R' . date('dHi', $nowTs);
        }

        $mondayTs = strtotime('monday this week', $nowTs) ?: $nowTs;
        $sundayTs = strtotime('sunday this week 23:59:59', $nowTs) ?: ($nowTs + 6 * 86400);
        $nowStr = self::nowStr($nowTs);

        $pdo->prepare(
            'INSERT INTO settlement_periods
             (driver_id, period_code, period_start, period_end, status, created_at, updated_at)
             VALUES (?, ?, ?, ?, \'open\', ?, ?)'
        )->execute([
            $driverId,
            $periodCode,
            date('Y-m-d 00:00:00', $mondayTs),
            date('Y-m-d 23:59:59', $sundayTs),
            $nowStr,
            $nowStr,
        ]);
        return (int)$pdo->lastInsertId();
    }

    private static function recomputeSettlementPeriod(PDO $pdo, int $periodId, string $nowStr): void {
        $agg = $pdo->prepare(
            "SELECT
                COALESCE(SUM(shipping_fee_paid_by_customer), 0) AS gross_fee,
                COALESCE(SUM(driver_earning_amount), 0) AS driver_earn,
                COALESCE(SUM(CASE WHEN entry_type = 'cod_collected' THEN cod_collected_amount ELSE 0 END), 0) AS cod_col,
                COALESCE(SUM(CASE WHEN entry_type = 'cod_remittance' THEN ABS(driver_payable_delta) ELSE 0 END), 0) AS cod_remit,
                COALESCE(SUM(platform_payable_delta), 0) AS plat_payable,
                COALESCE(SUM(driver_payable_delta), 0) AS drv_payable,
                COALESCE(SUM(CASE WHEN entry_type = 'adjustment' THEN platform_payable_delta - driver_payable_delta ELSE 0 END), 0) AS adj
             FROM driver_ledger_entries
             WHERE settlement_period_id = ?"
        );
        $agg->execute([$periodId]);
        $totals = $agg->fetch(PDO::FETCH_ASSOC) ?: [];
        $pdo->prepare(
            'UPDATE settlement_periods
             SET gross_shipping_fee = ?, driver_earning = ?, cod_collected = ?, cod_remitted = ?,
                 platform_payable = ?, driver_payable = ?, adjustment_amount = ?, updated_at = ?
             WHERE id = ?'
        )->execute([
            round((float)($totals['gross_fee'] ?? 0), 2),
            round((float)($totals['driver_earn'] ?? 0), 2),
            round((float)($totals['cod_col'] ?? 0), 2),
            round((float)($totals['cod_remit'] ?? 0), 2),
            round(max(0.0, (float)($totals['plat_payable'] ?? 0)), 2),
            round(max(0.0, (float)($totals['drv_payable'] ?? 0)), 2),
            round((float)($totals['adj'] ?? 0), 2),
            $nowStr,
            $periodId,
        ]);
    }

    /**
     * Get comprehensive financial & COD reconciliation summary for Shipper or Admin.
     */
    public static function getDriverLedgerReport(PDO $pdo, array $viewer, ?int $targetDriverId = null, array $config = []): array {
        $isAdmin = ($viewer['role'] ?? '') === 'admin';
        if (!$isAdmin && ($viewer['role'] ?? '') !== 'driver') {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Chỉ tài khoản shipper hoặc quản trị viên được xem sổ đối soát giao hàng.');
        }

        if (!$isAdmin) {
            $dStmt = $pdo->prepare('SELECT id, completed_trips FROM drivers WHERE user_id = ? LIMIT 1');
            $dStmt->execute([(int)$viewer['id']]);
            $drv = $dStmt->fetch(PDO::FETCH_ASSOC);
            if (!$drv) {
                return [
                    'summary' => [
                        'completedTrips' => 0,
                        'shippingFeeCustomerPaid' => 0.0,
                        'driverEarning' => 0.0,
                        'codCollected' => 0.0,
                        'codRemitted' => 0.0,
                        'driverPayableToPlatform' => 0.0,
                        'platformPayableToDriver' => 0.0,
                        'adjustments' => 0.0,
                        'netBalance' => 0.0,
                    ],
                    'entries' => [],
                    'settlementPeriods' => [],
                ];
            }
            $driverId = (int)$drv['id'];
        } else {
            $driverId = (int)($targetDriverId ?? 0);
        }

        if (!SchemaInspector::hasTable($pdo, 'driver_ledger_entries')) {
            // Fallback computed directly from completed orders/deliveries when migration hasn't been run yet
            $where = $driverId > 0 ? "WHERE o.status = 'completed' AND de.driver_id = ?" : "WHERE o.status = 'completed' AND de.driver_id IS NOT NULL";
            $stmt = $pdo->prepare(
                "SELECT COUNT(*) AS cnt,
                        COALESCE(SUM(o.delivery_fee), 0) AS gross_fee,
                        COALESCE(SUM(CASE WHEN de.driver_earning > 0 THEN de.driver_earning ELSE o.delivery_fee * 0.85 END), 0) AS earn,
                        COALESCE(SUM(CASE WHEN o.payment_method = 'cash' THEN o.total_amount ELSE 0 END), 0) AS cod
                 FROM orders o
                 JOIN deliveries de ON de.order_id = o.id
                 $where"
            );
            $stmt->execute($driverId > 0 ? [$driverId] : []);
            $agg = $stmt->fetch(PDO::FETCH_ASSOC) ?: [];
            $earn = round((float)($agg['earn'] ?? 0), 2);
            $cod = round((float)($agg['cod'] ?? 0), 2);
            return [
                'summary' => [
                    'completedTrips' => (int)($agg['cnt'] ?? 0),
                    'shippingFeeCustomerPaid' => round((float)($agg['gross_fee'] ?? 0), 2),
                    'driverEarning' => $earn,
                    'codCollected' => $cod,
                    'codRemitted' => 0.0,
                    'driverPayableToPlatform' => $cod,
                    'platformPayableToDriver' => $earn,
                    'adjustments' => 0.0,
                    'netBalance' => round($earn - $cod, 2),
                ],
                'entries' => [],
                'settlementPeriods' => [],
            ];
        }

        $whereClause = $driverId > 0 ? 'WHERE le.driver_id = ?' : '';
        $params = $driverId > 0 ? [$driverId] : [];

        $sumStmt = $pdo->prepare(
            "SELECT
                COUNT(CASE WHEN le.entry_type = 'delivery_earning' THEN 1 END) AS trips,
                COALESCE(SUM(le.shipping_fee_paid_by_customer), 0) AS gross_fee,
                COALESCE(SUM(le.driver_earning_amount), 0) AS earn,
                COALESCE(SUM(CASE WHEN le.entry_type = 'cod_collected' THEN le.cod_collected_amount ELSE 0 END), 0) AS cod_col,
                COALESCE(SUM(CASE WHEN le.entry_type = 'cod_remittance' THEN ABS(le.driver_payable_delta) ELSE 0 END), 0) AS cod_remit,
                COALESCE(SUM(le.driver_payable_delta), 0) AS drv_payable,
                COALESCE(SUM(le.platform_payable_delta), 0) AS plat_payable,
                COALESCE(SUM(CASE WHEN le.entry_type = 'adjustment' THEN le.platform_payable_delta - le.driver_payable_delta ELSE 0 END), 0) AS adj
             FROM driver_ledger_entries le
             $whereClause"
        );
        $sumStmt->execute($params);
        $s = $sumStmt->fetch(PDO::FETCH_ASSOC) ?: [];

        $drvPayable = round(max(0.0, (float)($s['drv_payable'] ?? 0)), 2);
        $platPayable = round(max(0.0, (float)($s['plat_payable'] ?? 0)), 2);

        $eStmt = $pdo->prepare(
            "SELECT le.*, o.code AS order_code
             FROM driver_ledger_entries le
             LEFT JOIN orders o ON o.id = le.order_id
             $whereClause
             ORDER BY le.created_at DESC, le.id DESC
             LIMIT 100"
        );
        $eStmt->execute($params);
        $entries = [];
        foreach ($eStmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $entries[] = [
                'id' => (string)$r['id'],
                'driverId' => (string)$r['driver_id'],
                'orderId' => $r['order_id'] !== null ? (string)$r['order_id'] : null,
                'orderCode' => $r['order_code'] ?? null,
                'entryType' => strtoupper((string)$r['entry_type']),
                'shippingFeeCustomerPaid' => (float)$r['shipping_fee_paid_by_customer'],
                'driverEarningAmount' => (float)$r['driver_earning_amount'],
                'codCollectedAmount' => (float)$r['cod_collected_amount'],
                'driverPayableDelta' => (float)$r['driver_payable_delta'],
                'platformPayableDelta' => (float)$r['platform_payable_delta'],
                'description' => (string)$r['description'],
                'referenceCode' => $r['reference_code'] ?? null,
                'createdAt' => (string)$r['created_at'],
            ];
        }

        $periods = [];
        if (SchemaInspector::hasTable($pdo, 'settlement_periods')) {
            $pWhere = $driverId > 0 ? 'WHERE sp.driver_id = ?' : '';
            $pStmt = $pdo->prepare(
                "SELECT sp.*, u.name AS driver_name
                 FROM settlement_periods sp
                 JOIN drivers d ON d.id = sp.driver_id
                 JOIN users u ON u.id = d.user_id
                 $pWhere
                 ORDER BY sp.created_at DESC, sp.id DESC
                 LIMIT 50"
            );
            $pStmt->execute($params);
            foreach ($pStmt->fetchAll(PDO::FETCH_ASSOC) as $p) {
                $periods[] = [
                    'id' => (string)$p['id'],
                    'driverId' => (string)$p['driver_id'],
                    'driverName' => (string)$p['driver_name'],
                    'periodCode' => (string)$p['period_code'],
                    'periodStart' => (string)$p['period_start'],
                    'periodEnd' => (string)$p['period_end'],
                    'grossShippingFee' => (float)$p['gross_shipping_fee'],
                    'driverEarning' => (float)$p['driver_earning'],
                    'codCollected' => (float)$p['cod_collected'],
                    'codRemitted' => (float)$p['cod_remitted'],
                    'platformPayable' => (float)$p['platform_payable'],
                    'driverPayable' => (float)$p['driver_payable'],
                    'adjustmentAmount' => (float)$p['adjustment_amount'],
                    'status' => strtoupper((string)$p['status']),
                    'settlementReference' => $p['settlement_reference'] ?? null,
                    'note' => $p['note'] ?? null,
                    'settledAt' => $p['settled_at'] ?? null,
                ];
            }
        }

        return [
            'summary' => [
                'completedTrips' => (int)($s['trips'] ?? 0),
                'shippingFeeCustomerPaid' => round((float)($s['gross_fee'] ?? 0), 2),
                'driverEarning' => round((float)($s['earn'] ?? 0), 2),
                'codCollected' => round((float)($s['cod_col'] ?? 0), 2),
                'codRemitted' => round((float)($s['cod_remit'] ?? 0), 2),
                'driverPayableToPlatform' => $drvPayable,
                'platformPayableToDriver' => $platPayable,
                'adjustments' => round((float)($s['adj'] ?? 0), 2),
                'netBalance' => round($platPayable - $drvPayable, 2),
            ],
            'entries' => $entries,
            'settlementPeriods' => $periods,
        ];
    }

    /**
     * Admin records COD remittance, platform payout, manual adjustment, OR linked reversal with:
     * - DB-backed `idempotency_key` (`UNIQUE`) + `payload_hash` (200 replay on same payload, 409 on payload mismatch).
     * - Row lock on `drivers` (`FOR UPDATE`) to serialize concurrent requests & validate outstanding balances.
     * - Overpayment/over-remittance protection (`409 OVERPAYMENT_BLOCKED` unless `allowOverpaymentCredit = true`).
     * - Linked reversal (`entryType = 'reversal'`, `reversalOfEntryId`, `UNIQUE(reversal_of_entry_id)`) without deleting history.
     * - Synchronized cash-flow / shipper-incentive entries in `platform_financial_entries` + `financial_audit_logs`.
     */
    public static function recordAdminReconciliation(PDO $pdo, array $actor, array $input, ?int $nowTs = null): array {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được phép ghi nhận đối soát hoặc điều chỉnh công nợ shipper.');
        }
        if (!SchemaInspector::hasTable($pdo, 'driver_ledger_entries')) {
            throw new FoodHubDomainException(503, 'LEDGER_SCHEMA_MISSING', 'Bảng sổ đối soát chưa sẵn sàng trên cơ sở dữ liệu.');
        }

        $driverId = (int)($input['driverId'] ?? 0);
        $rawType = strtolower(trim((string)($input['entryType'] ?? $input['action'] ?? '')));
        $entryType = match ($rawType) {
            'remit_cod', 'cod_remittance' => 'cod_remittance',
            'payout_driver', 'platform_payout' => 'platform_payout',
            'incentive', 'adjustment' => 'adjustment',
            'reversal', 'reverse' => 'reversal',
            default => $rawType,
        };
        $amountVnd = isset($input['amountVnd']) ? (int)$input['amountVnd'] : (int)round((float)($input['amount'] ?? 0));
        $amount = (float)$amountVnd;
        $reference = mb_substr(trim((string)($input['referenceCode'] ?? '')), 0, 160, 'UTF-8');
        $description = mb_substr(trim((string)($input['description'] ?? $input['note'] ?? '')), 0, 500, 'UTF-8');
        $direction = strtolower((string)($input['direction'] ?? ($rawType === 'incentive' ? 'credit_driver' : 'credit_driver')));
        $allowOverpay = !empty($input['allowOverpaymentCredit']);
        $reversalOfId = isset($input['reversalOfEntryId']) && is_numeric($input['reversalOfEntryId']) ? (int)$input['reversalOfEntryId'] : null;

        $hasIdemCol = SchemaInspector::hasColumn($pdo, 'driver_ledger_entries', 'idempotency_key');
        $idemKey = trim((string)($input['idempotencyKey'] ?? ($_SERVER['HTTP_IDEMPOTENCY_KEY'] ?? '')));
        if ($hasIdemCol && ($idemKey === '' || strlen($idemKey) > 120)) {
            throw new FoodHubDomainException(422, 'IDEMPOTENCY_KEY_REQUIRED', 'Bút toán đối soát shipper bắt buộc có khóa idempotencyKey hợp lệ.');
        }

        if ($driverId <= 0 || mb_strlen($description) < 4) {
            throw new FoodHubDomainException(422, 'INVALID_RECONCILIATION', 'Vui lòng cung cấp driverId và mô tả đối soát (tối thiểu 4 ký tự).');
        }
        if (!in_array($entryType, ['cod_remittance', 'platform_payout', 'adjustment', 'reversal'], true)) {
            throw new FoodHubDomainException(422, 'INVALID_ENTRY_TYPE', 'Loại bút toán chỉ nhận cod_remittance, platform_payout, adjustment hoặc reversal.');
        }
        if ($entryType !== 'reversal' && $amountVnd <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_AMOUNT', 'Số tiền bút toán đối soát phải là số nguyên dương (VND).');
        }
        if (in_array($entryType, ['cod_remittance', 'platform_payout'], true) && mb_strlen($reference) < 3) {
            throw new FoodHubDomainException(422, 'REFERENCE_REQUIRED', 'Bút toán nộp COD hoặc chi trả thu nhập cần có mã tham chiếu giao dịch.');
        }

        $payloadHash = hash('sha256', json_encode([
            'driverId' => $driverId,
            'entryType' => $entryType,
            'amountVnd' => $amountVnd,
            'direction' => $direction,
            'reversalOfEntryId' => $reversalOfId,
            'referenceCode' => $reference,
        ], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES));

        if ($hasIdemCol && $idemKey !== '') {
            $chkIdem = $pdo->prepare('SELECT * FROM driver_ledger_entries WHERE idempotency_key = ? LIMIT 1');
            $chkIdem->execute([$idemKey]);
            $existing = $chkIdem->fetch(PDO::FETCH_ASSOC);
            if ($existing) {
                if ((string)($existing['payload_hash'] ?? '') !== $payloadHash) {
                    throw new FoodHubDomainException(409, 'IDEMPOTENCY_PAYLOAD_MISMATCH', 'Khóa idempotencyKey đã được gắn với một bút toán đối soát shipper khác.');
                }
                return [
                    'ok' => true,
                    'id' => (string)$existing['id'],
                    'idempotentReplay' => true,
                ];
            }
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $pdo->beginTransaction();
        try {
            // 1. Lock driver row FIRST so concurrent remittances/payouts serialize strictly!
            $drvLock = $pdo->prepare('SELECT id FROM drivers WHERE id = ?' . $lock);
            $drvLock->execute([$driverId]);
            if (!$drvLock->fetchColumn()) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'DRIVER_NOT_FOUND', 'Không tìm thấy hồ sơ tài xế.');
            }

            // Re-check idempotency_key AFTER acquiring driver FOR UPDATE lock!
            if ($hasIdemCol && $idemKey !== '') {
                $chkIdemLocked = $pdo->prepare('SELECT * FROM driver_ledger_entries WHERE idempotency_key = ? LIMIT 1');
                $chkIdemLocked->execute([$idemKey]);
                $lockedExisting = $chkIdemLocked->fetch(PDO::FETCH_ASSOC);
                if ($lockedExisting) {
                    $pdo->rollBack();
                    if ((string)($lockedExisting['payload_hash'] ?? '') !== $payloadHash) {
                        throw new FoodHubDomainException(409, 'IDEMPOTENCY_PAYLOAD_MISMATCH', 'Khóa idempotencyKey đã được gắn với một bút toán đối soát shipper khác.');
                    }
                    return [
                        'ok' => true,
                        'id' => (string)$lockedExisting['id'],
                        'idempotentReplay' => true,
                    ];
                }
            }

            // 2. Compute current locked balances
            $balStmt = $pdo->prepare(
                'SELECT COALESCE(SUM(driver_payable_delta), 0) AS drv_payable,
                        COALESCE(SUM(platform_payable_delta), 0) AS plat_payable
                 FROM driver_ledger_entries
                 WHERE driver_id = ?'
            );
            $balStmt->execute([$driverId]);
            $bal = $balStmt->fetch(PDO::FETCH_ASSOC) ?: ['drv_payable' => 0, 'plat_payable' => 0];
            $curDrvPayableVnd = (int)round((float)$bal['drv_payable']);
            $curPlatPayableVnd = (int)round((float)$bal['plat_payable']);

            $drvDelta = 0.0;
            $platDelta = 0.0;
            $origRow = null;

            if ($entryType === 'reversal') {
                if ($reversalOfId === null || $reversalOfId <= 0) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(422, 'MISSING_REVERSAL_TARGET', 'Vui lòng cung cấp reversalOfEntryId của bút toán gốc cần đảo.');
                }
                $origStmt = $pdo->prepare('SELECT * FROM driver_ledger_entries WHERE id = ? AND driver_id = ?' . $lock);
                $origStmt->execute([$reversalOfId, $driverId]);
                $origRow = $origStmt->fetch(PDO::FETCH_ASSOC);
                if (!$origRow || in_array($origRow['entry_type'], ['delivery_earning', 'cod_collected', 'reversal'], true)) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(422, 'INVALID_REVERSAL_TARGET', 'Chỉ được phép đảo các bút toán thủ công (cod_remittance, platform_payout, adjustment) chưa bị đảo.');
                }
                if (SchemaInspector::hasColumn($pdo, 'driver_ledger_entries', 'reversal_of_entry_id')) {
                    $dupRev = $pdo->prepare('SELECT id FROM driver_ledger_entries WHERE reversal_of_entry_id = ? LIMIT 1');
                    $dupRev->execute([$reversalOfId]);
                    if ($dupRev->fetchColumn()) {
                        $pdo->rollBack();
                        throw new FoodHubDomainException(409, 'ENTRY_ALREADY_REVERSED', 'Bút toán đối soát này đã được đảo trước đó.');
                    }
                }
                $drvDelta = -((float)$origRow['driver_payable_delta']);
                $platDelta = -((float)$origRow['platform_payable_delta']);
            } elseif ($entryType === 'cod_remittance') {
                if (!$allowOverpay && $amountVnd > max(0, $curDrvPayableVnd)) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(
                        409,
                        'OVERPAYMENT_BLOCKED',
                        'Số tiền nộp COD (' . number_format($amountVnd, 0, ',', '.') . 'đ) vượt quá công nợ COD hiện tại của shipper (' . number_format(max(0, $curDrvPayableVnd), 0, ',', '.') . 'đ).'
                    );
                }
                $drvDelta = -$amount;
            } elseif ($entryType === 'platform_payout') {
                if (!$allowOverpay && $amountVnd > max(0, $curPlatPayableVnd)) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(
                        409,
                        'OVERPAYMENT_BLOCKED',
                        'Số tiền chi trả (' . number_format($amountVnd, 0, ',', '.') . 'đ) vượt quá số dư thu nhập chưa thanh toán của shipper (' . number_format(max(0, $curPlatPayableVnd), 0, ',', '.') . 'đ).'
                    );
                }
                $platDelta = -$amount;
            } else {
                // adjustment
                if ($direction === 'debit_driver') {
                    $drvDelta = $amount;
                } else {
                    $platDelta = $amount;
                }
            }

            $periodId = self::getOrCreateOpenSettlementPeriod($pdo, $driverId, $now);

            if ($hasIdemCol) {
                $pdo->prepare(
                    'INSERT INTO driver_ledger_entries
                     (driver_id, order_id, settlement_period_id, idempotency_key, payload_hash, reversal_of_entry_id,
                      entry_type, shipping_fee_paid_by_customer, driver_earning_amount, cod_collected_amount,
                      driver_payable_delta, platform_payable_delta, description, reference_code, created_by_user_id, created_at)
                     VALUES (?, NULL, ?, ?, ?, ?, ?, 0, 0, 0, ?, ?, ?, ?, ?, ?)'
                )->execute([
                    $driverId,
                    $periodId,
                    $idemKey !== '' ? $idemKey : null,
                    $payloadHash,
                    $reversalOfId,
                    $entryType,
                    $drvDelta,
                    $platDelta,
                    $description,
                    $reference ?: null,
                    (int)$actor['id'],
                    $nowStr,
                ]);
            } else {
                $pdo->prepare(
                    'INSERT INTO driver_ledger_entries
                     (driver_id, order_id, settlement_period_id, entry_type, shipping_fee_paid_by_customer,
                      driver_earning_amount, cod_collected_amount, driver_payable_delta, platform_payable_delta,
                      description, reference_code, created_by_user_id, created_at)
                     VALUES (?, NULL, ?, ?, 0, 0, 0, ?, ?, ?, ?, ?, ?)'
                )->execute([$driverId, $periodId, $entryType, $drvDelta, $platDelta, $description, $reference ?: null, (int)$actor['id'], $nowStr]);
            }
            $entryId = (int)$pdo->lastInsertId();

            if ($periodId !== null) {
                self::recomputeSettlementPeriod($pdo, $periodId, $nowStr);
            }

            // 3. Synchronize cash-flow & shipper bonus/incentive cost into `platform_financial_entries`
            if (SchemaInspector::hasTable($pdo, 'platform_financial_entries')) {
                require_once __DIR__ . '/FinancialEngineService.php';
                if ($entryType === 'cod_remittance') {
                    FinancialEngineService::insertPlatformEntryOnce($pdo, [
                        'event_key' => "driver_ledger:$entryId:cod_remit_in",
                        'idempotency_key' => $idemKey !== '' ? ('drv_' . $idemKey) : null,
                        'payload_hash' => $payloadHash,
                        'driver_id' => $driverId,
                        'entry_category' => 'cash_collected_cod_remit',
                        'direction' => 'credit',
                        'amount_vnd' => $amountVnd,
                        'signed_cash_in_vnd' => $amountVnd,
                        'effective_at' => $nowStr,
                        'reference_code' => $reference ?: null,
                        'description' => "Thực thu tiền COD từ shipper #$driverId: $description",
                        'created_by_user_id' => (int)$actor['id'],
                    ]);
                } elseif ($entryType === 'platform_payout') {
                    FinancialEngineService::insertPlatformEntryOnce($pdo, [
                        'event_key' => "driver_ledger:$entryId:driver_payout_out",
                        'idempotency_key' => $idemKey !== '' ? ('drv_' . $idemKey) : null,
                        'payload_hash' => $payloadHash,
                        'driver_id' => $driverId,
                        'entry_category' => 'cash_paid_driver',
                        'direction' => 'debit',
                        'amount_vnd' => $amountVnd,
                        'signed_cash_out_vnd' => $amountVnd,
                        'effective_at' => $nowStr,
                        'reference_code' => $reference ?: null,
                        'description' => "Chi trả thu nhập thực tế cho shipper #$driverId: $description",
                        'created_by_user_id' => (int)$actor['id'],
                    ]);
                } elseif ($entryType === 'adjustment' && $platDelta > 0) {
                    FinancialEngineService::insertPlatformEntryOnce($pdo, [
                        'event_key' => "driver_ledger:$entryId:driver_incentive",
                        'idempotency_key' => $idemKey !== '' ? ('drv_' . $idemKey) : null,
                        'payload_hash' => $payloadHash,
                        'driver_id' => $driverId,
                        'entry_category' => 'driver_incentive_cost',
                        'direction' => 'debit',
                        'amount_vnd' => $amountVnd,
                        'signed_cost_vnd' => $amountVnd,
                        'effective_at' => $nowStr,
                        'reference_code' => $reference ?: null,
                        'description' => "Thưởng/hỗ trợ shipper #$driverId: $description",
                        'created_by_user_id' => (int)$actor['id'],
                    ]);
                } elseif ($entryType === 'reversal' && $origRow !== null) {
                    $origType = (string)$origRow['entry_type'];
                    $origAmtVnd = (int)round(max(abs((float)$origRow['driver_payable_delta']), abs((float)$origRow['platform_payable_delta'])));
                    if ($origType === 'cod_remittance') {
                        FinancialEngineService::insertPlatformEntryOnce($pdo, [
                            'event_key' => "driver_ledger:$entryId:cod_remit_reversal",
                            'driver_id' => $driverId,
                            'entry_category' => 'cash_collected_cod_remit',
                            'direction' => 'debit',
                            'amount_vnd' => $origAmtVnd,
                            'signed_cash_in_vnd' => -$origAmtVnd,
                            'effective_at' => $nowStr,
                            'reference_code' => $reference ?: null,
                            'description' => "Đảo bút toán nộp COD #$reversalOfId: $description",
                            'created_by_user_id' => (int)$actor['id'],
                        ]);
                    } elseif ($origType === 'platform_payout') {
                        FinancialEngineService::insertPlatformEntryOnce($pdo, [
                            'event_key' => "driver_ledger:$entryId:driver_payout_reversal",
                            'driver_id' => $driverId,
                            'entry_category' => 'cash_paid_driver',
                            'direction' => 'credit',
                            'amount_vnd' => $origAmtVnd,
                            'signed_cash_out_vnd' => -$origAmtVnd,
                            'effective_at' => $nowStr,
                            'reference_code' => $reference ?: null,
                            'description' => "Đảo bút toán chi trả shipper #$reversalOfId: $description",
                            'created_by_user_id' => (int)$actor['id'],
                        ]);
                    } elseif ($origType === 'adjustment' && (float)$origRow['platform_payable_delta'] > 0) {
                        FinancialEngineService::insertPlatformEntryOnce($pdo, [
                            'event_key' => "driver_ledger:$entryId:driver_incentive_reversal",
                            'driver_id' => $driverId,
                            'entry_category' => 'driver_incentive_cost',
                            'direction' => 'credit',
                            'amount_vnd' => $origAmtVnd,
                            'signed_cost_vnd' => -$origAmtVnd,
                            'effective_at' => $nowStr,
                            'reference_code' => $reference ?: null,
                            'description' => "Đảo bút toán thưởng/hỗ trợ shipper #$reversalOfId: $description",
                            'created_by_user_id' => (int)$actor['id'],
                        ]);
                    }
                }

                FinancialEngineService::writeAuditLog(
                    $pdo,
                    (int)$actor['id'],
                    'admin',
                    'driver_reconciliation_' . $entryType,
                    'driver_ledger_entry',
                    (string)$entryId,
                    null,
                    null,
                    $description,
                    ['driverPayableBeforeVnd' => $curDrvPayableVnd, 'platformPayableBeforeVnd' => $curPlatPayableVnd],
                    ['driverPayableDelta' => $drvDelta, 'platformPayableDelta' => $platDelta, 'referenceCode' => $reference],
                    $now
                );
            }

            $pdo->commit();
            return [
                'ok' => true,
                'id' => (string)$entryId,
                'idempotentReplay' => false,
                'driverPayableAfterVnd' => max(0, $curDrvPayableVnd + (int)round($drvDelta)),
                'platformPayableAfterVnd' => max(0, $curPlatPayableVnd + (int)round($platDelta)),
            ];
        } catch (FoodHubDomainException $de) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $de;
        } catch (PDOException $pdoEx) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            if ($hasIdemCol && $idemKey !== '') {
                $chkIdem->execute([$idemKey]);
                $race = $chkIdem->fetch(PDO::FETCH_ASSOC);
                if ($race) {
                    if ((string)($race['payload_hash'] ?? '') !== $payloadHash) {
                        throw new FoodHubDomainException(409, 'IDEMPOTENCY_PAYLOAD_MISMATCH', 'Xung đột idempotencyKey đối soát shipper với nội dung khác.');
                    }
                    return ['ok' => true, 'id' => (string)$race['id'], 'idempotentReplay' => true];
                }
            }
            throw $pdoEx;
        }
    }

    /**
     * Stage 6.3: Optional Delivery OTP generation & verification (never logs plaintext OTP!).
     */
    private static function hashOtp(int $orderId, string $otp, array $config): string {
        $secret = (string)($config['app_secret'] ?? $config['firebase_project_id'] ?? 'foodhub-otp-hmac');
        return hash_hmac('sha256', $orderId . ':' . trim($otp), $secret);
    }

    public static function issueDeliveryOtp(PDO $pdo, array $config, array $actor, int $orderId, ?int $nowTs = null): array {
        if (!SchemaInspector::hasColumn($pdo, 'deliveries', 'otp_hash')) {
            throw new FoodHubDomainException(503, 'OTP_SCHEMA_MISSING', 'Cơ sở dữ liệu chưa bật cột OTP giao hàng.');
        }
        $now = $nowTs ?? time();
        $stmt = $pdo->prepare(
            'SELECT o.id, o.code, o.status, o.customer_id, de.driver_id, dr.user_id AS driver_user_id
             FROM orders o
             JOIN deliveries de ON de.order_id = o.id
             LEFT JOIN drivers dr ON dr.id = de.driver_id
             WHERE o.id = ? LIMIT 1'
        );
        $stmt->execute([$orderId]);
        $ord = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$ord) {
            throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
        }
        $actorId = (int)$actor['id'];
        $isCustomer = ((int)$ord['customer_id'] === $actorId);
        $isAssignedDriver = (!empty($ord['driver_user_id']) && (int)$ord['driver_user_id'] === $actorId);
        $isAdmin = (($actor['role'] ?? '') === 'admin');
        if (!$isCustomer && !$isAssignedDriver && !$isAdmin) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không có quyền yêu cầu mã OTP của đơn hàng này.');
        }
        if (!in_array($ord['status'], ['accepted', 'shipping'], true)) {
            throw new FoodHubDomainException(409, 'INVALID_OTP_STATE', 'Chỉ cấp mã xác nhận OTP khi đơn đang trên đường giao.');
        }

        $otp = str_pad((string)random_int(0, 999999), 6, '0', STR_PAD_LEFT);
        $hash = self::hashOtp($orderId, $otp, $config);
        $expStr = self::nowStr($now + self::OTP_TTL_SECONDS);

        $pdo->prepare('UPDATE deliveries SET otp_hash = ?, otp_expires_at = ?, otp_attempts = 0, otp_verified_at = NULL WHERE order_id = ?')
            ->execute([$hash, $expStr, $orderId]);

        // Notify customer in-app (never write OTP to error_log!)
        if (function_exists('notifyUser')) {
            notifyUser(
                $pdo,
                $config,
                (int)$ord['customer_id'],
                $orderId,
                'delivery_otp',
                'Mã xác nhận nhận hàng #' . $ord['code'],
                'Đưa mã OTP ' . $otp . ' cho tài xế khi bạn đã nhận đủ món (hiệu lực đến ' . date('H:i', $now + self::OTP_TTL_SECONDS) . ').'
            );
        }

        return [
            'ok' => true,
            'expiresAt' => $expStr,
            // Only return OTP directly to the owning customer! Shipper must ask the customer or provide audited override reason.
            'otp' => $isCustomer ? $otp : null,
        ];
    }

    /**
     * Verify OTP or record an audited fallback override if an OTP was issued on this delivery.
     */
    public static function verifyDeliveryOtpIfRequired(
        PDO $pdo,
        array $config,
        int $orderId,
        int $actorUserId,
        ?string $otpCode,
        ?string $overrideReason,
        ?int $nowTs = null
    ): ?string {
        if (!SchemaInspector::hasColumn($pdo, 'deliveries', 'otp_hash')) {
            return null;
        }
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $stmt = $pdo->prepare('SELECT otp_hash, otp_expires_at, otp_attempts, otp_verified_at FROM deliveries WHERE order_id = ?' . $lock);
        $stmt->execute([$orderId]);
        $del = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$del || empty($del['otp_hash']) || !empty($del['otp_verified_at'])) {
            return null; // No active OTP challenge on this delivery
        }

        $cleanOtp = $otpCode !== null ? trim($otpCode) : '';
        $cleanOverride = $overrideReason !== null ? trim($overrideReason) : '';

        if ($cleanOtp !== '') {
            $attempts = (int)$del['otp_attempts'];
            if ($attempts >= self::OTP_MAX_ATTEMPTS) {
                throw new FoodHubDomainException(429, 'OTP_ATTEMPTS_EXCEEDED', 'Đã nhập sai OTP quá ' . self::OTP_MAX_ATTEMPTS . ' lần. Vui lòng yêu cầu cấp lại mã hoặc nhập lý do xác nhận thay thế.');
            }
            $expTs = !empty($del['otp_expires_at']) ? strtotime((string)$del['otp_expires_at']) : 0;
            if ($expTs > 0 && $expTs < $now) {
                throw new FoodHubDomainException(422, 'OTP_EXPIRED', 'Mã OTP giao hàng đã hết hạn. Vui lòng cấp lại mã mới.');
            }
            $expectedHash = self::hashOtp($orderId, $cleanOtp, $config);
            if (!hash_equals((string)$del['otp_hash'], $expectedHash)) {
                $pdo->prepare('UPDATE deliveries SET otp_attempts = otp_attempts + 1 WHERE order_id = ?')->execute([$orderId]);
                throw new FoodHubDomainException(422, 'INVALID_OTP', 'Mã OTP xác nhận giao hàng không chính xác.');
            }
            $pdo->prepare('UPDATE deliveries SET otp_verified_at = ? WHERE order_id = ?')->execute([$nowStr, $orderId]);
            return '[Đã xác thực OTP giao hàng]';
        }

        if (mb_strlen($cleanOverride) >= 5) {
            $safeReason = mb_substr($cleanOverride, 0, 255, 'UTF-8');
            $pdo->prepare('UPDATE deliveries SET otp_override_reason = ? WHERE order_id = ?')->execute([$safeReason, $orderId]);
            return '[Bỏ qua OTP có nhật ký: ' . $safeReason . ']';
        }

        throw new FoodHubDomainException(
            422,
            'DELIVERY_OTP_REQUIRED',
            'Đơn hàng đang bật xác thực OTP nhận hàng. Vui lòng nhập mã OTP từ khách hoặc ghi rõ lý do khách không nhận được mã (otpOverrideReason).'
        );
    }
}

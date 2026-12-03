<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';
require_once __DIR__ . '/StoreHoursService.php';
require_once __DIR__ . '/FinancialEngineService.php';
require_once __DIR__ . '/MerchantSettlementService.php';

/**
 * Sections 4, 8, 11 & 12 Service:
 * - Admin Fee Policy & Store Commission Agreement Governance.
 * - Server-Aggregated Financial Summary & Daily Series (`+07:00` timezone, exact chart == summary equality,
 *   equal-elapsed-days growth comparison, legacy unallocated order reporting, unknown payment cost transparency).
 * - Role-Scoped Per-Order Financial Breakdown & CSV Export.
 */
final class AdminFinanceService {
    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    private static function assertAdmin(array $viewer): void {
        if (($viewer['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên nền tảng được phép truy cập chức năng tài chính quản trị.');
        }
    }

    // =========================================================================
    // 1. FEE POLICIES & STORE COMMISSION AGREEMENTS (Section 4)
    // =========================================================================

    public static function listFeePolicies(PDO $pdo, array $viewer, array $config = []): array {
        self::assertAdmin($viewer);
        if (!SchemaInspector::hasTable($pdo, 'fee_policy_versions')) {
            return [];
        }
        FinancialEngineService::ensureSeedPolicies($pdo, $config);
        $stmt = $pdo->query(
            'SELECT fp.*, u1.name AS creator_name, u2.name AS approver_name
             FROM fee_policy_versions fp
             LEFT JOIN users u1 ON u1.id = fp.created_by_user_id
             LEFT JOIN users u2 ON u2.id = fp.approved_by_user_id
             ORDER BY fp.id DESC'
        );
        $out = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $out[] = [
                'id' => (string)$r['id'],
                'policyCode' => (string)$r['policy_code'],
                'title' => (string)$r['title'],
                'commissionRateBps' => (int)$r['commission_rate_bps'],
                'commissionRatePercent' => round(((int)$r['commission_rate_bps']) / 100.0, 2),
                'customerServiceFeeVnd' => (int)$r['customer_service_fee_vnd'],
                'driverPayoutRateBps' => (int)$r['driver_payout_rate_bps'],
                'driverPayoutRatePercent' => round(((int)$r['driver_payout_rate_bps']) / 100.0, 2),
                'taxMode' => strtoupper((string)$r['tax_mode']),
                'taxRateBps' => (int)$r['tax_rate_bps'],
                'roundingMode' => (string)$r['rounding_mode'],
                'status' => strtoupper((string)$r['status']),
                'effectiveFrom' => (string)$r['effective_from'],
                'effectiveTo' => $r['effective_to'] ?? null,
                'changeReason' => (string)$r['change_reason'],
                'isLocked' => (bool)$r['is_locked'],
                'createdByName' => $r['creator_name'] ?? 'Hệ thống',
                'approvedByName' => $r['approver_name'] ?? null,
                'approvedAt' => $r['approved_at'] ?? null,
                'createdAt' => (string)$r['created_at'],
            ];
        }
        return $out;
    }

    public static function createFeePolicy(PDO $pdo, array $actor, array $input, ?int $nowTs = null): array {
        self::assertAdmin($actor);
        if (!SchemaInspector::hasTable($pdo, 'fee_policy_versions')) {
            throw new FoodHubDomainException(503, 'POLICY_SCHEMA_MISSING', 'Bảng cấu hình chính sách phí chưa sẵn sàng.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $code = strtoupper(preg_replace('/[^A-Za-z0-9_.-]/', '_', trim((string)($input['policyCode'] ?? ('FH_POL_' . date('Ymd_His', $now))))));
        $title = mb_substr(trim((string)($input['title'] ?? '')), 0, 180, 'UTF-8');
        $commBps = isset($input['commissionRateBps'])
            ? (int)$input['commissionRateBps']
            : (isset($input['merchantCommissionBps'])
                ? (int)$input['merchantCommissionBps']
                : (isset($input['commissionPercent']) ? (int)round(((float)$input['commissionPercent']) * 100) : -1));
        $svcFeeVnd = isset($input['customerServiceFeeVnd'])
            ? (int)$input['customerServiceFeeVnd']
            : (isset($input['customerServiceFeeFlatVnd']) ? (int)$input['customerServiceFeeFlatVnd'] : -1);
        $drvBps = isset($input['driverPayoutRateBps'])
            ? (int)$input['driverPayoutRateBps']
            : (isset($input['driverPayoutBps'])
                ? (int)$input['driverPayoutBps']
                : (isset($input['driverPayoutPercent']) ? (int)round(((float)$input['driverPayoutPercent']) * 100) : FinancialEngineService::DEFAULT_DRIVER_PAYOUT_BPS));
        $taxMode = strtolower(trim((string)($input['taxMode'] ?? 'none')));
        $taxRateBps = max(0, min(3000, (int)($input['taxRateBps'] ?? 0)));
        $effectiveFromRaw = trim((string)($input['effectiveFrom'] ?? $nowStr));
        $effectiveFromTs = strtotime($effectiveFromRaw);
        $reason = mb_substr(trim((string)($input['changeReason'] ?? $input['reason'] ?? '')), 0, 500, 'UTF-8');
        $activateImmediately = !empty($input['activateImmediately']) || strtolower(trim((string)($input['status'] ?? ''))) === 'active';

        if (mb_strlen($title) < 3 || mb_strlen($reason) < 4) {
            throw new FoodHubDomainException(422, 'INVALID_POLICY_META', 'Vui lòng nhập tên phiên bản chính sách và lý do thay đổi rõ ràng.');
        }
        if ($commBps < 0 || $commBps > 5000) {
            throw new FoodHubDomainException(422, 'INVALID_COMMISSION_RATE', 'Tỷ lệ hoa hồng nhà hàng phải nằm trong khoảng 0% đến 50% (0..5000 bps).');
        }
        if ($svcFeeVnd < 0 || $svcFeeVnd > 100000) {
            throw new FoodHubDomainException(422, 'INVALID_SERVICE_FEE', 'Phí dịch vụ khách hàng phải từ 0đ đến 100.000đ.');
        }
        if ($drvBps < 0 || $drvBps > 10000) {
            throw new FoodHubDomainException(422, 'INVALID_DRIVER_PAYOUT_RATE', 'Tỷ lệ chi trả shipper phải từ 0% đến 100% (0..10000 bps).');
        }
        if (!in_array($taxMode, ['none', 'exclusive', 'inclusive'], true) || $effectiveFromTs === false) {
            throw new FoodHubDomainException(422, 'INVALID_POLICY_TIMING_OR_TAX', 'Chế độ thuế hoặc thời điểm hiệu lực không hợp lệ.');
        }
        $effectiveFrom = date('Y-m-d H:i:s', $effectiveFromTs);

        $dup = $pdo->prepare('SELECT id FROM fee_policy_versions WHERE policy_code = ? LIMIT 1');
        $dup->execute([$code]);
        if ($dup->fetchColumn()) {
            throw new FoodHubDomainException(409, 'POLICY_CODE_EXISTS', "Mã phiên bản chính sách $code đã tồn tại. Không sửa đè phiên bản cũ — hãy tạo mã phiên bản mới.");
        }

        $pdo->beginTransaction();
        try {
            $pdo->prepare(
                'INSERT INTO fee_policy_versions
                 (policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps,
                  tax_mode, tax_rate_bps, rounding_mode, status, effective_from, change_reason,
                  created_by_user_id, created_at, updated_at)
                 VALUES (?, ?, ?, ?, ?, ?, ?, \'HALF_UP_VND\', \'pending_approval\', ?, ?, ?, ?, ?)'
            )->execute([
                $code, $title, $commBps, $svcFeeVnd, $drvBps,
                $taxMode, $taxRateBps, $effectiveFrom, $reason,
                (int)$actor['id'], $nowStr, $nowStr,
            ]);
            $newId = (int)$pdo->lastInsertId();

            FinancialEngineService::writeAuditLog(
                $pdo,
                (int)$actor['id'],
                'admin',
                'create_fee_policy_version',
                'fee_policy_version',
                (string)$newId,
                null,
                null,
                $reason,
                null,
                [
                    'policyCode' => $code,
                    'commissionRateBps' => $commBps,
                    'customerServiceFeeVnd' => $svcFeeVnd,
                    'driverPayoutRateBps' => $drvBps,
                    'effectiveFrom' => $effectiveFrom,
                ],
                $now
            );

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if ($activateImmediately) {
            return self::activateFeePolicy($pdo, $actor, $newId, ['reason' => $reason, 'effectiveFrom' => $effectiveFrom], $now);
        }

        return ['ok' => true, 'id' => (string)$newId, 'policyCode' => $code, 'status' => 'PENDING_APPROVAL'];
    }

    /**
     * Explicitly approve & activate a fee policy version (`POST /admin/fee-policies/{id}/activate`).
     * Never deletes or overwrites historical versions — closes previous active policy's `effective_to` cleanly!
     */
    public static function activateFeePolicy(PDO $pdo, array $actor, int $policyId, array $input, ?int $nowTs = null): array {
        self::assertAdmin($actor);
        $reason = mb_substr(trim((string)($input['reason'] ?? '')), 0, 500, 'UTF-8');
        if (mb_strlen($reason) < 4) {
            throw new FoodHubDomainException(422, 'APPROVAL_REASON_REQUIRED', 'Bắt buộc nhập lý do phê duyệt kích hoạt chính sách phí.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $pdo->beginTransaction();
        try {
            $stmt = $pdo->prepare('SELECT * FROM fee_policy_versions WHERE id = ?' . $lock);
            $stmt->execute([$policyId]);
            $pol = $stmt->fetch(PDO::FETCH_ASSOC);
            if (!$pol) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'POLICY_NOT_FOUND', 'Không tìm thấy phiên bản chính sách phí.');
            }
            if ($pol['status'] === 'active') {
                $pdo->commit();
                return ['ok' => true, 'noop' => true, 'id' => (string)$policyId, 'status' => 'ACTIVE'];
            }
            if (in_array($pol['status'], ['superseded', 'archived'], true)) {
                $pdo->rollBack();
                throw new FoodHubDomainException(409, 'HISTORICAL_POLICY_IMMUTABLE', 'Không được bật lại trực tiếp chính sách lịch sử đã đóng. Hãy tạo phiên bản mới.');
            }

            $effFrom = !empty($input['effectiveFrom']) && strtotime((string)$input['effectiveFrom']) !== false
                ? date('Y-m-d H:i:s', strtotime((string)$input['effectiveFrom']))
                : (string)$pol['effective_from'];

            // Close any currently active global policy as of `$effFrom` (if effFrom <= now, mark superseded; else set effective_to)
            if (strtotime($effFrom) <= $now) {
                $pdo->prepare(
                    "UPDATE fee_policy_versions
                     SET status = 'superseded', effective_to = COALESCE(effective_to, ?), updated_at = ?
                     WHERE status = 'active' AND id <> ?"
                )->execute([$effFrom, $nowStr, $policyId]);
            } else {
                $pdo->prepare(
                    "UPDATE fee_policy_versions
                     SET effective_to = ?, updated_at = ?
                     WHERE status = 'active' AND id <> ? AND (effective_to IS NULL OR effective_to > ?)"
                )->execute([$effFrom, $nowStr, $policyId, $effFrom]);
            }

            $pdo->prepare(
                "UPDATE fee_policy_versions
                 SET status = 'active', effective_from = ?, approved_by_user_id = ?, approved_at = ?, is_locked = 1, updated_at = ?
                 WHERE id = ?"
            )->execute([$effFrom, (int)$actor['id'], $nowStr, $nowStr, $policyId]);

            FinancialEngineService::writeAuditLog(
                $pdo,
                (int)$actor['id'],
                'admin',
                'activate_fee_policy_version',
                'fee_policy_version',
                (string)$policyId,
                null,
                null,
                $reason,
                ['status' => $pol['status']],
                ['status' => 'active', 'effectiveFrom' => $effFrom, 'policyCode' => $pol['policy_code']],
                $now
            );

            $pdo->commit();
            return [
                'ok' => true,
                'id' => (string)$policyId,
                'policyCode' => (string)$pol['policy_code'],
                'status' => 'ACTIVE',
                'effectiveFrom' => $effFrom,
            ];
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }
    }

    public static function listStoreAgreements(PDO $pdo, array $viewer, int $storeId): array {
        $isAdmin = ($viewer['role'] ?? '') === 'admin';
        if (!$isAdmin && !StoreHoursService::canManageStore($pdo, $viewer, $storeId, ['owner', 'manager'])) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không có quyền xem thỏa thuận hoa hồng của cửa hàng này.');
        }
        if (!SchemaInspector::hasTable($pdo, 'store_commission_agreements')) {
            return [];
        }
        $stmt = $pdo->prepare('SELECT * FROM store_commission_agreements WHERE store_id = ? ORDER BY id DESC');
        $stmt->execute([$storeId]);
        $out = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $out[] = [
                'id' => (string)$r['id'],
                'storeId' => (string)$r['store_id'],
                'agreementCode' => (string)$r['agreement_code'],
                'commissionRateBps' => (int)$r['commission_rate_bps'],
                'commissionRatePercent' => round(((int)$r['commission_rate_bps']) / 100.0, 2),
                'customServiceFeeVnd' => $r['custom_service_fee_vnd'] !== null ? (int)$r['custom_service_fee_vnd'] : null,
                'status' => strtoupper((string)$r['status']),
                'effectiveFrom' => (string)$r['effective_from'],
                'effectiveTo' => $r['effective_to'] ?? null,
                'merchantConfirmedAt' => $r['merchant_confirmed_at'] ?? null,
                'adminApprovedAt' => $r['admin_approved_at'] ?? null,
                'reason' => (string)$r['reason'],
                'isLocked' => (bool)$r['is_locked'],
            ];
        }
        return $out;
    }

    public static function createStoreAgreement(PDO $pdo, array $actor, int $storeId, array $input, ?int $nowTs = null): array {
        self::assertAdmin($actor);
        if (!SchemaInspector::hasTable($pdo, 'store_commission_agreements')) {
            throw new FoodHubDomainException(503, 'AGREEMENT_SCHEMA_MISSING', 'Bảng thỏa thuận hoa hồng nhà hàng chưa sẵn sàng.');
        }
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $commBps = isset($input['commissionRateBps'])
            ? (int)$input['commissionRateBps']
            : (isset($input['commissionBps'])
                ? (int)$input['commissionBps']
                : (isset($input['commissionPercent']) ? (int)round(((float)$input['commissionPercent']) * 100) : -1));
        $customSvc = array_key_exists('customServiceFeeVnd', $input) && $input['customServiceFeeVnd'] !== null && $input['customServiceFeeVnd'] !== ''
            ? max(0, (int)$input['customServiceFeeVnd'])
            : null;
        $effTs = strtotime(trim((string)($input['effectiveFrom'] ?? $nowStr)));
        $reason = mb_substr(trim((string)($input['reason'] ?? $input['note'] ?? '')), 0, 500, 'UTF-8');
        $codeInput = trim((string)($input['agreementCode'] ?? $input['contractReference'] ?? ''));

        if ($storeId <= 0 || $commBps < 0 || $commBps > 5000 || $effTs === false || mb_strlen($reason) < 4) {
            throw new FoodHubDomainException(422, 'INVALID_STORE_AGREEMENT', 'Vui lòng nhập cửa hàng, tỷ lệ hoa hồng (0..5000 bps), ngày hiệu lực và lý do.');
        }

        $code = strtoupper($codeInput !== '' ? $codeInput : ('SCA_S' . $storeId . '_' . date('YmdHis', $now) . '_' . random_int(10, 99)));
        $effFrom = date('Y-m-d H:i:s', $effTs);

        $pdo->prepare(
            'INSERT INTO store_commission_agreements
             (store_id, agreement_code, commission_rate_bps, custom_service_fee_vnd, status,
              effective_from, admin_approved_by_user_id, admin_approved_at, reason, created_by_user_id, created_at, updated_at)
             VALUES (?, ?, ?, ?, \'pending_confirmation\', ?, ?, ?, ?, ?, ?, ?)'
        )->execute([
            $storeId, $code, $commBps, $customSvc, $effFrom,
            (int)$actor['id'], $nowStr, $reason, (int)$actor['id'], $nowStr, $nowStr,
        ]);
        $newId = (int)$pdo->lastInsertId();

        FinancialEngineService::writeAuditLog(
            $pdo,
            (int)$actor['id'],
            'admin',
            'create_store_commission_agreement',
            'store_commission_agreement',
            (string)$newId,
            $storeId,
            null,
            $reason,
            null,
            ['agreementCode' => $code, 'commissionRateBps' => $commBps, 'status' => 'pending_confirmation'],
            $now
        );

        return ['ok' => true, 'id' => (string)$newId, 'agreementCode' => $code, 'status' => 'PENDING_CONFIRMATION'];
    }

    /**
     * Confirm a per-store commission agreement (`POST /admin/commission-agreements/{id}/confirm`).
     * Can be confirmed by the Store Owner (`seller`) OR finalized by `admin` with documented merchant acceptance proof.
     */
    public static function confirmStoreAgreement(PDO $pdo, array $actor, int $agreementId, array $input, ?int $nowTs = null): array {
        $stmt = $pdo->prepare('SELECT * FROM store_commission_agreements WHERE id = ? LIMIT 1');
        $stmt->execute([$agreementId]);
        $agr = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$agr) {
            throw new FoodHubDomainException(404, 'AGREEMENT_NOT_FOUND', 'Không tìm thấy thỏa thuận hoa hồng.');
        }

        $storeId = (int)$agr['store_id'];
        $isAdmin = ($actor['role'] ?? '') === 'admin';
        $isStoreOwner = StoreHoursService::canManageStore($pdo, $actor, $storeId, ['owner']);
        if (!$isAdmin && !$isStoreOwner) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Chỉ chủ cửa hàng hoặc quản trị viên được xác nhận thỏa thuận hoa hồng.');
        }

        $reason = mb_substr(trim((string)($input['reason'] ?? 'Xác nhận áp dụng thỏa thuận hoa hồng')), 0, 500, 'UTF-8');
        if ($isAdmin && !$isStoreOwner && mb_strlen($reason) < 5) {
            throw new FoodHubDomainException(422, 'CONFIRM_PROOF_REQUIRED', 'Admin xác nhận thay mặt biên bản giấy cần ghi rõ mã biên bản/lý do xác nhận.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);

        $pdo->beginTransaction();
        try {
            $pdo->prepare(
                "UPDATE store_commission_agreements
                 SET status = 'superseded', effective_to = COALESCE(effective_to, ?), updated_at = ?
                 WHERE store_id = ? AND status = 'active' AND id <> ?"
            )->execute([$agr['effective_from'], $nowStr, $storeId, $agreementId]);

            $pdo->prepare(
                "UPDATE store_commission_agreements
                 SET status = 'active',
                     merchant_confirmed_by_user_id = COALESCE(merchant_confirmed_by_user_id, ?),
                     merchant_confirmed_at = COALESCE(merchant_confirmed_at, ?),
                     admin_approved_by_user_id = COALESCE(admin_approved_by_user_id, ?),
                     admin_approved_at = COALESCE(admin_approved_at, ?),
                     is_locked = 1,
                     updated_at = ?
                 WHERE id = ?"
            )->execute([(int)$actor['id'], $nowStr, (int)$actor['id'], $nowStr, $nowStr, $agreementId]);

            FinancialEngineService::writeAuditLog(
                $pdo,
                (int)$actor['id'],
                (string)$actor['role'],
                'confirm_store_commission_agreement',
                'store_commission_agreement',
                (string)$agreementId,
                $storeId,
                null,
                $reason,
                ['status' => $agr['status']],
                ['status' => 'active'],
                $now
            );

            $pdo->commit();
            return ['ok' => true, 'id' => (string)$agreementId, 'status' => 'ACTIVE'];
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }
    }

    // =========================================================================
    // 2. SERVER-SIDE FINANCIAL DASHBOARD SUMMARY & DAILY SERIES (Section 8)
    // =========================================================================

    public static function resolveDateWindow(array $query, ?int $nowTs = null): array {
        $now = $nowTs ?? time();
        $todayStr = date('Y-m-d', $now);
        $period = strtolower(trim((string)($query['period'] ?? 'week')));

        $rawFrom = $query['dateFrom'] ?? $query['startDate'] ?? null;
        $rawTo = $query['dateTo'] ?? $query['endDate'] ?? null;
        if (!empty($rawFrom) && !empty($rawTo)) {
            $fromTs = strtotime((string)$rawFrom);
            $toTs = strtotime((string)$rawTo);
            if ($fromTs === false || $toTs === false || $fromTs > $toTs) {
                throw new FoodHubDomainException(422, 'INVALID_DATE_RANGE', 'Khoảng thời gian lọc báo cáo không hợp lệ.');
            }
            $startDate = date('Y-m-d', $fromTs);
            $endDate = date('Y-m-d', $toTs);
        } else {
            $anchorTs = !empty($query['anchorDate']) && strtotime((string)$query['anchorDate']) !== false
                ? strtotime((string)$query['anchorDate'])
                : $now;
            if ($period === 'day') {
                $startDate = date('Y-m-d', $anchorTs);
                $endDate = $startDate;
            } elseif ($period === 'month') {
                $startDate = date('Y-m-01', $anchorTs);
                $endDate = date('Y-m-t', $anchorTs);
            } else {
                // ISO week Monday..Sunday
                $dow = (int)date('N', $anchorTs);
                $monTs = strtotime('-' . ($dow - 1) . ' days', strtotime(date('Y-m-d', $anchorTs)));
                $startDate = date('Y-m-d', $monTs);
                $endDate = date('Y-m-d', strtotime('+6 days', $monTs));
            }
        }

        $totalDays = (int)round((strtotime($endDate) - strtotime($startDate)) / 86400) + 1;
        if ($totalDays < 1 || $totalDays > 366) {
            throw new FoodHubDomainException(422, 'DATE_RANGE_TOO_LARGE', 'Khoảng thời gian báo cáo tối đa 366 ngày.');
        }

        $effectiveObservedEnd = min($endDate, $todayStr);
        $observedDays = $effectiveObservedEnd >= $startDate
            ? ((int)round((strtotime($effectiveObservedEnd) - strtotime($startDate)) / 86400) + 1)
            : 0;

        $prevStartTs = strtotime('-' . $totalDays . ' days', strtotime($startDate));
        $prevStartDate = date('Y-m-d', $prevStartTs);
        $prevComparisonEndDate = $observedDays > 0
            ? date('Y-m-d', strtotime('+' . ($observedDays - 1) . ' days', $prevStartTs))
            : $prevStartDate;

        return [
            'period' => $period,
            'startDate' => $startDate,
            'endDate' => $endDate,
            'startDateTime' => $startDate . ' 00:00:00',
            'endDateTime' => $endDate . ' 23:59:59',
            'totalDays' => $totalDays,
            'observedDays' => $observedDays,
            'observedEndDateTime' => $effectiveObservedEnd . ' 23:59:59',
            'prevStartDateTime' => $prevStartDate . ' 00:00:00',
            'prevComparisonEndDateTime' => $prevComparisonEndDate . ' 23:59:59',
        ];
    }

    /**
     * Compute server-side daily series AND period totals from the exact same underlying SQL aggregates
     * so `SUM(daily)` === `summary` across EVERY filter (`storeId`, `paymentMethod`, `settlementStatus`).
     */
    private static function buildAggregatedReport(PDO $pdo, array $window, array $query): array {
        $storeId = isset($query['storeId']) && ctype_digit((string)$query['storeId']) ? (int)$query['storeId'] : 0;
        $rawPm = strtolower(trim((string)($query['paymentMethod'] ?? '')));
        $payMethod = match ($rawPm) {
            'cod', 'cash' => 'cash',
            'online', 'payos' => 'payos',
            default => '',
        };
        $settleStatus = isset($query['settlementStatus']) ? strtolower(trim((string)$query['settlementStatus'])) : '';

        // Initialize empty day buckets for every day in [startDate..endDate]
        $daysMap = [];
        $cursorTs = strtotime($window['startDate']);
        $endTs = strtotime($window['endDate']);
        while ($cursorTs <= $endTs) {
            $dKey = date('Y-m-d', $cursorTs);
            $daysMap[$dKey] = [
                'date' => $dKey,
                'completedOrdersCount' => 0,
                'itemsGrossVnd' => 0,
                'completedOrderValueVnd' => 0,
                'merchantFundedDiscountVnd' => 0,
                'merchantCommissionVnd' => 0,
                'customerServiceFeeVnd' => 0,
                'shippingFeeGrossVnd' => 0,
                'driverPayableOrdersVnd' => 0,
                'deliverySpreadVnd' => 0,
                'feeReversalsVnd' => 0,
                'netPlatformFeeRevenueVnd' => 0,
                'platformPromoCostVnd' => 0,
                'knownPaymentProcessingCostVnd' => 0,
                'driverIncentiveCostVnd' => 0,
                'platformRefundCostVnd' => 0,
                'otherVariableCostVnd' => 0,
                'totalKnownCostVnd' => 0,
                'provisionalContributionMarginVnd' => 0,
                'unknownPaymentCostOrderCount' => 0,
                'merchantReceivableEarnedVnd' => 0,
                'actualCashInVnd' => 0,
                'actualCashOutVnd' => 0,
                'legacyUnallocatedCount' => 0,
                'legacyUnallocatedGmvVnd' => 0,
            ];
            $cursorTs = strtotime('+1 day', $cursorTs);
        }

        $hasSnap = SchemaInspector::hasTable($pdo, 'order_financial_snapshots');
        $hasPlatLedger = SchemaInspector::hasTable($pdo, 'platform_financial_entries');
        $hasMerchLedger = SchemaInspector::hasTable($pdo, 'merchant_ledger_entries');
        $hasMerchSettle = SchemaInspector::hasTable($pdo, 'merchant_settlement_periods');

        // 1. Completed Orders WITH Financial Snapshots (grouped by completion date `SUBSTR(ofs.recognized_at, 1, 10)`)
        if ($hasSnap) {
            $where = [
                "ofs.recognition_state IN ('recognized_completed', 'partially_refunded', 'fully_refunded')",
                'ofs.recognized_at BETWEEN ? AND ?',
            ];
            $params = [$window['startDateTime'], $window['endDateTime']];
            $joinSettle = '';

            if ($storeId > 0) {
                $where[] = 'ofs.store_id = ?';
                $params[] = $storeId;
            }
            if ($payMethod !== '') {
                $where[] = 'ofs.payment_method = ?';
                $params[] = $payMethod;
            }
            if ($settleStatus !== '' && $settleStatus !== 'all' && $hasMerchLedger && $hasMerchSettle) {
                $joinSettle = " JOIN merchant_ledger_entries mle_f ON mle_f.order_id = ofs.order_id AND mle_f.entry_type = 'order_receivable'
                                JOIN merchant_settlement_periods msp_f ON msp_f.id = mle_f.settlement_period_id";
                if ($settleStatus === 'unsettled') {
                    $where[] = "msp_f.status IN ('open', 'closed_pending_payout', 'partially_paid')";
                } elseif ($settleStatus === 'settled') {
                    $where[] = "msp_f.status = 'paid'";
                } else {
                    $where[] = 'msp_f.status = ?';
                    $params[] = $settleStatus;
                }
            }

            $sqlSnap = "SELECT SUBSTR(ofs.recognized_at, 1, 10) AS d_key,
                               COUNT(*) AS cnt,
                               COALESCE(SUM(ofs.items_gross_vnd), 0) AS items_gross,
                               COALESCE(SUM(ofs.customer_payable_vnd), 0) AS cust_payable,
                               COALESCE(SUM(ofs.merchant_funded_item_discount_vnd + ofs.merchant_funded_shipping_discount_vnd), 0) AS merch_disc,
                               COALESCE(SUM(ofs.merchant_commission_vnd), 0) AS comm_vnd,
                               COALESCE(SUM(ofs.customer_service_fee_gross_vnd), 0) AS svc_vnd,
                               COALESCE(SUM(ofs.shipping_fee_gross_vnd), 0) AS ship_gross,
                               COALESCE(SUM(ofs.driver_payable_vnd), 0) AS drv_payable,
                               COALESCE(SUM(ofs.delivery_spread_vnd), 0) AS spread_vnd,
                               COALESCE(SUM(ofs.platform_funded_discount_vnd), 0) AS promo_cost,
                               COALESCE(SUM(CASE WHEN ofs.payment_cost_status = 'known' THEN COALESCE(ofs.payment_processing_cost_vnd, 0) ELSE 0 END), 0) AS known_pay_cost,
                               COALESCE(SUM(CASE WHEN ofs.payment_cost_status = 'unknown' THEN 1 ELSE 0 END), 0) AS unknown_pay_cnt,
                               COALESCE(SUM(ofs.other_variable_cost_vnd), 0) AS other_cost,
                               COALESCE(SUM(ofs.merchant_payable_vnd), 0) AS merch_payable
                        FROM order_financial_snapshots ofs
                        $joinSettle
                        WHERE " . implode(' AND ', $where) . "
                        GROUP BY SUBSTR(ofs.recognized_at, 1, 10)";
            $stSnap = $pdo->prepare($sqlSnap);
            $stSnap->execute($params);
            foreach ($stSnap->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $dk = (string)$r['d_key'];
                if (!isset($daysMap[$dk])) continue;
                $daysMap[$dk]['completedOrdersCount'] += (int)$r['cnt'];
                $daysMap[$dk]['itemsGrossVnd'] += (int)$r['items_gross'];
                $daysMap[$dk]['completedOrderValueVnd'] += (int)$r['cust_payable'];
                $daysMap[$dk]['merchantFundedDiscountVnd'] += (int)$r['merch_disc'];
                $daysMap[$dk]['merchantCommissionVnd'] += (int)$r['comm_vnd'];
                $daysMap[$dk]['customerServiceFeeVnd'] += (int)$r['svc_vnd'];
                $daysMap[$dk]['shippingFeeGrossVnd'] += (int)$r['ship_gross'];
                $daysMap[$dk]['driverPayableOrdersVnd'] += (int)$r['drv_payable'];
                $daysMap[$dk]['deliverySpreadVnd'] += (int)$r['spread_vnd'];
                $daysMap[$dk]['platformPromoCostVnd'] += (int)$r['promo_cost'];
                $daysMap[$dk]['knownPaymentProcessingCostVnd'] += (int)$r['known_pay_cost'];
                $daysMap[$dk]['unknownPaymentCostOrderCount'] += (int)$r['unknown_pay_cnt'];
                $daysMap[$dk]['otherVariableCostVnd'] += (int)$r['other_cost'];
                $daysMap[$dk]['merchantReceivableEarnedVnd'] += (int)$r['merch_payable'];
            }
        }

        // 2. Post-completion reversals, platform refund costs, driver incentives & actual cash flow by `effective_at`
        if ($hasPlatLedger && ($settleStatus === '' || $settleStatus === 'all')) {
            $pWhere = ['pfe.effective_at BETWEEN ? AND ?'];
            $pParams = [$window['startDateTime'], $window['endDateTime']];
            $pJoin = '';
            if ($storeId > 0) {
                $pWhere[] = 'pfe.store_id = ?';
                $pParams[] = $storeId;
            }
            if ($payMethod !== '') {
                $pJoin = ' LEFT JOIN orders o_pm ON o_pm.id = pfe.order_id';
                $pWhere[] = '(pfe.order_id IS NOT NULL AND o_pm.payment_method = ?)';
                $pParams[] = $payMethod;
            }

            $sqlPlat = "SELECT SUBSTR(pfe.effective_at, 1, 10) AS d_key,
                               pfe.entry_category,
                               COALESCE(SUM(pfe.signed_revenue_vnd), 0) AS s_rev,
                               COALESCE(SUM(pfe.signed_cost_vnd), 0) AS s_cost,
                               COALESCE(SUM(pfe.signed_cash_in_vnd), 0) AS s_in,
                               COALESCE(SUM(pfe.signed_cash_out_vnd), 0) AS s_out
                        FROM platform_financial_entries pfe
                        $pJoin
                        WHERE " . implode(' AND ', $pWhere) . "
                        GROUP BY SUBSTR(pfe.effective_at, 1, 10), pfe.entry_category";
            $stPlat = $pdo->prepare($sqlPlat);
            $stPlat->execute($pParams);
            foreach ($stPlat->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $dk = (string)$r['d_key'];
                if (!isset($daysMap[$dk])) continue;
                $cat = (string)$r['entry_category'];
                if ($cat === 'fee_reversal') {
                    // signed_revenue_vnd is negative on fee reversals
                    $daysMap[$dk]['feeReversalsVnd'] += abs((int)$r['s_rev']);
                } elseif ($cat === 'driver_incentive_cost') {
                    $daysMap[$dk]['driverIncentiveCostVnd'] += (int)$r['s_cost'];
                } elseif ($cat === 'platform_refund_cost') {
                    $daysMap[$dk]['platformRefundCostVnd'] += (int)$r['s_cost'];
                } elseif ($cat === 'manual_adjustment') {
                    $daysMap[$dk]['otherVariableCostVnd'] += (int)$r['s_cost'];
                }
                $daysMap[$dk]['actualCashInVnd'] += (int)$r['s_in'];
                $daysMap[$dk]['actualCashOutVnd'] += (int)$r['s_out'];
            }
        }

        // 3. Legacy historical completed orders WITHOUT `order_financial_snapshots` (reported separately, NEVER faked!)
        $legWhere = [
            "o.status = 'completed'",
            'COALESCE(o.delivered_at, o.placed_at, o.created_at) BETWEEN ? AND ?',
        ];
        $legParams = [$window['startDateTime'], $window['endDateTime']];
        $legJoin = $hasSnap ? ' LEFT JOIN order_financial_snapshots ofs ON ofs.order_id = o.id' : '';
        if ($hasSnap) {
            $legWhere[] = "(ofs.id IS NULL OR ofs.recognition_state = 'legacy_unallocated')";
        }
        if ($storeId > 0) {
            $legWhere[] = 'o.store_id = ?';
            $legParams[] = $storeId;
        }
        if ($payMethod !== '') {
            $legWhere[] = 'o.payment_method = ?';
            $legParams[] = $payMethod;
        }
        $sqlLeg = "SELECT SUBSTR(COALESCE(o.delivered_at, o.placed_at, o.created_at), 1, 10) AS d_key,
                          COUNT(*) AS cnt,
                          COALESCE(SUM(o.total_amount), 0) AS gmv,
                          COALESCE(SUM(o.subtotal), 0) AS sub
                   FROM orders o
                   $legJoin
                   WHERE " . implode(' AND ', $legWhere) . "
                   GROUP BY SUBSTR(COALESCE(o.delivered_at, o.placed_at, o.created_at), 1, 10)";
        $stLeg = $pdo->prepare($sqlLeg);
        $stLeg->execute($legParams);
        foreach ($stLeg->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $dk = (string)$r['d_key'];
            if (!isset($daysMap[$dk])) continue;
            $daysMap[$dk]['legacyUnallocatedCount'] += (int)$r['cnt'];
            $daysMap[$dk]['legacyUnallocatedGmvVnd'] += (int)round((float)$r['gmv']);
        }

        // Finalize per-day derived fields & accumulate period totals
        $totals = [
            'completedOrdersCount' => 0,
            'itemsGrossVnd' => 0,
            'completedOrderValueVnd' => 0,
            'merchantFundedDiscountVnd' => 0,
            'merchantCommissionVnd' => 0,
            'customerServiceFeeVnd' => 0,
            'shippingFeeGrossVnd' => 0,
            'driverPayableOrdersVnd' => 0,
            'deliverySpreadVnd' => 0,
            'feeReversalsVnd' => 0,
            'netPlatformFeeRevenueVnd' => 0,
            'platformPromoCostVnd' => 0,
            'knownPaymentProcessingCostVnd' => 0,
            'driverIncentiveCostVnd' => 0,
            'platformRefundCostVnd' => 0,
            'otherVariableCostVnd' => 0,
            'totalKnownCostVnd' => 0,
            'provisionalContributionMarginVnd' => 0,
            'unknownPaymentCostOrderCount' => 0,
            'merchantReceivableEarnedVnd' => 0,
            'actualCashInVnd' => 0,
            'actualCashOutVnd' => 0,
            'legacyUnallocatedCount' => 0,
            'legacyUnallocatedGmvVnd' => 0,
        ];

        $dailyList = [];
        foreach ($daysMap as &$d) {
            // Documented rule: Net Platform Fee Revenue = Commission + Service Fee + Delivery Spread - Fee Reversals
            // (NEVER adds both shippingFeeGrossVnd and deliverySpreadVnd!)
            $d['netPlatformFeeRevenueVnd'] = $d['merchantCommissionVnd']
                + $d['customerServiceFeeVnd']
                + $d['deliverySpreadVnd']
                - $d['feeReversalsVnd'];

            $d['totalKnownCostVnd'] = $d['platformPromoCostVnd']
                + $d['knownPaymentProcessingCostVnd']
                + $d['driverIncentiveCostVnd']
                + $d['platformRefundCostVnd']
                + $d['otherVariableCostVnd'];

            // Exact contribution margin formula (subtracting known payment cost onto provisional margin -> final when all known)
            $d['provisionalContributionMarginVnd'] = $d['netPlatformFeeRevenueVnd']
                - ($d['platformPromoCostVnd'] + $d['driverIncentiveCostVnd'] + $d['platformRefundCostVnd'] + $d['otherVariableCostVnd']);

            $d['finalContributionMarginVnd'] = ($d['unknownPaymentCostOrderCount'] === 0)
                ? ($d['provisionalContributionMarginVnd'] - $d['knownPaymentProcessingCostVnd'])
                : null;

            foreach ($totals as $k => $_) {
                $totals[$k] += $d[$k];
            }
            $dailyList[] = $d;
        }
        unset($d);

        $finalContributionMarginVnd = ($totals['unknownPaymentCostOrderCount'] === 0)
            ? ($totals['provisionalContributionMarginVnd'] - $totals['knownPaymentProcessingCostVnd'])
            : null;

        return [
            'totals' => $totals,
            'finalContributionMarginVnd' => $finalContributionMarginVnd,
            'daily' => $dailyList,
        ];
    }

    public static function getSummary(PDO $pdo, array $viewer, array $query = [], ?int $nowTs = null): array {
        self::assertAdmin($viewer);
        $window = self::resolveDateWindow($query, $nowTs);
        $current = self::buildAggregatedReport($pdo, $window, $query);
        $t = $current['totals'];

        // Equal-elapsed-days comparison against previous period (`observedDays`)
        $growthFeeRevenuePercent = null;
        $comparisonCurrentFeeRevVnd = 0;
        $comparisonPreviousFeeRevVnd = 0;
        if ($window['observedDays'] > 0) {
            for ($i = 0; $i < min($window['observedDays'], count($current['daily'])); $i++) {
                $comparisonCurrentFeeRevVnd += (int)$current['daily'][$i]['netPlatformFeeRevenueVnd'];
            }
            $prevWindow = [
                'startDate' => substr($window['prevStartDateTime'], 0, 10),
                'endDate' => substr($window['prevComparisonEndDateTime'], 0, 10),
                'startDateTime' => $window['prevStartDateTime'],
                'endDateTime' => $window['prevComparisonEndDateTime'],
            ];
            $prevRep = self::buildAggregatedReport($pdo, $prevWindow, $query);
            $comparisonPreviousFeeRevVnd = (int)$prevRep['totals']['netPlatformFeeRevenueVnd'];
            if ($comparisonPreviousFeeRevVnd > 0) {
                $growthFeeRevenuePercent = round((($comparisonCurrentFeeRevVnd - $comparisonPreviousFeeRevVnd) / $comparisonPreviousFeeRevVnd) * 100.0, 2);
            }
        }

        // Current Live Partner Payables & Unremitted COD Receivables (Working Capital)
        $storeId = isset($query['storeId']) && ctype_digit((string)$query['storeId']) ? (int)$query['storeId'] : 0;
        $merchantUnpaidPayableVnd = 0;
        if (SchemaInspector::hasTable($pdo, 'merchant_settlement_periods')) {
            $mSql = 'SELECT COALESCE(SUM(remaining_payable_vnd), 0) FROM merchant_settlement_periods' . ($storeId > 0 ? ' WHERE store_id = ?' : '');
            $mSt = $pdo->prepare($mSql);
            $mSt->execute($storeId > 0 ? [$storeId] : []);
            $merchantUnpaidPayableVnd = (int)$mSt->fetchColumn();
        }

        $driverUnpaidPayableVnd = 0;
        $driverUnremittedCodVnd = 0;
        if (SchemaInspector::hasTable($pdo, 'driver_ledger_entries') && $storeId === 0) {
            $dSt = $pdo->query(
                'SELECT driver_id,
                        COALESCE(SUM(driver_payable_delta), 0) AS drv_pay,
                        COALESCE(SUM(platform_payable_delta), 0) AS plat_pay
                 FROM driver_ledger_entries
                 GROUP BY driver_id'
            );
            foreach ($dSt->fetchAll(PDO::FETCH_ASSOC) as $dr) {
                $driverUnremittedCodVnd += max(0, (int)round((float)$dr['drv_pay']));
                $driverUnpaidPayableVnd += max(0, (int)round((float)$dr['plat_pay']));
            }
        }

        // Pending Refund Requests awaiting manual bank transfer
        $pendingRefundsVnd = 0;
        if (SchemaInspector::hasTable($pdo, 'refund_requests')) {
            $rSt = $pdo->query("SELECT COALESCE(SUM(amount), 0) FROM refund_requests WHERE status IN ('pending_review', 'approved')");
            $pendingRefundsVnd = (int)round((float)$rSt->fetchColumn());
        }

        $completedCnt = $t['completedOrdersCount'];
        $avgCompletedOrderVnd = $completedCnt > 0 ? intdiv($t['completedOrderValueVnd'], $completedCnt) : 0;
        $provisionalMarginPerOrderVnd = $completedCnt > 0 ? intdiv($t['provisionalContributionMarginVnd'], $completedCnt) : 0;
        $takeRateBps = $t['itemsGrossVnd'] > 0
            ? (int)round(($t['netPlatformFeeRevenueVnd'] * 10000.0) / $t['itemsGrossVnd'])
            : null;

        // Top partner debt breakdown for chart
        $partnerDebts = [];
        if (SchemaInspector::hasTable($pdo, 'merchant_settlement_periods')) {
            $pdSt = $pdo->query(
                'SELECT s.id AS store_id, s.name AS partner_name, COALESCE(SUM(msp.remaining_payable_vnd), 0) AS remaining_vnd
                 FROM merchant_settlement_periods msp
                 JOIN stores s ON s.id = msp.store_id
                 GROUP BY s.id, s.name
                 HAVING COALESCE(SUM(msp.remaining_payable_vnd), 0) > 0
                 ORDER BY remaining_vnd DESC
                 LIMIT 8'
            );
            foreach ($pdSt->fetchAll(PDO::FETCH_ASSOC) as $pd) {
                $partnerDebts[] = [
                    'partnerType' => 'MERCHANT_PAYABLE',
                    'partnerId' => (string)$pd['store_id'],
                    'partnerName' => (string)$pd['partner_name'],
                    'amountVnd' => (int)$pd['remaining_vnd'],
                ];
            }
        }

        return [
            'timezone' => 'Asia/Ho_Chi_Minh (+07:00)',
            'reportDisclaimer' => 'Báo cáo quản trị tài chính nội bộ FoodHub (không phải báo cáo kế toán/thuế pháp định; không suy diễn số dư ngân hàng khi chưa đối soát sao kê).',
            'window' => [
                'period' => strtoupper($window['period']),
                'startDate' => $window['startDate'],
                'endDate' => $window['endDate'],
                'observedDays' => $window['observedDays'],
            ],
            'scale' => [
                'itemsGrossVnd' => $t['itemsGrossVnd'],
                'completedOrderValueVnd' => $t['completedOrderValueVnd'], // Re-labeled cleanly: "Tổng giá trị đơn hoàn tất"
                'completedOrdersCount' => $completedCnt,
                'averageCompletedOrderVnd' => $avgCompletedOrderVnd,
                'merchantFundedDiscountVnd' => $t['merchantFundedDiscountVnd'],
            ],
            'platformRevenue' => [
                'merchantCommissionVnd' => $t['merchantCommissionVnd'],
                'customerServiceFeeVnd' => $t['customerServiceFeeVnd'],
                'shippingFeeGrossCustomerPaidVnd' => $t['shippingFeeGrossVnd'],
                'driverPayoutLockedOnOrdersVnd' => $t['driverPayableOrdersVnd'],
                'deliverySpreadVnd' => $t['deliverySpreadVnd'],
                'feeReversalsVnd' => $t['feeReversalsVnd'],
                'netPlatformFeeRevenueVnd' => $t['netPlatformFeeRevenueVnd'],
                'comparisonCurrentVnd' => $comparisonCurrentFeeRevVnd,
                'comparisonPreviousVnd' => $comparisonPreviousFeeRevVnd,
                'growthPercent' => $growthFeeRevenuePercent,
            ],
            'costs' => [
                'platformPromoCostVnd' => $t['platformPromoCostVnd'],
                'knownPaymentProcessingCostVnd' => $t['knownPaymentProcessingCostVnd'],
                'paymentProcessingCostStatus' => $t['unknownPaymentCostOrderCount'] > 0 ? 'PARTIALLY_UNKNOWN' : 'ALL_KNOWN',
                'driverIncentiveCostVnd' => $t['driverIncentiveCostVnd'],
                'platformRefundCostVnd' => $t['platformRefundCostVnd'],
                'otherVariableCostVnd' => $t['otherVariableCostVnd'],
                'totalKnownVariableCostVnd' => $t['totalKnownCostVnd'],
            ],
            'efficiency' => [
                'provisionalContributionMarginVnd' => $t['provisionalContributionMarginVnd'],
                'finalContributionMarginVnd' => $current['finalContributionMarginVnd'],
                'provisionalMarginPerOrderVnd' => $provisionalMarginPerOrderVnd,
                'takeRateOnItemsGrossBps' => $takeRateBps,
                'takeRatePercent' => $takeRateBps !== null ? round($takeRateBps / 100.0, 2) : null,
                'takeRateDenominatorLabel' => 'itemsGrossVnd (Tổng giá trị món trước giảm giá)',
                'incompleteFinancialDataOrdersCount' => $t['legacyUnallocatedCount'] + $t['unknownPaymentCostOrderCount'],
                'legacyUnallocatedCompletedCount' => $t['legacyUnallocatedCount'],
                'legacyUnallocatedGmvVnd' => $t['legacyUnallocatedGmvVnd'],
                'unknownPaymentCostOrderCount' => $t['unknownPaymentCostOrderCount'],
            ],
            'workingCapitalAndCashFlow' => [
                'merchantUnpaidPayableVnd' => $merchantUnpaidPayableVnd,
                'driverUnpaidPayableVnd' => $driverUnpaidPayableVnd,
                'driverUnremittedCodReceivableVnd' => $driverUnremittedCodVnd,
                'pendingRefundObligationVnd' => $pendingRefundsVnd,
                'actualCashCollectedInPeriodVnd' => $t['actualCashInVnd'],
                'actualCashDisbursedInPeriodVnd' => $t['actualCashOutVnd'],
                'reconciliationGapVnd' => $driverUnremittedCodVnd + $pendingRefundsVnd,
            ],
            'partnerDebts' => $partnerDebts,
        ];
    }

    public static function getDailySeries(PDO $pdo, array $viewer, array $query = [], ?int $nowTs = null): array {
        self::assertAdmin($viewer);
        $window = self::resolveDateWindow($query, $nowTs);
        $report = self::buildAggregatedReport($pdo, $window, $query);
        return [
            'window' => [
                'period' => strtoupper($window['period']),
                'startDate' => $window['startDate'],
                'endDate' => $window['endDate'],
            ],
            'daily' => $report['daily'],
        ];
    }

    // =========================================================================
    // 3. ROLE-SCOPED PER-ORDER FINANCIAL DETAIL & CSV EXPORT (Section 11 & 9)
    // =========================================================================

    public static function getOrderFinancialDetail(PDO $pdo, array $viewer, int $orderId): array {
        $oStmt = $pdo->prepare(
            'SELECT o.*, s.name AS store_name, de.driver_id, dr.user_id AS driver_user_id
             FROM orders o
             JOIN stores s ON s.id = o.store_id
             LEFT JOIN deliveries de ON de.order_id = o.id
             LEFT JOIN drivers dr ON dr.id = de.driver_id
             WHERE o.id = ? LIMIT 1'
        );
        $oStmt->execute([$orderId]);
        $ord = $oStmt->fetch(PDO::FETCH_ASSOC);
        if (!$ord) {
            throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
        }

        $role = (string)($viewer['role'] ?? '');
        $viewerId = (int)($viewer['id'] ?? 0);
        $storeId = (int)$ord['store_id'];

        $isAdmin = $role === 'admin';
        $isStoreManager = ($role === 'seller' && StoreHoursService::canManageStore($pdo, $viewer, $storeId, ['owner', 'manager']));
        $isAssignedDriver = ($role === 'driver' && !empty($ord['driver_user_id']) && (int)$ord['driver_user_id'] === $viewerId);
        $isCustomer = ($role === 'customer' && (int)$ord['customer_id'] === $viewerId);

        if (!$isAdmin && !$isStoreManager && !$isAssignedDriver && !$isCustomer) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không có quyền xem thông tin tài chính của đơn hàng này.');
        }

        $snap = null;
        if (SchemaInspector::hasTable($pdo, 'order_financial_snapshots')) {
            $sStmt = $pdo->prepare('SELECT * FROM order_financial_snapshots WHERE order_id = ? LIMIT 1');
            $sStmt->execute([$orderId]);
            $snap = $sStmt->fetch(PDO::FETCH_ASSOC) ?: null;
        }

        if ($snap === null) {
            return [
                'orderId' => (string)$orderId,
                'orderCode' => (string)$ord['code'],
                'status' => strtoupper((string)$ord['status']),
                'allocationStatus' => 'LEGACY_UNALLOCATED',
                'message' => 'Đơn hàng lịch sử được tạo trước khi áp dụng bộ snapshot phân bổ phí (không tự suy diễn hoa hồng lịch sử).',
                'customerPayableVnd' => (int)round((float)$ord['total_amount']),
            ];
        }

        // Strict Role Scoping (Section 11): Seller & Driver see ONLY their own slice!
        if ($isStoreManager && !$isAdmin) {
            return [
                'orderId' => (string)$orderId,
                'orderCode' => (string)$ord['code'],
                'status' => strtoupper((string)$ord['status']),
                'allocationStatus' => strtoupper((string)$snap['recognition_state']),
                'feePolicyCode' => (string)$snap['fee_policy_code'],
                'itemsGrossVnd' => (int)$snap['items_gross_vnd'],
                'merchantFundedDiscountVnd' => (int)$snap['merchant_funded_item_discount_vnd'] + (int)$snap['merchant_funded_shipping_discount_vnd'],
                'commissionBaseVnd' => (int)$snap['commission_base_vnd'],
                'commissionRateBps' => (int)$snap['commission_rate_bps'],
                'merchantCommissionVnd' => (int)$snap['merchant_commission_vnd'],
                'merchantPayableVnd' => (int)$snap['merchant_payable_vnd'],
            ];
        }

        if ($isAssignedDriver && !$isAdmin) {
            return [
                'orderId' => (string)$orderId,
                'orderCode' => (string)$ord['code'],
                'status' => strtoupper((string)$ord['status']),
                'paymentMethod' => strtoupper((string)$snap['payment_method']),
                'shippingFeeGrossVnd' => (int)$snap['shipping_fee_gross_vnd'],
                'driverPayoutRateBps' => (int)$snap['driver_payout_rate_bps'],
                'driverPayableVnd' => (int)$snap['driver_payable_vnd'],
                'codToCollectVnd' => $snap['payment_method'] === 'cash' ? (int)$snap['customer_payable_vnd'] : 0,
            ];
        }

        if ($isCustomer && !$isAdmin) {
            return [
                'orderId' => (string)$orderId,
                'orderCode' => (string)$ord['code'],
                'status' => strtoupper((string)$ord['status']),
                'itemsGrossVnd' => (int)$snap['items_gross_vnd'],
                'shippingFeeGrossVnd' => (int)$snap['shipping_fee_gross_vnd'],
                'customerServiceFeeGrossVnd' => (int)$snap['customer_service_fee_gross_vnd'],
                'totalDiscountVnd' => (int)$snap['merchant_funded_item_discount_vnd'] + (int)$snap['merchant_funded_shipping_discount_vnd'] + (int)$snap['platform_funded_discount_vnd'],
                'taxAmountVnd' => (int)$snap['tax_amount_vnd'],
                'customerPayableVnd' => (int)$snap['customer_payable_vnd'],
            ];
        }

        // Full Admin Governance Breakdown
        $paidStmt = $pdo->prepare("SELECT COALESCE(SUM(amount), 0) FROM payments WHERE order_id = ? AND status IN ('paid', 'refunded')");
        $paidStmt->execute([$orderId]);
        $customerPaidActualVnd = (int)round((float)$paidStmt->fetchColumn());

        $refunds = [];
        if (SchemaInspector::hasTable($pdo, 'refund_requests')) {
            $rfStmt = $pdo->prepare('SELECT * FROM refund_requests WHERE order_id = ? ORDER BY id DESC');
            $rfStmt->execute([$orderId]);
            foreach ($rfStmt->fetchAll(PDO::FETCH_ASSOC) as $rf) {
                $refunds[] = [
                    'id' => (string)$rf['id'],
                    'amountVnd' => (int)round((float)$rf['amount']),
                    'status' => strtoupper((string)$rf['status']),
                    'refundScope' => strtoupper((string)($rf['refund_scope'] ?? 'full')),
                    'merchantBorneVnd' => (int)($rf['merchant_borne_vnd'] ?? 0),
                    'platformBorneVnd' => (int)($rf['platform_borne_vnd'] ?? 0),
                    'commissionReversedVnd' => (int)($rf['commission_reversed_vnd'] ?? 0),
                    'serviceFeeReversedVnd' => (int)($rf['service_fee_reversed_vnd'] ?? 0),
                    'refundReference' => $rf['refund_reference'] ?? null,
                ];
            }
        }

        $ledgerHistory = [];
        if (SchemaInspector::hasTable($pdo, 'platform_financial_entries')) {
            $leStmt = $pdo->prepare('SELECT * FROM platform_financial_entries WHERE order_id = ? ORDER BY id ASC');
            $leStmt->execute([$orderId]);
            foreach ($leStmt->fetchAll(PDO::FETCH_ASSOC) as $le) {
                $ledgerHistory[] = [
                    'id' => (string)$le['id'],
                    'category' => strtoupper((string)$le['entry_category']),
                    'direction' => strtoupper((string)$le['direction']),
                    'amountVnd' => (int)$le['amount_vnd'],
                    'effectiveAt' => (string)$le['effective_at'],
                    'referenceCode' => $le['reference_code'] ?? null,
                    'description' => (string)$le['description'],
                ];
            }
        }

        $merchantSettleStatus = 'UNALLOCATED';
        if (SchemaInspector::hasTable($pdo, 'merchant_ledger_entries') && SchemaInspector::hasTable($pdo, 'merchant_settlement_periods')) {
            $msStmt = $pdo->prepare(
                "SELECT msp.period_code, msp.status
                 FROM merchant_ledger_entries mle
                 JOIN merchant_settlement_periods msp ON msp.id = mle.settlement_period_id
                 WHERE mle.order_id = ? AND mle.entry_type = 'order_receivable'
                 LIMIT 1"
            );
            $msStmt->execute([$orderId]);
            $msRow = $msStmt->fetch(PDO::FETCH_ASSOC);
            if ($msRow) {
                $merchantSettleStatus = strtoupper((string)$msRow['status']) . ' (' . $msRow['period_code'] . ')';
            }
        }

        return [
            'orderId' => (string)$orderId,
            'orderCode' => (string)$ord['code'],
            'storeId' => (string)$storeId,
            'storeName' => (string)$ord['store_name'],
            'orderStatus' => strtoupper((string)$ord['status']),
            'paymentMethod' => strtoupper((string)$snap['payment_method']),
            'recognitionState' => strtoupper((string)$snap['recognition_state']),
            'feePolicyCode' => (string)$snap['fee_policy_code'],
            'lockedAt' => (string)$snap['locked_at'],
            'recognizedAt' => $snap['recognized_at'] ?? null,
            'customerPayableVnd' => (int)$snap['customer_payable_vnd'],
            'customerPaidActualVnd' => $customerPaidActualVnd,
            'itemsGrossVnd' => (int)$snap['items_gross_vnd'],
            'merchantFundedItemDiscountVnd' => (int)$snap['merchant_funded_item_discount_vnd'],
            'merchantFundedShippingDiscountVnd' => (int)$snap['merchant_funded_shipping_discount_vnd'],
            'platformItemDiscountVnd' => (int)$snap['platform_item_discount_vnd'],
            'platformShippingDiscountVnd' => (int)$snap['platform_shipping_discount_vnd'],
            'platformServiceFeeDiscountVnd' => (int)$snap['platform_service_fee_discount_vnd'],
            'platformFundedDiscountVnd' => (int)$snap['platform_funded_discount_vnd'],
            'voucherCode' => $snap['voucher_code'] ?? null,
            'voucherFundingSource' => strtoupper((string)$snap['voucher_funding_source']),
            'commissionBaseVnd' => (int)$snap['commission_base_vnd'],
            'commissionRateBps' => (int)$snap['commission_rate_bps'],
            'merchantCommissionVnd' => (int)$snap['merchant_commission_vnd'],
            'merchantPayableVnd' => (int)$snap['merchant_payable_vnd'],
            'shippingFeeGrossVnd' => (int)$snap['shipping_fee_gross_vnd'],
            'driverPayoutRateBps' => (int)$snap['driver_payout_rate_bps'],
            'driverPayableVnd' => (int)$snap['driver_payable_vnd'],
            'deliverySpreadVnd' => (int)$snap['delivery_spread_vnd'],
            'customerServiceFeeGrossVnd' => (int)$snap['customer_service_fee_gross_vnd'],
            'taxMode' => strtoupper((string)$snap['tax_mode']),
            'taxAmountVnd' => (int)$snap['tax_amount_vnd'],
            'paymentCostStatus' => strtoupper((string)$snap['payment_cost_status']),
            'paymentProcessingCostVnd' => $snap['payment_processing_cost_vnd'] !== null ? (int)$snap['payment_processing_cost_vnd'] : null,
            'provisionalContributionMarginVnd' => (int)$snap['provisional_contribution_margin_vnd'],
            'finalContributionMarginVnd' => $snap['final_contribution_margin_vnd'] !== null ? (int)$snap['final_contribution_margin_vnd'] : null,
            'balanceCheckDeltaVnd' => (int)$snap['balance_check_delta_vnd'],
            'merchantSettlementStatus' => $merchantSettleStatus,
            'refunds' => $refunds,
            'ledgerHistory' => $ledgerHistory,
        ];
    }

    public static function exportCsv(PDO $pdo, array $viewer, array $query = [], ?int $nowTs = null): array {
        self::assertAdmin($viewer);
        $type = strtolower(trim((string)($query['type'] ?? 'orders')));
        $window = self::resolveDateWindow($query, $nowTs);

        $fp = fopen('php://temp', 'r+');
        // UTF-8 BOM so Excel displays Vietnamese diacritics properly
        fwrite($fp, "\xEF\xBB\xBF");
        $rowsCount = 0;

        if ($type === 'summary_daily') {
            fputcsv($fp, [
                'Ngay', 'SoDonHoanTat', 'TienMonGross_VND', 'TongGiaTriDonHoanTat_VND',
                'HoaHongQuan_VND', 'PhiDichVuKhach_VND', 'PhiShipKhachTra_VND', 'PhaiTraShipper_VND',
                'ChenhLechShip_VND', 'DaoThuPhi_VND', 'ThuPhiRongFoodHub_VND',
                'ChiPhiVoucherFoodHub_VND', 'PhiCongThanhToanDaBiet_VND', 'ThuongShipper_VND',
                'ChiPhiHoanTienFoodHub_VND', 'LaiDongGopTamTinh_VND', 'TienThucThu_VND', 'TienThucChi_VND',
            ]);
            $rep = self::buildAggregatedReport($pdo, $window, $query);
            foreach ($rep['daily'] as $d) {
                fputcsv($fp, [
                    $d['date'], $d['completedOrdersCount'], $d['itemsGrossVnd'], $d['completedOrderValueVnd'],
                    $d['merchantCommissionVnd'], $d['customerServiceFeeVnd'], $d['shippingFeeGrossVnd'], $d['driverPayableOrdersVnd'],
                    $d['deliverySpreadVnd'], $d['feeReversalsVnd'], $d['netPlatformFeeRevenueVnd'],
                    $d['platformPromoCostVnd'], $d['knownPaymentProcessingCostVnd'], $d['driverIncentiveCostVnd'],
                    $d['platformRefundCostVnd'], $d['provisionalContributionMarginVnd'], $d['actualCashInVnd'], $d['actualCashOutVnd'],
                ]);
                $rowsCount++;
            }
            $filename = 'foodhub_tong_hop_ngay_' . $window['startDate'] . '_' . $window['endDate'] . '.csv';
        } elseif ($type === 'driver_ledger') {
            fputcsv($fp, [
                'EntryID', 'DriverID', 'OrderID', 'LoaiButToan', 'PhiShipKhachTra_VND',
                'ThuLaoShipper_VND', 'CODThuHo_VND', 'DeltaPhaiThuCOD_VND', 'DeltaPhaiTraShipper_VND',
                'MaThamChieu', 'MoTa', 'ThoiGian',
            ]);
            if (SchemaInspector::hasTable($pdo, 'driver_ledger_entries')) {
                $dlSt = $pdo->prepare('SELECT * FROM driver_ledger_entries WHERE created_at BETWEEN ? AND ? ORDER BY id DESC LIMIT 2000');
                $dlSt->execute([$window['startDateTime'], $window['endDateTime']]);
                foreach ($dlSt->fetchAll(PDO::FETCH_ASSOC) as $dl) {
                    fputcsv($fp, [
                        $dl['id'], $dl['driver_id'], $dl['order_id'] ?? '', $dl['entry_type'],
                        $dl['shipping_fee_paid_by_customer'], $dl['driver_earning_amount'], $dl['cod_collected_amount'],
                        $dl['driver_payable_delta'], $dl['platform_payable_delta'],
                        $dl['reference_code'] ?? '', $dl['description'], $dl['created_at'],
                    ]);
                    $rowsCount++;
                }
            }
            $filename = 'foodhub_so_cong_no_shipper_' . $window['startDate'] . '_' . $window['endDate'] . '.csv';
        } elseif ($type === 'merchant_settlements') {
            fputcsv($fp, [
                'MaKy', 'MaQuan', 'TenQuan', 'TuNgay', 'DenNgay', 'TienMonGross_VND',
                'GiamGiaQuan_VND', 'HoaHongFoodHub_VND', 'KhauTruHoanTien_VND',
                'PhaiTraRong_VND', 'DaChiTra_VND', 'ConPhaiTra_VND', 'TrangThai',
            ]);
            $bundle = MerchantSettlementService::listSettlements($pdo, $viewer, array_merge($query, ['limit' => 500]));
            foreach ($bundle['periods'] as $p) {
                fputcsv($fp, [
                    $p['periodCode'], $p['storeId'], $p['storeName'], $p['periodStart'], $p['periodEnd'],
                    $p['itemsGrossVnd'], $p['merchantDiscountVnd'], $p['commissionVnd'], $p['refundDeductionVnd'],
                    $p['netPayableVnd'], $p['paidAmountVnd'], $p['remainingPayableVnd'], $p['status'],
                ]);
                $rowsCount++;
            }
            $filename = 'foodhub_doi_soat_nha_hang_' . $window['startDate'] . '_' . $window['endDate'] . '.csv';
        } else {
            fputcsv($fp, [
                'OrderID', 'MaDon', 'TenQuan', 'PhuongThuc', 'TrangThaiGhiNhan', 'NgayHoanTat',
                'ChinhSachPhi', 'TienMonGross_VND', 'GiamGiaQuan_VND', 'VoucherFoodHub_VND',
                'CoSoHoaHong_VND', 'HoaHong_VND', 'PhaiTraQuan_VND', 'PhiShipKhachTra_VND',
                'PhaiTraShipper_VND', 'ChenhLechShip_VND', 'PhiDichVu_VND', 'KhachPhaiTra_VND',
                'TrangThaiPhiThanhToan', 'PhiThanhToan_VND', 'LaiDongGopTamTinh_VND', 'LaiDongGopChot_VND',
            ]);
            if (SchemaInspector::hasTable($pdo, 'order_financial_snapshots')) {
                $stmt = $pdo->prepare(
                    'SELECT ofs.*, o.code AS order_code, s.name AS store_name
                     FROM order_financial_snapshots ofs
                     JOIN orders o ON o.id = ofs.order_id
                     JOIN stores s ON s.id = ofs.store_id
                     WHERE COALESCE(ofs.recognized_at, ofs.locked_at) BETWEEN ? AND ?
                     ORDER BY ofs.order_id DESC
                     LIMIT 2000'
                );
                $stmt->execute([$window['startDateTime'], $window['endDateTime']]);
                foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                    fputcsv($fp, [
                        $r['order_id'], $r['order_code'], $r['store_name'], $r['payment_method'],
                        $r['recognition_state'], $r['recognized_at'] ?? '', $r['fee_policy_code'],
                        $r['items_gross_vnd'],
                        (int)$r['merchant_funded_item_discount_vnd'] + (int)$r['merchant_funded_shipping_discount_vnd'],
                        $r['platform_funded_discount_vnd'], $r['commission_base_vnd'], $r['merchant_commission_vnd'],
                        $r['merchant_payable_vnd'], $r['shipping_fee_gross_vnd'], $r['driver_payable_vnd'],
                        $r['delivery_spread_vnd'], $r['customer_service_fee_gross_vnd'], $r['customer_payable_vnd'],
                        $r['payment_cost_status'], $r['payment_processing_cost_vnd'] ?? 'UNKNOWN',
                        $r['provisional_contribution_margin_vnd'], $r['final_contribution_margin_vnd'] ?? 'PROVISIONAL',
                    ]);
                    $rowsCount++;
                }
            }
            $filename = 'foodhub_phan_bo_tai_chinh_don_' . $window['startDate'] . '_' . $window['endDate'] . '.csv';
        }

        rewind($fp);
        $csvContent = (string)stream_get_contents($fp);
        fclose($fp);

        return [
            'filename' => $filename,
            'mimeType' => 'text/csv;charset=utf-8',
            'rowsCount' => $rowsCount,
            'csv' => $csvContent,
            'csvContent' => $csvContent,
        ];
    }
}

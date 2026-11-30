<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';
require_once __DIR__ . '/StoreHoursService.php';
require_once __DIR__ . '/FinancialEngineService.php';

/**
 * Section 9 Service: Merchant Financial Ledger, Settlement Periods, Verified Payouts (Partial/Full/Reversal),
 * Store Owner Financial Transparency (`GET /stores/mine/finance`, `GET /stores/mine/settlements`),
 * and Discrepancy Inquiries (`POST /stores/mine/settlement-inquiries`).
 *
 * Strict Governance Rules:
 * - Creating/closing a settlement period (`status = 'closed_pending_payout'`) NEVER marks it as paid!
 * - Recording a payout (`POST /admin/merchant-settlements/{id}/payouts`) requires `referenceCode` + `idempotencyKey`,
 *   supports partial (`partially_paid`) and full (`paid`) payouts, and NEVER reduces FoodHub's earned fee revenue!
 * - Reversals create linked opposite entries (`reversal_of_payout_id` / `reversal_of_entry_id`) without deleting history.
 */
final class MerchantSettlementService {
    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    public static function getOrCreateOpenPeriod(PDO $pdo, int $storeId, int $nowTs): int {
        $periodCode = date('o-\WW', $nowTs);
        $lock = self::forUpdate($pdo);
        $find = $pdo->prepare('SELECT id, status FROM merchant_settlement_periods WHERE store_id = ? AND period_code = ? LIMIT 1' . $lock);
        $find->execute([$storeId, $periodCode]);
        $row = $find->fetch(PDO::FETCH_ASSOC);
        if ($row) {
            if ($row['status'] === 'open') {
                return (int)$row['id'];
            }
            $periodCode .= '-R' . date('dHi', $nowTs) . '-' . random_int(10, 99);
        }

        $mondayTs = strtotime('monday this week', $nowTs) ?: $nowTs;
        $sundayTs = strtotime('sunday this week 23:59:59', $nowTs) ?: ($nowTs + 6 * 86400);
        $nowStr = self::nowStr($nowTs);

        $pdo->prepare(
            'INSERT INTO merchant_settlement_periods
             (store_id, period_code, period_start, period_end, status, created_at, updated_at)
             VALUES (?, ?, ?, ?, \'open\', ?, ?)'
        )->execute([
            $storeId,
            $periodCode,
            date('Y-m-d 00:00:00', $mondayTs),
            date('Y-m-d 23:59:59', $sundayTs),
            $nowStr,
            $nowStr,
        ]);
        return (int)$pdo->lastInsertId();
    }

    public static function recomputePeriodTotals(PDO $pdo, int $periodId, string $nowStr): array {
        $aggStmt = $pdo->prepare(
            "SELECT
                COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN items_gross_vnd ELSE 0 END), 0) AS items_gross,
                COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN merchant_discount_vnd ELSE 0 END), 0) AS merch_disc,
                COALESCE(SUM(commission_vnd), 0) AS comm_vnd,
                COALESCE(SUM(CASE WHEN entry_type = 'refund_chargeback' THEN ABS(payable_delta_vnd) ELSE 0 END), 0) AS refund_ded,
                COALESCE(SUM(CASE WHEN entry_type IN ('manual_adjustment', 'reversal') THEN payable_delta_vnd ELSE 0 END), 0) AS adj_vnd,
                COALESCE(SUM(payable_delta_vnd), 0) AS net_payable
             FROM merchant_ledger_entries
             WHERE settlement_period_id = ?"
        );
        $aggStmt->execute([$periodId]);
        $agg = $aggStmt->fetch(PDO::FETCH_ASSOC) ?: [];

        $payStmt = $pdo->prepare(
            "SELECT COALESCE(SUM(amount_vnd), 0)
             FROM merchant_payouts
             WHERE settlement_period_id = ? AND status IN ('recorded_paid', 'reversed')"
        );
        $payStmt->execute([$periodId]);
        $paidVnd = (int)$payStmt->fetchColumn();

        $netPayableVnd = (int)($agg['net_payable'] ?? 0);
        $remainingVnd = max(0, $netPayableVnd - $paidVnd);

        $curStmt = $pdo->prepare('SELECT status FROM merchant_settlement_periods WHERE id = ? LIMIT 1');
        $curStmt->execute([$periodId]);
        $curStatus = (string)($curStmt->fetchColumn() ?: 'open');

        $nextStatus = $curStatus;
        if ($curStatus !== 'open') {
            if ($paidVnd <= 0) {
                $nextStatus = 'closed_pending_payout';
            } elseif ($remainingVnd === 0 && $netPayableVnd > 0) {
                $nextStatus = 'paid';
            } else {
                $nextStatus = 'partially_paid';
            }
        }

        $pdo->prepare(
            'UPDATE merchant_settlement_periods
             SET items_gross_vnd = ?, merchant_discount_vnd = ?, commission_vnd = ?,
                 refund_deduction_vnd = ?, adjustment_vnd = ?, net_payable_vnd = ?,
                 paid_amount_vnd = ?, remaining_payable_vnd = ?, status = ?, updated_at = ?
             WHERE id = ?'
        )->execute([
            (int)($agg['items_gross'] ?? 0),
            (int)($agg['merch_disc'] ?? 0),
            (int)($agg['comm_vnd'] ?? 0),
            (int)($agg['refund_ded'] ?? 0),
            (int)($agg['adj_vnd'] ?? 0),
            $netPayableVnd,
            $paidVnd,
            $remainingVnd,
            $nextStatus,
            $nowStr,
            $periodId,
        ]);

        return [
            'netPayableVnd' => $netPayableVnd,
            'paidAmountVnd' => $paidVnd,
            'remainingPayableVnd' => $remainingVnd,
            'status' => $nextStatus,
        ];
    }

    public static function recordOrderReceivableOnce(
        PDO $pdo,
        int $storeId,
        int $orderId,
        string $orderCode,
        int $itemsGrossVnd,
        int $merchantDiscountVnd,
        int $commissionVnd,
        int $merchantPayableVnd,
        ?int $actorUserId = null,
        ?int $nowTs = null
    ): void {
        if (!SchemaInspector::hasTable($pdo, 'merchant_ledger_entries')) {
            return;
        }
        $eventKey = "order:$orderId:merchant_receivable";
        $chk = $pdo->prepare('SELECT id FROM merchant_ledger_entries WHERE event_key = ? LIMIT 1');
        $chk->execute([$eventKey]);
        if ($chk->fetchColumn()) {
            return;
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $periodId = self::getOrCreateOpenPeriod($pdo, $storeId, $now);

        $pdo->prepare(
            'INSERT INTO merchant_ledger_entries
             (store_id, order_id, settlement_period_id, event_key, entry_type,
              items_gross_vnd, merchant_discount_vnd, commission_vnd, payable_delta_vnd,
              description, effective_at, created_by_user_id, created_at)
             VALUES (?, ?, ?, ?, \'order_receivable\', ?, ?, ?, ?, ?, ?, ?, ?)'
        )->execute([
            $storeId,
            $orderId,
            $periodId,
            $eventKey,
            $itemsGrossVnd,
            $merchantDiscountVnd,
            $commissionVnd,
            $merchantPayableVnd,
            " Khoản phải trả nhà hàng từ đơn hoàn tất #$orderCode",
            $nowStr,
            $actorUserId,
            $nowStr,
        ]);

        self::recomputePeriodTotals($pdo, $periodId, $nowStr);
    }

    public static function recordRefundChargebackOnce(
        PDO $pdo,
        int $storeId,
        int $orderId,
        int $refundRequestId,
        string $orderCode,
        int $merchantBorneVnd,
        int $commissionReversedVnd,
        string $referenceCode,
        int $actorUserId,
        ?int $nowTs = null
    ): void {
        if ($merchantBorneVnd <= 0 || !SchemaInspector::hasTable($pdo, 'merchant_ledger_entries')) {
            return;
        }
        $eventKey = "refund:$refundRequestId:merchant_chargeback";
        $chk = $pdo->prepare('SELECT id FROM merchant_ledger_entries WHERE event_key = ? LIMIT 1');
        $chk->execute([$eventKey]);
        if ($chk->fetchColumn()) {
            return;
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $periodId = self::getOrCreateOpenPeriod($pdo, $storeId, $now);

        $pdo->prepare(
            'INSERT INTO merchant_ledger_entries
             (store_id, order_id, settlement_period_id, event_key, entry_type,
              items_gross_vnd, merchant_discount_vnd, commission_vnd, payable_delta_vnd,
              reference_code, description, effective_at, created_by_user_id, created_at)
             VALUES (?, ?, ?, ?, \'refund_chargeback\', 0, 0, ?, ?, ?, ?, ?, ?, ?)'
        )->execute([
            $storeId,
            $orderId,
            $periodId,
            $eventKey,
            -$commissionReversedVnd,
            -$merchantBorneVnd,
            $referenceCode,
            "Khấu trừ hoàn tiền nhà hàng chịu cho đơn #$orderCode",
            $nowStr,
            $actorUserId,
            $nowStr,
        ]);

        self::recomputePeriodTotals($pdo, $periodId, $nowStr);
    }

    /**
     * Admin closes an open period (or creates & closes a date-bounded period) so it enters `closed_pending_payout`.
     * CRITICAL RULE: NEVER marks the period as `'paid'` merely because a settlement period was created/closed!
     */
    public static function createOrCloseSettlementPeriod(PDO $pdo, array $actor, array $input, ?int $nowTs = null): array {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được lập và chốt kỳ đối soát nhà hàng.');
        }
        if (!SchemaInspector::hasTable($pdo, 'merchant_settlement_periods')) {
            throw new FoodHubDomainException(503, 'MERCHANT_SETTLEMENT_SCHEMA_MISSING', 'Bảng đối soát nhà hàng chưa sẵn sàng.');
        }

        $storeId = (int)($input['storeId'] ?? 0);
        $periodId = isset($input['periodId']) && is_numeric($input['periodId']) ? (int)$input['periodId'] : 0;
        $note = mb_substr(trim((string)($input['note'] ?? 'Chốt kỳ đối soát chờ thanh toán')), 0, 500, 'UTF-8');

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $pdo->beginTransaction();
        try {
            if ($periodId > 0) {
                $pStmt = $pdo->prepare('SELECT * FROM merchant_settlement_periods WHERE id = ?' . $lock);
                $pStmt->execute([$periodId]);
                $period = $pStmt->fetch(PDO::FETCH_ASSOC);
                if (!$period) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(404, 'PERIOD_NOT_FOUND', 'Không tìm thấy kỳ đối soát nhà hàng.');
                }
                $storeId = (int)$period['store_id'];
            } else {
                if ($storeId <= 0) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(422, 'INVALID_STORE_ID', 'Vui lòng chọn nhà hàng để lập kỳ đối soát.');
                }
                $openStmt = $pdo->prepare("SELECT * FROM merchant_settlement_periods WHERE store_id = ? AND status = 'open' ORDER BY id ASC LIMIT 1" . $lock);
                $openStmt->execute([$storeId]);
                $period = $openStmt->fetch(PDO::FETCH_ASSOC);
                if (!$period) {
                    $newPid = self::getOrCreateOpenPeriod($pdo, $storeId, $now);
                    $pStmt = $pdo->prepare('SELECT * FROM merchant_settlement_periods WHERE id = ?' . $lock);
                    $pStmt->execute([$newPid]);
                    $period = $pStmt->fetch(PDO::FETCH_ASSOC);
                }
                $periodId = (int)$period['id'];
            }

            if ($period['status'] !== 'open') {
                $pdo->commit();
                return [
                    'ok' => true,
                    'noop' => true,
                    'periodId' => (string)$periodId,
                    'status' => strtoupper((string)$period['status']),
                ];
            }

            // Attach any unallocated ledger entries of this store up to period_end
            $pdo->prepare(
                'UPDATE merchant_ledger_entries
                 SET settlement_period_id = ?
                 WHERE store_id = ? AND settlement_period_id IS NULL AND effective_at <= ?'
            )->execute([$periodId, $storeId, $period['period_end']]);

            $pdo->prepare(
                "UPDATE merchant_settlement_periods
                 SET status = 'closed_pending_payout', closed_by_user_id = ?, closed_at = ?, note = ?, updated_at = ?
                 WHERE id = ?"
            )->execute([(int)$actor['id'], $nowStr, $note, $nowStr, $periodId]);

            $totals = self::recomputePeriodTotals($pdo, $periodId, $nowStr);

            FinancialEngineService::writeAuditLog(
                $pdo,
                (int)$actor['id'],
                'admin',
                'close_merchant_settlement_period',
                'merchant_settlement_period',
                (string)$periodId,
                $storeId,
                null,
                $note,
                ['status' => 'open'],
                ['status' => $totals['status'], 'netPayableVnd' => $totals['netPayableVnd'], 'remainingPayableVnd' => $totals['remainingPayableVnd']],
                $now
            );

            $pdo->commit();
            return [
                'ok' => true,
                'periodId' => (string)$periodId,
                'status' => strtoupper($totals['status']),
                'netPayableVnd' => $totals['netPayableVnd'],
                'paidAmountVnd' => $totals['paidAmountVnd'],
                'remainingPayableVnd' => $totals['remainingPayableVnd'],
            ];
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }
    }

    /**
     * Admin records a verified manual payout (partial or full) OR reverses an erroneous payout
     * (`POST /admin/merchant-settlements/{periodId}/payouts`).
     *
     * Enforces:
     * - DB-backed `idempotencyKey` (`UNIQUE(idempotency_key)`) + `payload_hash` (same key/same payload -> 200 replay;
     *   same key/different payload -> 409 conflict).
     * - Row lock on `merchant_settlement_periods` so concurrent payouts NEVER exceed `remaining_payable_vnd`.
     * - Recording a payout writes `cash_paid_merchant` cash-out ONLY (NEVER mutates FoodHub's fee revenue!).
     */
    public static function recordOrReverseMerchantPayout(
        PDO $pdo,
        array $actor,
        int $periodId,
        array $input,
        ?int $nowTs = null
    ): array {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được phép ghi nhận chi trả đối soát nhà hàng.');
        }
        if (!SchemaInspector::hasTable($pdo, 'merchant_payouts')) {
            throw new FoodHubDomainException(503, 'PAYOUT_SCHEMA_MISSING', 'Bảng ghi nhận chi trả nhà hàng chưa sẵn sàng.');
        }

        $rawAction = strtolower(trim((string)($input['action'] ?? $input['payoutType'] ?? 'payout')));
        $action = in_array($rawAction, ['reverse', 'reversal'], true) ? 'reverse' : 'payout';
        $idemKey = trim((string)($input['idempotencyKey'] ?? ($_SERVER['HTTP_IDEMPOTENCY_KEY'] ?? '')));
        if ($idemKey === '' || strlen($idemKey) > 120) {
            throw new FoodHubDomainException(422, 'IDEMPOTENCY_KEY_REQUIRED', 'Thao tác chi trả đối soát bắt buộc có idempotencyKey hợp lệ.');
        }

        $reference = mb_substr(trim((string)($input['referenceCode'] ?? '')), 0, 180, 'UTF-8');
        $proofNote = mb_substr(trim((string)($input['note'] ?? $input['proofNote'] ?? '')), 0, 500, 'UTF-8');
        $payoutMethod = mb_substr(trim((string)($input['payoutMethod'] ?? 'bank_transfer_manual')), 0, 40, 'UTF-8');
        $amountVnd = isset($input['amountVnd']) ? (int)$input['amountVnd'] : (int)round((float)($input['amount'] ?? 0));
        $reversalOfId = isset($input['reversalOfPayoutId']) && is_numeric($input['reversalOfPayoutId']) ? (int)$input['reversalOfPayoutId'] : null;

        if (mb_strlen($reference) < 3 || mb_strlen($proofNote) < 3) {
            throw new FoodHubDomainException(422, 'PAYOUT_PROOF_REQUIRED', 'Bắt buộc nhập Mã tham chiếu giao dịch chuyển khoản và Ghi chú chứng từ.');
        }

        $payloadHash = hash('sha256', json_encode([
            'periodId' => $periodId,
            'action' => $action,
            'amountVnd' => $amountVnd,
            'reversalOfPayoutId' => $reversalOfId,
            'referenceCode' => $reference,
        ], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES));

        // Fast idempotency check before lock
        $idemStmt = $pdo->prepare('SELECT * FROM merchant_payouts WHERE idempotency_key = ? LIMIT 1');
        $idemStmt->execute([$idemKey]);
        $existing = $idemStmt->fetch(PDO::FETCH_ASSOC);
        if ($existing) {
            if ((string)$existing['payload_hash'] !== $payloadHash) {
                throw new FoodHubDomainException(409, 'IDEMPOTENCY_PAYLOAD_MISMATCH', 'Khóa idempotencyKey đã được dùng cho một nội dung chi trả khác.');
            }
            $pCur = $pdo->prepare('SELECT status, paid_amount_vnd, remaining_payable_vnd FROM merchant_settlement_periods WHERE id = ? LIMIT 1');
            $pCur->execute([$periodId]);
            $pRow = $pCur->fetch(PDO::FETCH_ASSOC) ?: [];
            return [
                'ok' => true,
                'idempotentReplay' => true,
                'payoutId' => (string)$existing['id'],
                'periodStatus' => strtoupper((string)($pRow['status'] ?? 'PARTIALLY_PAID')),
                'paidAmountVnd' => (int)($pRow['paid_amount_vnd'] ?? 0),
                'remainingPayableVnd' => (int)($pRow['remaining_payable_vnd'] ?? 0),
            ];
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $pdo->beginTransaction();
        try {
            $pStmt = $pdo->prepare('SELECT * FROM merchant_settlement_periods WHERE id = ?' . $lock);
            $pStmt->execute([$periodId]);
            $period = $pStmt->fetch(PDO::FETCH_ASSOC);
            if (!$period) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'PERIOD_NOT_FOUND', 'Không tìm thấy kỳ đối soát nhà hàng.');
            }
            $storeId = (int)$period['store_id'];

            // Re-check idempotency_key AFTER acquiring period FOR UPDATE lock so concurrent duplicate retries
            // on the exact remaining balance return 200 idempotentReplay instead of 409 PAYOUT_EXCEEDS_REMAINING!
            $idemStmt->execute([$idemKey]);
            $lockedExisting = $idemStmt->fetch(PDO::FETCH_ASSOC);
            if ($lockedExisting) {
                $pdo->rollBack();
                if ((string)$lockedExisting['payload_hash'] !== $payloadHash) {
                    throw new FoodHubDomainException(409, 'IDEMPOTENCY_PAYLOAD_MISMATCH', 'Khóa idempotencyKey đã được dùng cho một nội dung chi trả khác.');
                }
                return [
                    'ok' => true,
                    'idempotentReplay' => true,
                    'payoutId' => (string)$lockedExisting['id'],
                    'periodStatus' => strtoupper((string)$period['status']),
                    'paidAmountVnd' => (int)$period['paid_amount_vnd'],
                    'remainingPayableVnd' => (int)$period['remaining_payable_vnd'],
                ];
            }

            // Auto-close if Admin pays directly on an open period with positive balance, keeping audit trail clear
            if ($period['status'] === 'open' && $action !== 'reverse') {
                $pdo->prepare("UPDATE merchant_settlement_periods SET status = 'closed_pending_payout', closed_by_user_id = ?, closed_at = ? WHERE id = ?")
                    ->execute([(int)$actor['id'], $nowStr, $periodId]);
            }
            $totalsNow = self::recomputePeriodTotals($pdo, $periodId, $nowStr);

            if ($action === 'reverse') {
                if ($reversalOfId === null || $reversalOfId <= 0) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(422, 'MISSING_REVERSAL_TARGET', 'Vui lòng chọn bút toán chi trả gốc cần đảo.');
                }
                $origStmt = $pdo->prepare('SELECT * FROM merchant_payouts WHERE id = ? AND settlement_period_id = ?' . $lock);
                $origStmt->execute([$reversalOfId, $periodId]);
                $orig = $origStmt->fetch(PDO::FETCH_ASSOC);
                if (!$orig || (int)$orig['amount_vnd'] <= 0) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(404, 'ORIGINAL_PAYOUT_NOT_FOUND', 'Không tìm thấy giao dịch chi trả gốc hợp lệ để đảo.');
                }
                $dupRev = $pdo->prepare('SELECT id FROM merchant_payouts WHERE reversal_of_payout_id = ? LIMIT 1');
                $dupRev->execute([$reversalOfId]);
                if ($dupRev->fetchColumn()) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(409, 'PAYOUT_ALREADY_REVERSED', 'Giao dịch chi trả này đã được đảo trước đó.');
                }

                $signedAmount = -((int)$orig['amount_vnd']);
                $pdo->prepare(
                    'INSERT INTO merchant_payouts
                     (store_id, settlement_period_id, idempotency_key, payload_hash, reversal_of_payout_id,
                      amount_vnd, payout_method, reference_code, proof_note, status, paid_at, recorded_by_user_id, created_at, updated_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, \'reversed\', ?, ?, ?, ?)'
                )->execute([
                    $storeId, $periodId, $idemKey, $payloadHash, $reversalOfId,
                    $signedAmount, $payoutMethod, $reference, $proofNote, $nowStr, (int)$actor['id'], $nowStr, $nowStr,
                ]);
                $payoutId = (int)$pdo->lastInsertId();

                // Reverse platform cash-out via linked opposite entry
                $origCashStmt = $pdo->prepare('SELECT id FROM platform_financial_entries WHERE event_key = ? LIMIT 1');
                $origCashStmt->execute(["merchant_payout:$reversalOfId:cash_out"]);
                $origCashId = $origCashStmt->fetchColumn() ?: null;

                FinancialEngineService::insertPlatformEntryOnce($pdo, [
                    'event_key' => "merchant_payout:$payoutId:cash_out_reversal",
                    'idempotency_key' => 'plat_' . $idemKey,
                    'payload_hash' => $payloadHash,
                    'store_id' => $storeId,
                    'reversal_of_entry_id' => $origCashId ? (int)$origCashId : null,
                    'entry_category' => 'cash_paid_merchant',
                    'direction' => 'credit',
                    'amount_vnd' => abs($signedAmount),
                    'signed_cash_out_vnd' => $signedAmount, // negative reduces total cash out
                    'effective_at' => $nowStr,
                    'reference_code' => $reference,
                    'description' => "Đảo bút toán chi trả nhà hàng #$reversalOfId: $proofNote",
                    'created_by_user_id' => (int)$actor['id'],
                ]);
            } else {
                if ($amountVnd <= 0) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(422, 'INVALID_PAYOUT_AMOUNT', 'Số tiền chi trả phải lớn hơn 0 VND.');
                }
                if ($amountVnd > $totalsNow['remainingPayableVnd']) {
                    $pdo->rollBack();
                    throw new FoodHubDomainException(
                        409,
                        'PAYOUT_EXCEEDS_REMAINING',
                        'Số tiền chi trả (' . number_format($amountVnd, 0, ',', '.') . 'đ) vượt quá công nợ còn phải trả của kỳ (' . number_format($totalsNow['remainingPayableVnd'], 0, ',', '.') . 'đ).'
                    );
                }

                $pdo->prepare(
                    'INSERT INTO merchant_payouts
                     (store_id, settlement_period_id, idempotency_key, payload_hash, reversal_of_payout_id,
                      amount_vnd, payout_method, reference_code, proof_note, status, paid_at, recorded_by_user_id, created_at, updated_at)
                     VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, \'recorded_paid\', ?, ?, ?, ?)'
                )->execute([
                    $storeId, $periodId, $idemKey, $payloadHash,
                    $amountVnd, $payoutMethod, $reference, $proofNote, $nowStr, (int)$actor['id'], $nowStr, $nowStr,
                ]);
                $payoutId = (int)$pdo->lastInsertId();

                // Record verified cash disbursement (does NOT reduce FoodHub's earned commission/fee revenue!)
                FinancialEngineService::insertPlatformEntryOnce($pdo, [
                    'event_key' => "merchant_payout:$payoutId:cash_out",
                    'idempotency_key' => 'plat_' . $idemKey,
                    'payload_hash' => $payloadHash,
                    'store_id' => $storeId,
                    'entry_category' => 'cash_paid_merchant',
                    'direction' => 'debit',
                    'amount_vnd' => $amountVnd,
                    'signed_cash_out_vnd' => $amountVnd,
                    'effective_at' => $nowStr,
                    'reference_code' => $reference,
                    'description' => "Ghi nhận chuyển khoản đối soát nhà hàng kỳ {$period['period_code']} (Mã GD: $reference)",
                    'created_by_user_id' => (int)$actor['id'],
                ]);
            }

            $updatedTotals = self::recomputePeriodTotals($pdo, $periodId, $nowStr);

            FinancialEngineService::writeAuditLog(
                $pdo,
                (int)$actor['id'],
                'admin',
                $action === 'reverse' ? 'reverse_merchant_payout' : 'record_merchant_payout',
                'merchant_payout',
                (string)$payoutId,
                $storeId,
                null,
                $proofNote,
                $totalsNow,
                array_merge($updatedTotals, ['referenceCode' => $reference, 'payoutMethod' => $payoutMethod]),
                $now
            );

            $pdo->commit();
            return [
                'ok' => true,
                'idempotentReplay' => false,
                'payoutId' => (string)$payoutId,
                'periodStatus' => strtoupper($updatedTotals['status']),
                'paidAmountVnd' => $updatedTotals['paidAmountVnd'],
                'remainingPayableVnd' => $updatedTotals['remainingPayableVnd'],
            ];
        } catch (FoodHubDomainException $de) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $de;
        } catch (PDOException $pdoEx) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            // Concurrent duplicate idempotency_key race handler!
            $idemStmt->execute([$idemKey]);
            $race = $idemStmt->fetch(PDO::FETCH_ASSOC);
            if ($race) {
                if ((string)$race['payload_hash'] !== $payloadHash) {
                    throw new FoodHubDomainException(409, 'IDEMPOTENCY_PAYLOAD_MISMATCH', 'Xung đột idempotencyKey với nội dung khác.');
                }
                $pCur = $pdo->prepare('SELECT status, paid_amount_vnd, remaining_payable_vnd FROM merchant_settlement_periods WHERE id = ? LIMIT 1');
                $pCur->execute([$periodId]);
                $pRow = $pCur->fetch(PDO::FETCH_ASSOC) ?: [];
                return [
                    'ok' => true,
                    'idempotentReplay' => true,
                    'payoutId' => (string)$race['id'],
                    'periodStatus' => strtoupper((string)($pRow['status'] ?? 'PARTIALLY_PAID')),
                    'paidAmountVnd' => (int)($pRow['paid_amount_vnd'] ?? 0),
                    'remainingPayableVnd' => (int)($pRow['remaining_payable_vnd'] ?? 0),
                ];
            }
            throw $pdoEx;
        }
    }

    /**
     * List merchant settlements & balances for Admin (`GET /admin/merchant-settlements`)
     * OR for a specific Store Owner (`GET /stores/mine/settlements`).
     */
    public static function listSettlements(PDO $pdo, array $viewer, array $query = [], ?int $forcedStoreId = null): array {
        $isAdmin = ($viewer['role'] ?? '') === 'admin';
        if (!$isAdmin && $forcedStoreId === null) {
            throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được xem đối soát toàn bộ nhà hàng.');
        }
        if ($forcedStoreId !== null && !$isAdmin && !StoreHoursService::canManageStore($pdo, $viewer, $forcedStoreId, ['owner', 'manager'])) {
            throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Bạn không có quyền xem đối soát của cửa hàng này.');
        }

        if (!SchemaInspector::hasTable($pdo, 'merchant_settlement_periods')) {
            return ['summary' => ['totalNetPayableVnd' => 0, 'totalPaidVnd' => 0, 'totalRemainingPayableVnd' => 0], 'periods' => [], 'payouts' => []];
        }

        $where = ['1=1'];
        $params = [];
        $storeFilter = $forcedStoreId ?? (isset($query['storeId']) && ctype_digit((string)$query['storeId']) ? (int)$query['storeId'] : 0);
        if ($storeFilter > 0) {
            $where[] = 'msp.store_id = ?';
            $params[] = $storeFilter;
        }
        if (!empty($query['status']) && strtolower((string)$query['status']) !== 'all') {
            $where[] = 'msp.status = ?';
            $params[] = strtolower((string)$query['status']);
        }
        $whereSql = implode(' AND ', $where);

        // Full-dataset aggregate summary (never summing just one page!)
        $sumStmt = $pdo->prepare(
            "SELECT
                COALESCE(SUM(msp.items_gross_vnd), 0) AS items_gross,
                COALESCE(SUM(msp.merchant_discount_vnd), 0) AS merch_disc,
                COALESCE(SUM(msp.commission_vnd), 0) AS comm_vnd,
                COALESCE(SUM(msp.refund_deduction_vnd), 0) AS refund_ded,
                COALESCE(SUM(msp.adjustment_vnd), 0) AS adj_vnd,
                COALESCE(SUM(msp.net_payable_vnd), 0) AS net_payable,
                COALESCE(SUM(msp.paid_amount_vnd), 0) AS paid_vnd,
                COALESCE(SUM(msp.remaining_payable_vnd), 0) AS rem_vnd
             FROM merchant_settlement_periods msp
             WHERE $whereSql"
        );
        $sumStmt->execute($params);
        $sumRow = $sumStmt->fetch(PDO::FETCH_ASSOC) ?: [];

        $limit = isset($query['limit']) && is_numeric($query['limit']) ? max(1, min(100, (int)$query['limit'])) : 50;
        $offset = isset($query['offset']) && is_numeric($query['offset']) ? max(0, (int)$query['offset']) : 0;

        $pStmt = $pdo->prepare(
            "SELECT msp.*, s.name AS store_name
             FROM merchant_settlement_periods msp
             JOIN stores s ON s.id = msp.store_id
             WHERE $whereSql
             ORDER BY msp.created_at DESC, msp.id DESC
             LIMIT $limit OFFSET $offset"
        );
        $pStmt->execute($params);
        $periods = [];
        $periodIds = [];
        foreach ($pStmt->fetchAll(PDO::FETCH_ASSOC) as $p) {
            $pid = (int)$p['id'];
            $periodIds[] = $pid;
            $periods[] = [
                'id' => (string)$pid,
                'storeId' => (string)$p['store_id'],
                'storeName' => (string)$p['store_name'],
                'periodCode' => (string)$p['period_code'],
                'periodStart' => (string)$p['period_start'],
                'periodEnd' => (string)$p['period_end'],
                'itemsGrossVnd' => (int)$p['items_gross_vnd'],
                'merchantDiscountVnd' => (int)$p['merchant_discount_vnd'],
                'commissionVnd' => (int)$p['commission_vnd'],
                'refundDeductionVnd' => (int)$p['refund_deduction_vnd'],
                'adjustmentVnd' => (int)$p['adjustment_vnd'],
                'netPayableVnd' => (int)$p['net_payable_vnd'],
                'paidAmountVnd' => (int)$p['paid_amount_vnd'],
                'remainingPayableVnd' => (int)$p['remaining_payable_vnd'],
                'status' => strtoupper((string)$p['status']),
                'note' => $p['note'] ?? null,
                'closedAt' => $p['closed_at'] ?? null,
            ];
        }

        $payouts = [];
        if ($periodIds !== [] && SchemaInspector::hasTable($pdo, 'merchant_payouts')) {
            $marks = implode(',', array_fill(0, count($periodIds), '?'));
            $poStmt = $pdo->prepare(
                "SELECT mp.*, s.name AS store_name
                 FROM merchant_payouts mp
                 JOIN stores s ON s.id = mp.store_id
                 WHERE mp.settlement_period_id IN ($marks)
                 ORDER BY mp.paid_at DESC, mp.id DESC"
            );
            $poStmt->execute($periodIds);
            foreach ($poStmt->fetchAll(PDO::FETCH_ASSOC) as $po) {
                $payouts[] = [
                    'id' => (string)$po['id'],
                    'periodId' => (string)$po['settlement_period_id'],
                    'storeId' => (string)$po['store_id'],
                    'storeName' => (string)$po['store_name'],
                    'amountVnd' => (int)$po['amount_vnd'],
                    'payoutMethod' => (string)$po['payout_method'],
                    'referenceCode' => (string)$po['reference_code'],
                    'proofNote' => (string)$po['proof_note'],
                    'status' => strtoupper((string)$po['status']),
                    'reversalOfPayoutId' => $po['reversal_of_payout_id'] !== null ? (string)$po['reversal_of_payout_id'] : null,
                    'paidAt' => (string)$po['paid_at'],
                ];
            }
        }

        $storeBalances = [];
        $inquiries = [];
        if ($isAdmin) {
            $sbSt = $pdo->query(
                "SELECT s.id AS store_id, s.name AS store_name,
                        COALESCE(SUM(msp.items_gross_vnd), 0) AS items_gross,
                        COALESCE(SUM(msp.commission_vnd), 0) AS comm_vnd,
                        COALESCE(SUM(msp.net_payable_vnd), 0) AS earned_net,
                        COALESCE(SUM(msp.paid_amount_vnd), 0) AS paid_net,
                        COALESCE(SUM(msp.remaining_payable_vnd), 0) AS unpaid_net
                 FROM stores s
                 LEFT JOIN merchant_settlement_periods msp ON msp.store_id = s.id
                 WHERE s.deleted_at IS NULL
                 GROUP BY s.id, s.name
                 ORDER BY unpaid_net DESC, s.id ASC"
            );
            foreach ($sbSt->fetchAll(PDO::FETCH_ASSOC) as $sb) {
                $storeBalances[] = [
                    'storeId' => (string)$sb['store_id'],
                    'storeName' => (string)$sb['store_name'],
                    'itemsGrossVnd' => (int)$sb['items_gross'],
                    'commissionVnd' => (int)$sb['comm_vnd'],
                    'totalEarnedNetVnd' => (int)$sb['earned_net'],
                    'totalPaidNetVnd' => (int)$sb['paid_net'],
                    'unpaidBalanceVnd' => (int)$sb['unpaid_net'],
                ];
            }
            if (SchemaInspector::hasTable($pdo, 'merchant_settlement_inquiries')) {
                $iqSt = $pdo->query(
                    'SELECT msi.*, s.name AS store_name, u.name AS creator_name
                     FROM merchant_settlement_inquiries msi
                     JOIN stores s ON s.id = msi.store_id
                     LEFT JOIN users u ON u.id = msi.created_by_user_id
                     ORDER BY msi.created_at DESC LIMIT 50'
                );
                foreach ($iqSt->fetchAll(PDO::FETCH_ASSOC) as $iq) {
                    $inquiries[] = [
                        'id' => (string)$iq['id'],
                        'storeId' => (string)$iq['store_id'],
                        'storeName' => (string)$iq['store_name'],
                        'settlementPeriodId' => $iq['settlement_period_id'] !== null ? (string)$iq['settlement_period_id'] : null,
                        'subject' => (string)$iq['subject'],
                        'message' => (string)$iq['message'],
                        'status' => strtoupper((string)$iq['status']),
                        'adminReply' => $iq['admin_reply'] ?? null,
                        'createdByName' => (string)($iq['creator_name'] ?? ''),
                        'createdAt' => (string)$iq['created_at'],
                    ];
                }
            }
        }

        return [
            'summary' => [
                'itemsGrossVnd' => (int)($sumRow['items_gross'] ?? 0),
                'merchantDiscountVnd' => (int)($sumRow['merch_disc'] ?? 0),
                'commissionVnd' => (int)($sumRow['comm_vnd'] ?? 0),
                'refundDeductionVnd' => (int)($sumRow['refund_ded'] ?? 0),
                'adjustmentVnd' => (int)($sumRow['adj_vnd'] ?? 0),
                'totalNetPayableVnd' => (int)($sumRow['net_payable'] ?? 0),
                'totalPaidVnd' => (int)($sumRow['paid_vnd'] ?? 0),
                'totalRemainingPayableVnd' => (int)($sumRow['rem_vnd'] ?? 0),
            ],
            'storeBalances' => $storeBalances,
            'periods' => $periods,
            'payouts' => $payouts,
            'inquiries' => $inquiries,
            'pagination' => ['limit' => $limit, 'offset' => $offset],
        ];
    }

    /**
     * Store Owner financial dashboard (`GET /stores/mine/finance?from=YYYY-MM-DD&to=YYYY-MM-DD`):
     * Strictly separates Gross Dish Sales vs Store-Funded Discounts vs FoodHub Commission vs Net Merchant Receivable vs Paid vs Pending!
     * Supports period filtering so Overview (`todaySummary`) and Finance Tab (`periodSummary`) share the EXACT same backend definitions.
     * NEVER exposes FoodHub internal contribution margin or platform processing cost to merchant accounts.
     */
    public static function getStoreFinanceOverview(
        PDO $pdo,
        array $viewer,
        int $storeId,
        array $config = [],
        array $query = []
    ): array {
        if (!StoreHoursService::hasCapability($pdo, $viewer, $storeId, 'canViewFinance')) {
            throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Bạn không có quyền xem dữ liệu tài chính của cửa hàng này.');
        }

        $activePolicy = FinancialEngineService::resolveEffectivePolicy($pdo, $storeId, null, $config);
        $settlementBundle = self::listSettlements($pdo, $viewer, ['limit' => 30], $storeId);

        $fromDate = isset($query['from']) && preg_match('/^\d{4}-\d{2}-\d{2}$/', trim((string)$query['from']))
            ? trim((string)$query['from'])
            : null;
        $toDate = isset($query['to']) && preg_match('/^\d{4}-\d{2}-\d{2}$/', trim((string)$query['to']))
            ? trim((string)$query['to'])
            : null;

        $todayStr = date('Y-m-d');
        $todayStart = $todayStr . ' 00:00:00';
        $todayEnd = $todayStr . ' 23:59:59';

        $periodStart = $fromDate !== null ? ($fromDate . ' 00:00:00') : null;
        $periodEnd = $toDate !== null ? ($toDate . ' 23:59:59') : null;

        $computeWindowSummary = static function (?string $startDt, ?string $endDt) use ($pdo, $storeId): array {
            $hasSnapshots = SchemaInspector::hasTable($pdo, 'order_financial_snapshots');
            $hasLedger = SchemaInspector::hasTable($pdo, 'merchant_ledger_entries');
            $itemsGross = 0;
            $merchDiscount = 0;
            $commission = 0;
            $refundDed = 0;
            $adjustment = 0;
            $netPayable = 0;
            $completedOrders = 0;
            $legacyCount = 0;
            $legacySubtotal = 0;

            if ($hasLedger) {
                $w = 'store_id = ?';
                $p = [$storeId];
                if ($startDt !== null) { $w .= ' AND effective_at >= ?'; $p[] = $startDt; }
                if ($endDt !== null) { $w .= ' AND effective_at <= ?'; $p[] = $endDt; }
                $st = $pdo->prepare(
                    "SELECT
                        COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN items_gross_vnd ELSE 0 END), 0) AS items_gross,
                        COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN merchant_discount_vnd ELSE 0 END), 0) AS merch_disc,
                        COALESCE(SUM(commission_vnd), 0) AS comm_vnd,
                        COALESCE(SUM(CASE WHEN entry_type = 'refund_chargeback' THEN ABS(payable_delta_vnd) ELSE 0 END), 0) AS refund_ded,
                        COALESCE(SUM(CASE WHEN entry_type IN ('manual_adjustment', 'reversal') THEN payable_delta_vnd ELSE 0 END), 0) AS adj_vnd,
                        COALESCE(SUM(payable_delta_vnd), 0) AS net_payable,
                        COUNT(DISTINCT CASE WHEN entry_type = 'order_receivable' THEN order_id END) AS completed_cnt
                     FROM merchant_ledger_entries
                     WHERE $w"
                );
                $st->execute($p);
                $row = $st->fetch(PDO::FETCH_ASSOC) ?: [];
                $itemsGross = (int)($row['items_gross'] ?? 0);
                $merchDiscount = (int)($row['merch_disc'] ?? 0);
                $commission = (int)($row['comm_vnd'] ?? 0);
                $refundDed = (int)($row['refund_ded'] ?? 0);
                $adjustment = (int)($row['adj_vnd'] ?? 0);
                $netPayable = (int)($row['net_payable'] ?? 0);
                $completedOrders = (int)($row['completed_cnt'] ?? 0);
            }

            if ($hasSnapshots) {
                $lw = "o.store_id = ? AND o.status = 'completed' AND ofs.id IS NULL";
                $lp = [$storeId];
                if ($startDt !== null) { $lw .= ' AND COALESCE(o.delivered_at, o.updated_at, o.placed_at) >= ?'; $lp[] = $startDt; }
                if ($endDt !== null) { $lw .= ' AND COALESCE(o.delivered_at, o.updated_at, o.placed_at) <= ?'; $lp[] = $endDt; }
                $lgStmt = $pdo->prepare(
                    "SELECT COUNT(*) AS cnt, COALESCE(SUM(o.subtotal), 0) AS gmv
                     FROM orders o
                     LEFT JOIN order_financial_snapshots ofs ON ofs.order_id = o.id
                     WHERE $lw"
                );
                $lgStmt->execute($lp);
                $lg = $lgStmt->fetch(PDO::FETCH_ASSOC) ?: [];
                $legacyCount = (int)($lg['cnt'] ?? 0);
                $legacySubtotal = (int)round((float)($lg['gmv'] ?? 0));
            }

            return [
                'from' => $startDt !== null ? substr($startDt, 0, 10) : null,
                'to' => $endDt !== null ? substr($endDt, 0, 10) : null,
                'itemsGrossVnd' => $itemsGross,
                'merchantDiscountVnd' => $merchDiscount,
                'commissionVnd' => $commission,
                'refundDeductionVnd' => $refundDed,
                'adjustmentVnd' => $adjustment,
                'netPayableVnd' => $netPayable,
                'completedOrdersCount' => $completedOrders,
                'legacyUnallocatedOrdersCount' => $legacyCount,
                'legacyUnallocatedSubtotalVnd' => $legacySubtotal,
            ];
        };

        $todaySummary = $computeWindowSummary($todayStart, $todayEnd);
        $periodSummary = ($periodStart !== null || $periodEnd !== null)
            ? $computeWindowSummary($periodStart, $periodEnd)
            : $computeWindowSummary(null, null);

        $entries = [];
        if (SchemaInspector::hasTable($pdo, 'merchant_ledger_entries')) {
            $ew = 'mle.store_id = ?';
            $ep = [$storeId];
            if ($periodStart !== null) { $ew .= ' AND mle.effective_at >= ?'; $ep[] = $periodStart; }
            if ($periodEnd !== null) { $ew .= ' AND mle.effective_at <= ?'; $ep[] = $periodEnd; }
            $eStmt = $pdo->prepare(
                "SELECT mle.*, o.code AS order_code
                 FROM merchant_ledger_entries mle
                 LEFT JOIN orders o ON o.id = mle.order_id
                 WHERE $ew
                 ORDER BY mle.effective_at DESC, mle.id DESC
                 LIMIT 80"
            );
            $eStmt->execute($ep);
            foreach ($eStmt->fetchAll(PDO::FETCH_ASSOC) as $e) {
                $entries[] = [
                    'id' => (string)$e['id'],
                    'orderId' => $e['order_id'] !== null ? (string)$e['order_id'] : null,
                    'orderCode' => $e['order_code'] ?? null,
                    'entryType' => strtoupper((string)$e['entry_type']),
                    'itemsGrossVnd' => (int)$e['items_gross_vnd'],
                    'merchantDiscountVnd' => (int)$e['merchant_discount_vnd'],
                    'commissionVnd' => (int)$e['commission_vnd'],
                    'payableDeltaVnd' => (int)$e['payable_delta_vnd'],
                    'description' => (string)$e['description'],
                    'effectiveAt' => (string)$e['effective_at'],
                ];
            }
        }

        $inquiries = [];
        if (SchemaInspector::hasTable($pdo, 'merchant_settlement_inquiries')) {
            $iqStmt = $pdo->prepare('SELECT * FROM merchant_settlement_inquiries WHERE store_id = ? ORDER BY created_at DESC LIMIT 20');
            $iqStmt->execute([$storeId]);
            foreach ($iqStmt->fetchAll(PDO::FETCH_ASSOC) as $iq) {
                $inquiries[] = [
                    'id' => (string)$iq['id'],
                    'periodId' => $iq['settlement_period_id'] !== null ? (string)$iq['settlement_period_id'] : null,
                    'orderId' => $iq['order_id'] !== null ? (string)$iq['order_id'] : null,
                    'subject' => (string)$iq['subject'],
                    'message' => (string)$iq['message'],
                    'status' => strtoupper((string)$iq['status']),
                    'adminReply' => $iq['admin_reply'] ?? null,
                    'createdAt' => (string)$iq['created_at'],
                ];
            }
        }

        $pendingAgreementsCount = 0;
        if (SchemaInspector::hasTable($pdo, 'store_commission_agreements')) {
            $paStmt = $pdo->prepare("SELECT COUNT(*) FROM store_commission_agreements WHERE store_id = ? AND status = 'pending_confirmation'");
            $paStmt->execute([$storeId]);
            $pendingAgreementsCount = (int)$paStmt->fetchColumn();
        }

        return [
            'storeId' => (string)$storeId,
            'activePolicy' => [
                'policyCode' => $activePolicy['feePolicyCode'],
                'storeAgreementCode' => $activePolicy['storeAgreementCode'],
                'commissionRateBps' => $activePolicy['commissionRateBps'],
                'commissionRatePercent' => round($activePolicy['commissionRateBps'] / 100.0, 2),
                'customerServiceFeeVnd' => $activePolicy['customerServiceFeeVnd'],
            ],
            'summary' => $settlementBundle['summary'],
            'todaySummary' => $todaySummary,
            'periodSummary' => $periodSummary,
            'pendingAgreementsCount' => $pendingAgreementsCount,
            'legacyUnallocatedOrdersCount' => $periodSummary['legacyUnallocatedOrdersCount'],
            'legacyUnallocatedSubtotalVnd' => $periodSummary['legacyUnallocatedSubtotalVnd'],
            'periods' => $settlementBundle['periods'],
            'payouts' => $settlementBundle['payouts'],
            'recentEntries' => $entries,
            'inquiries' => $inquiries,
        ];
    }

    /**
     * Store Owner submits a settlement discrepancy inquiry (`POST /stores/mine/settlement-inquiries`).
     */
    public static function createSettlementInquiry(PDO $pdo, array $actor, int $storeId, array $input, ?int $nowTs = null): array {
        if (!StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canViewFinance')) {
            throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Bạn không có quyền gửi yêu cầu đối chiếu công nợ.');
        }
        if (!SchemaInspector::hasTable($pdo, 'merchant_settlement_inquiries')) {
            throw new FoodHubDomainException(503, 'INQUIRY_SCHEMA_MISSING', 'Bảng yêu cầu kiểm tra chênh lệch đối soát chưa sẵn sàng.');
        }
        $subject = mb_substr(trim((string)($input['subject'] ?? '')), 0, 200, 'UTF-8');
        $message = mb_substr(trim((string)($input['message'] ?? '')), 0, 2000, 'UTF-8');
        $periodId = isset($input['periodId']) && is_numeric($input['periodId']) ? (int)$input['periodId'] : null;
        $orderId = isset($input['orderId']) && is_numeric($input['orderId']) ? (int)$input['orderId'] : null;
        $idemKey = !empty($input['idempotencyKey']) ? mb_substr(trim((string)$input['idempotencyKey']), 0, 120, 'UTF-8') : null;

        if (mb_strlen($subject) < 3 || mb_strlen($message) < 5) {
            throw new FoodHubDomainException(422, 'INVALID_INQUIRY', 'Vui lòng nhập tiêu đề và nội dung cần kiểm tra chênh lệch đối soát.');
        }

        if ($idemKey !== null) {
            $chk = $pdo->prepare('SELECT id FROM merchant_settlement_inquiries WHERE store_id = ? AND idempotency_key = ? LIMIT 1');
            $chk->execute([$storeId, $idemKey]);
            $ex = $chk->fetchColumn();
            if ($ex) {
                return ['ok' => true, 'id' => (string)$ex, 'idempotentReplay' => true];
            }
        }

        $nowStr = self::nowStr($nowTs);
        $pdo->prepare(
            'INSERT INTO merchant_settlement_inquiries
             (store_id, settlement_period_id, order_id, created_by_user_id, idempotency_key, subject, message, status, created_at, updated_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, \'open\', ?, ?)'
        )->execute([$storeId, $periodId, $orderId, (int)$actor['id'], $idemKey, $subject, $message, $nowStr, $nowStr]);

        return ['ok' => true, 'id' => (string)$pdo->lastInsertId(), 'idempotentReplay' => false];
    }
}

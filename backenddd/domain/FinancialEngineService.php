<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';

/**
 * FoodHub Authoritative Financial Engine (`FinancialEngineService`):
 *
 * Implements Sections 4, 5, 6, 7 & 11 of the Financial Governance Specification:
 * - Integer VND storage & arithmetic (`BIGINT`), basis points (`10000 bps = 100%`), deterministic `HALF_UP_VND` rounding.
 * - Versioned global `fee_policy_versions` + confirmed `store_commission_agreements` (unconfirmed policies NEVER deduct merchant money;
 *   new policies NEVER mutate historical order snapshots).
 * - Exact accounting identity (`balance_check_delta_vnd === 0`) verified on every quote & order snapshot.
 * - Separates: Quote before confirmation -> Obligation snapshot on order creation -> Revenue & Payable recognition ONCE on completion
 *   -> Actual cash collection/disbursement -> Audited adjustments, refunds & reversals.
 * - Explicit `payment_cost_status` (`'known'` vs `'unknown'`): never silently defaults unknown gateway fees to `0`.
 */
final class FinancialEngineService {
    public const BPS_DENOMINATOR = 10000;
    public const PROPOSED_COMMISSION_BPS = 1000;       // 10.00%
    public const PROPOSED_SERVICE_FEE_VND = 2000;      // 2.000 VND / order
    public const DEFAULT_DRIVER_PAYOUT_BPS = 8500;     // 85.00%

    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    /**
     * Deterministic integer rounding for basis-point multiplication (`amountVnd * bps / 10000`).
     */
    public static function roundBps(int $amountVnd, int $bps, string $mode = 'HALF_UP_VND'): int {
        if ($amountVnd === 0 || $bps === 0) {
            return 0;
        }
        $sign = $amountVnd < 0 ? -1 : 1;
        $absAmount = abs($amountVnd);
        $product = $absAmount * max(0, $bps);
        $result = match (strtoupper($mode)) {
            'FLOOR_VND' => intdiv($product, self::BPS_DENOMINATOR),
            'CEIL_VND' => intdiv($product + self::BPS_DENOMINATOR - 1, self::BPS_DENOMINATOR),
            default => intdiv($product + 5000, self::BPS_DENOMINATOR), // HALF_UP_VND
        };
        return $sign * $result;
    }

    /**
     * Ensure baseline (`0%` / `0đ` / `85%` active) and proposed (`10%` / `2.000đ` / `85%` pending_approval)
     * policy versions exist when `fee_policy_versions` table is present, without EVER auto-enabling fees!
     */
    public static function ensureSeedPolicies(PDO $pdo, array $config = []): void {
        if (!SchemaInspector::hasTable($pdo, 'fee_policy_versions')) {
            return;
        }
        $cnt = (int)$pdo->query('SELECT COUNT(*) FROM fee_policy_versions')->fetchColumn();
        if ($cnt > 0) {
            return;
        }
        $drvBps = isset($config['driver_earning_rate']) && is_numeric($config['driver_earning_rate'])
            ? max(0, min(10000, (int)round(((float)$config['driver_earning_rate']) * 10000)))
            : self::DEFAULT_DRIVER_PAYOUT_BPS;

        $ins = $pdo->prepare(
            'INSERT INTO fee_policy_versions
             (policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps,
              tax_mode, tax_rate_bps, rounding_mode, status, effective_from, change_reason, is_locked)
             VALUES (?, ?, ?, ?, ?, \'none\', 0, \'HALF_UP_VND\', ?, ?, ?, ?)'
        );
        $ins->execute([
            'BASELINE_NO_FEE',
            'Chính sách nền trước khi bật thu phí (0% hoa hồng, 0đ phí dịch vụ, 85% tài xế)',
            0,
            0,
            $drvBps,
            'active',
            '2026-01-01 00:00:00',
            'Mặc định tương thích trước khi Admin phê duyệt bật thu phí',
            1,
        ]);
        $ins->execute([
            'FH_STD_2026_V1',
            'Chính sách phí chuẩn FoodHub đề xuất (10% hoa hồng quán, 2.000đ phí dịch vụ, 85% tài xế)',
            self::PROPOSED_COMMISSION_BPS,
            self::PROPOSED_SERVICE_FEE_VND,
            $drvBps,
            'pending_approval',
            date('Y-m-d 00:00:00'),
            'Chính sách đề xuất ban đầu chờ Admin xác nhận áp dụng',
            0,
        ]);
    }

    /**
     * Resolve the effective global policy + confirmed store-specific commission agreement at `$atTs`.
     * CRITICAL RULE: Unconfirmed store agreements (`status != 'active'` or missing merchant/admin confirmation)
     * and unapproved global policies (`status != 'active'`) are NEVER applied!
     */
    public static function resolveEffectivePolicy(PDO $pdo, int $storeId, ?int $atTs = null, array $config = []): array {
        $now = $atTs ?? time();
        $atStr = self::nowStr($now);
        $defaultDrvBps = isset($config['driver_earning_rate']) && is_numeric($config['driver_earning_rate'])
            ? max(0, min(10000, (int)round(((float)$config['driver_earning_rate']) * 10000)))
            : self::DEFAULT_DRIVER_PAYOUT_BPS;

        $policy = [
            'feePolicyId' => null,
            'feePolicyCode' => 'BASELINE_NO_FEE',
            'title' => 'Chính sách nền (0% hoa hồng, 0đ phí dịch vụ)',
            'storeAgreementId' => null,
            'storeAgreementCode' => null,
            'commissionRateBps' => 0,
            'customerServiceFeeVnd' => 0,
            'driverPayoutRateBps' => $defaultDrvBps,
            'taxMode' => 'none',
            'taxRateBps' => 0,
            'roundingMode' => 'HALF_UP_VND',
        ];

        if (SchemaInspector::hasTable($pdo, 'fee_policy_versions')) {
            self::ensureSeedPolicies($pdo, $config);
            $pStmt = $pdo->prepare(
                "SELECT * FROM fee_policy_versions
                 WHERE status = 'active'
                   AND effective_from <= ?
                   AND (effective_to IS NULL OR effective_to >= ?)
                 ORDER BY effective_from DESC, id DESC
                 LIMIT 1"
            );
            $pStmt->execute([$atStr, $atStr]);
            $row = $pStmt->fetch(PDO::FETCH_ASSOC);
            if ($row) {
                $policy['feePolicyId'] = (int)$row['id'];
                $policy['feePolicyCode'] = (string)$row['policy_code'];
                $policy['title'] = (string)$row['title'];
                $policy['commissionRateBps'] = (int)$row['commission_rate_bps'];
                $policy['customerServiceFeeVnd'] = (int)$row['customer_service_fee_vnd'];
                $policy['driverPayoutRateBps'] = (int)$row['driver_payout_rate_bps'];
                $policy['taxMode'] = (string)$row['tax_mode'];
                $policy['taxRateBps'] = (int)$row['tax_rate_bps'];
                $policy['roundingMode'] = (string)$row['rounding_mode'];
            }
        }

        if ($storeId > 0 && SchemaInspector::hasTable($pdo, 'store_commission_agreements')) {
            $aStmt = $pdo->prepare(
                "SELECT * FROM store_commission_agreements
                 WHERE store_id = ?
                   AND status = 'active'
                   AND merchant_confirmed_at IS NOT NULL
                   AND admin_approved_at IS NOT NULL
                   AND effective_from <= ?
                   AND (effective_to IS NULL OR effective_to >= ?)
                 ORDER BY effective_from DESC, id DESC
                 LIMIT 1"
            );
            $aStmt->execute([$storeId, $atStr, $atStr]);
            $agr = $aStmt->fetch(PDO::FETCH_ASSOC);
            if ($agr) {
                $policy['storeAgreementId'] = (int)$agr['id'];
                $policy['storeAgreementCode'] = (string)$agr['agreement_code'];
                $policy['commissionRateBps'] = (int)$agr['commission_rate_bps'];
                if ($agr['custom_service_fee_vnd'] !== null) {
                    $policy['customerServiceFeeVnd'] = (int)$agr['custom_service_fee_vnd'];
                }
            }
        }

        return $policy;
    }

    /**
     * Determine whether a voucher row is funded by `'merchant'` or `'platform'`.
     */
    public static function resolveVoucherFundingSource(?array $voucherRow): string {
        if ($voucherRow === null) {
            return 'none';
        }
        $explicit = strtolower(trim((string)($voucherRow['funding_source'] ?? '')));
        if (in_array($explicit, ['platform', 'merchant'], true)) {
            return $explicit;
        }
        return (!empty($voucherRow['store_id']) && (int)$voucherRow['store_id'] > 0) ? 'merchant' : 'platform';
    }

    /**
     * Pure deterministic integer VND allocation & accounting-equation verifier.
     *
     * Supports BOTH:
     * 1. A single applied DB `$voucherRow`, AND/OR
     * 2. Explicit `$explicitMerchantItemDiscountVnd` + `$explicitPlatformDiscountVnd` (for multi-sponsor promotions & unit tests).
     */
    public static function computeOrderAllocation(
        int $itemsGrossVnd,
        int $shippingFeeGrossVnd,
        array $policy,
        string $paymentMethod = 'cash',
        ?array $voucherRow = null,
        ?int $explicitMerchantItemDiscountVnd = null,
        ?int $explicitPlatformDiscountVnd = null,
        ?int $knownPaymentProcessingCostVnd = null,
        int $otherVariableCostVnd = 0,
        int $merchantOtherDeductionVnd = 0
    ): array {
        $itemsGrossVnd = max(0, $itemsGrossVnd);
        $shippingFeeGrossVnd = max(0, $shippingFeeGrossVnd);
        $roundingMode = (string)($policy['roundingMode'] ?? 'HALF_UP_VND');
        $commissionRateBps = max(0, min(10000, (int)($policy['commissionRateBps'] ?? 0)));
        $driverPayoutRateBps = max(0, min(10000, (int)($policy['driverPayoutRateBps'] ?? self::DEFAULT_DRIVER_PAYOUT_BPS)));
        $customerServiceFeeGrossVnd = max(0, (int)($policy['customerServiceFeeVnd'] ?? 0));
        $taxMode = (string)($policy['taxMode'] ?? 'none');
        $taxRateBps = max(0, min(10000, (int)($policy['taxRateBps'] ?? 0)));

        $merchantFundedItemDiscountVnd = 0;
        $merchantFundedShippingDiscountVnd = 0;
        $platformItemDiscountVnd = 0;
        $platformShippingDiscountVnd = 0;
        $platformServiceFeeDiscountVnd = 0;
        $voucherFundingSource = self::resolveVoucherFundingSource($voucherRow);

        if ($voucherRow !== null) {
            $vType = (string)($voucherRow['discount_type'] ?? 'fixed');
            $vVal = (float)($voucherRow['discount_value'] ?? 0);
            $maxCap = isset($voucherRow['max_discount']) && $voucherRow['max_discount'] !== null && (float)$voucherRow['max_discount'] > 0
                ? (int)round((float)$voucherRow['max_discount'])
                : null;

            $rawDiscount = 0;
            if ($vType === 'percentage') {
                $raw = (int)floor(($itemsGrossVnd * $vVal) / 100.0);
                $rawDiscount = $maxCap !== null ? min($raw, $maxCap) : $raw;
                $rawDiscount = min($rawDiscount, $itemsGrossVnd);
            } elseif ($vType === 'fixed') {
                $rawDiscount = (int)round($vVal);
            } elseif ($vType === 'free_shipping') {
                $rawDiscount = $maxCap !== null ? min($shippingFeeGrossVnd, $maxCap) : $shippingFeeGrossVnd;
            }

            if ($voucherFundingSource === 'merchant') {
                if ($vType === 'free_shipping') {
                    $merchantFundedShippingDiscountVnd = min(max(0, $rawDiscount), $shippingFeeGrossVnd);
                } else {
                    $merchantFundedItemDiscountVnd = min(max(0, $rawDiscount), $itemsGrossVnd);
                }
            } else {
                if ($vType === 'free_shipping') {
                    $platformShippingDiscountVnd = min(max(0, $rawDiscount), $shippingFeeGrossVnd);
                } elseif ($vType === 'percentage') {
                    $platformItemDiscountVnd = min(max(0, $rawDiscount), $itemsGrossVnd);
                } else {
                    // Fixed platform voucher cascades cleanly: items -> shipping -> service fee (never negative!)
                    $rem = max(0, $rawDiscount);
                    $platformItemDiscountVnd = min($rem, $itemsGrossVnd);
                    $rem -= $platformItemDiscountVnd;
                    $platformShippingDiscountVnd = min($rem, $shippingFeeGrossVnd);
                    $rem -= $platformShippingDiscountVnd;
                    $platformServiceFeeDiscountVnd = min($rem, $customerServiceFeeGrossVnd);
                }
            }
        }

        if ($explicitMerchantItemDiscountVnd !== null) {
            $merchantFundedItemDiscountVnd = min($itemsGrossVnd, max(0, $explicitMerchantItemDiscountVnd));
        }
        if ($explicitPlatformDiscountVnd !== null) {
            $remItems = max(0, $itemsGrossVnd - $merchantFundedItemDiscountVnd);
            $remShip = max(0, $shippingFeeGrossVnd - $merchantFundedShippingDiscountVnd);
            $rem = max(0, $explicitPlatformDiscountVnd);
            $platformItemDiscountVnd = min($rem, $remItems);
            $rem -= $platformItemDiscountVnd;
            $platformShippingDiscountVnd = min($rem, $remShip);
            $rem -= $platformShippingDiscountVnd;
            $platformServiceFeeDiscountVnd = min($rem, $customerServiceFeeGrossVnd);
        }

        $platformFundedDiscountVnd = $platformItemDiscountVnd + $platformShippingDiscountVnd + $platformServiceFeeDiscountVnd;
        $totalDiscountShownToCustomerVnd = $merchantFundedItemDiscountVnd + $merchantFundedShippingDiscountVnd + $platformFundedDiscountVnd;

        // Commission & Merchant Payable
        $commissionBaseVnd = max(0, $itemsGrossVnd - $merchantFundedItemDiscountVnd);
        $merchantCommissionVnd = self::roundBps($commissionBaseVnd, $commissionRateBps, $roundingMode);
        $effectiveMerchantDeductionVnd = min(
            max(0, $commissionBaseVnd - $merchantCommissionVnd),
            max(0, $merchantOtherDeductionVnd) + $merchantFundedShippingDiscountVnd
        );
        $merchantPayableVnd = $commissionBaseVnd - $merchantCommissionVnd - $effectiveMerchantDeductionVnd;

        // Driver Payable & Delivery Spread
        $driverPayableVnd = self::roundBps($shippingFeeGrossVnd, $driverPayoutRateBps, $roundingMode);
        $deliverySpreadVnd = $shippingFeeGrossVnd - $driverPayableVnd;

        // Tax separation (Section 5: never hardcode legal tax rate; 0 when taxMode = 'none')
        $taxablePlatformFeeBase = $merchantCommissionVnd + $customerServiceFeeGrossVnd + max(0, $deliverySpreadVnd);
        $taxAmountVnd = 0;
        if ($taxRateBps > 0 && $taxMode === 'exclusive') {
            $taxAmountVnd = self::roundBps($customerServiceFeeGrossVnd, $taxRateBps, $roundingMode);
        } elseif ($taxRateBps > 0 && $taxMode === 'inclusive') {
            $taxAmountVnd = (int)round(($taxablePlatformFeeBase * $taxRateBps) / (self::BPS_DENOMINATOR + $taxRateBps));
        }

        $exclusiveTaxAddedToCustomer = ($taxMode === 'exclusive') ? $taxAmountVnd : 0;

        // Customer Payable
        $customerPayableVnd = $itemsGrossVnd
            - $merchantFundedItemDiscountVnd
            - $merchantFundedShippingDiscountVnd
            + $shippingFeeGrossVnd
            + $customerServiceFeeGrossVnd
            + $exclusiveTaxAddedToCustomer
            - $platformFundedDiscountVnd;

        // Balancing Identity Verification (Section 5 & Section 6)
        // customerPayable == merchantPayable + driverPayable + merchantCommission + customerServiceFeeGross
        //                    + (shippingFeeGross - driverPayable) + merchantExtraDeductionRetention + exclusiveTax - platformFundedDiscount
        $merchantShippingRetentionAdjust = $effectiveMerchantDeductionVnd - $merchantFundedShippingDiscountVnd;
        $rhsCheckVnd = $merchantPayableVnd
            + $driverPayableVnd
            + $merchantCommissionVnd
            + $customerServiceFeeGrossVnd
            + $deliverySpreadVnd
            + $merchantShippingRetentionAdjust
            + $exclusiveTaxAddedToCustomer
            - $platformFundedDiscountVnd;

        $balanceCheckDeltaVnd = $customerPayableVnd - $rhsCheckVnd;
        if ($balanceCheckDeltaVnd !== 0) {
            throw new FoodHubDomainException(
                500,
                'FINANCIAL_BALANCE_MISMATCH',
                'Phương trình cân đối phân bổ tài chính đơn hàng bị lệch (' . $balanceCheckDeltaVnd . ' VND).'
            );
        }

        // Platform Fee Revenue (Documented rule: add ONLY deliverySpreadVnd, NEVER both shippingFeeGross and deliverySpread!)
        $platformGrossFeeRevenueVnd = $merchantCommissionVnd + $customerServiceFeeGrossVnd + $deliverySpreadVnd;

        // Payment Processing Cost Status ('known' vs 'unknown')
        $normMethod = in_array(strtolower($paymentMethod), ['payos', 'online'], true) ? 'payos' : 'cash';
        if ($knownPaymentProcessingCostVnd !== null) {
            $paymentCostStatus = 'known';
            $paymentProcessingCostVnd = max(0, $knownPaymentProcessingCostVnd);
        } elseif ($normMethod === 'cash') {
            // Cash COD has zero electronic payment gateway fee
            $paymentCostStatus = 'known';
            $paymentProcessingCostVnd = 0;
        } else {
            // Online PayOS fee is NOT assumed to be 0 until gateway fee / statement is reconciled!
            $paymentCostStatus = 'unknown';
            $paymentProcessingCostVnd = null;
        }

        $otherVariableCostVnd = max(0, $otherVariableCostVnd);

        // Contribution Margin (Section 5 exact formula — never subtracts driverPayable or platformFundedDiscount twice!)
        $provisionalContributionMarginVnd = $merchantCommissionVnd
            + $customerServiceFeeGrossVnd
            + $shippingFeeGrossVnd
            - $driverPayableVnd
            - $platformFundedDiscountVnd
            - $otherVariableCostVnd;

        $finalContributionMarginVnd = ($paymentCostStatus === 'known' && $paymentProcessingCostVnd !== null)
            ? ($provisionalContributionMarginVnd - $paymentProcessingCostVnd)
            : null;

        return [
            'feePolicyId' => $policy['feePolicyId'] ?? null,
            'feePolicyCode' => (string)($policy['feePolicyCode'] ?? 'BASELINE_NO_FEE'),
            'storeAgreementId' => $policy['storeAgreementId'] ?? null,
            'roundingMode' => $roundingMode,
            'itemsGrossVnd' => $itemsGrossVnd,
            'merchantFundedItemDiscountVnd' => $merchantFundedItemDiscountVnd,
            'merchantFundedShippingDiscountVnd' => $merchantFundedShippingDiscountVnd,
            'platformItemDiscountVnd' => $platformItemDiscountVnd,
            'platformShippingDiscountVnd' => $platformShippingDiscountVnd,
            'platformServiceFeeDiscountVnd' => $platformServiceFeeDiscountVnd,
            'platformFundedDiscountVnd' => $platformFundedDiscountVnd,
            'totalCustomerDiscountVnd' => $totalDiscountShownToCustomerVnd,
            'voucherId' => isset($voucherRow['id']) ? (int)$voucherRow['id'] : null,
            'voucherCode' => isset($voucherRow['code']) ? (string)$voucherRow['code'] : null,
            'voucherFundingSource' => ($merchantFundedItemDiscountVnd > 0 || $merchantFundedShippingDiscountVnd > 0)
                ? 'merchant'
                : ($platformFundedDiscountVnd > 0 ? 'platform' : 'none'),
            'commissionBaseVnd' => $commissionBaseVnd,
            'commissionRateBps' => $commissionRateBps,
            'merchantCommissionVnd' => $merchantCommissionVnd,
            'merchantOtherDeductionVnd' => $effectiveMerchantDeductionVnd,
            'merchantPayableVnd' => $merchantPayableVnd,
            'shippingFeeGrossVnd' => $shippingFeeGrossVnd,
            'driverPayoutRateBps' => $driverPayoutRateBps,
            'driverPayableVnd' => $driverPayableVnd,
            'deliverySpreadVnd' => $deliverySpreadVnd,
            'customerServiceFeeGrossVnd' => $customerServiceFeeGrossVnd,
            'taxMode' => $taxMode,
            'taxRateBps' => $taxRateBps,
            'taxAmountVnd' => $taxAmountVnd,
            'customerPayableVnd' => $customerPayableVnd,
            'platformGrossFeeRevenueVnd' => $platformGrossFeeRevenueVnd,
            'paymentMethod' => $normMethod,
            'paymentCostStatus' => $paymentCostStatus,
            'paymentProcessingCostVnd' => $paymentProcessingCostVnd,
            'otherVariableCostVnd' => $otherVariableCostVnd,
            'provisionalContributionMarginVnd' => $provisionalContributionMarginVnd,
            'finalContributionMarginVnd' => $finalContributionMarginVnd,
            'balanceCheckDeltaVnd' => $balanceCheckDeltaVnd,
        ];
    }

    /**
     * Persist the immutable per-order financial snapshot inside the order creation transaction.
     */
    public static function persistOrderSnapshot(
        PDO $pdo,
        int $orderId,
        int $storeId,
        int $customerId,
        array $alloc,
        string $source = 'checkout_regular',
        ?int $nowTs = null
    ): void {
        if (!SchemaInspector::hasTable($pdo, 'order_financial_snapshots')) {
            return;
        }
        $nowStr = self::nowStr($nowTs);
        $chk = $pdo->prepare('SELECT id FROM order_financial_snapshots WHERE order_id = ? LIMIT 1');
        $chk->execute([$orderId]);
        if ($chk->fetchColumn()) {
            return;
        }

        $pdo->prepare(
            'INSERT INTO order_financial_snapshots
             (order_id, store_id, customer_id, snapshot_source, fee_policy_id, fee_policy_code, store_agreement_id,
              rounding_mode, items_gross_vnd, merchant_funded_item_discount_vnd, merchant_funded_shipping_discount_vnd,
              platform_item_discount_vnd, platform_shipping_discount_vnd, platform_service_fee_discount_vnd,
              platform_funded_discount_vnd, voucher_id, voucher_code, voucher_funding_source,
              commission_base_vnd, commission_rate_bps, merchant_commission_vnd, merchant_other_deduction_vnd,
              merchant_payable_vnd, shipping_fee_gross_vnd, driver_payout_rate_bps, driver_payable_vnd,
              delivery_spread_vnd, customer_service_fee_gross_vnd, tax_mode, tax_rate_bps, tax_amount_vnd,
              customer_payable_vnd, payment_method, payment_cost_status, payment_processing_cost_vnd,
              other_variable_cost_vnd, provisional_contribution_margin_vnd, final_contribution_margin_vnd,
              balance_check_delta_vnd, recognition_state, locked_at, created_at, updated_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, \'quoted_obligation\', ?, ?, ?)'
        )->execute([
            $orderId,
            $storeId,
            $customerId,
            in_array($source, ['checkout_regular', 'checkout_ai', 'legacy_unallocated'], true) ? $source : 'checkout_regular',
            $alloc['feePolicyId'],
            $alloc['feePolicyCode'],
            $alloc['storeAgreementId'],
            $alloc['roundingMode'],
            $alloc['itemsGrossVnd'],
            $alloc['merchantFundedItemDiscountVnd'],
            $alloc['merchantFundedShippingDiscountVnd'],
            $alloc['platformItemDiscountVnd'],
            $alloc['platformShippingDiscountVnd'],
            $alloc['platformServiceFeeDiscountVnd'],
            $alloc['platformFundedDiscountVnd'],
            $alloc['voucherId'],
            $alloc['voucherCode'],
            $alloc['voucherFundingSource'],
            $alloc['commissionBaseVnd'],
            $alloc['commissionRateBps'],
            $alloc['merchantCommissionVnd'],
            $alloc['merchantOtherDeductionVnd'],
            $alloc['merchantPayableVnd'],
            $alloc['shippingFeeGrossVnd'],
            $alloc['driverPayoutRateBps'],
            $alloc['driverPayableVnd'],
            $alloc['deliverySpreadVnd'],
            $alloc['customerServiceFeeGrossVnd'],
            $alloc['taxMode'],
            $alloc['taxRateBps'],
            $alloc['taxAmountVnd'],
            $alloc['customerPayableVnd'],
            $alloc['paymentMethod'],
            $alloc['paymentCostStatus'],
            $alloc['paymentProcessingCostVnd'],
            $alloc['otherVariableCostVnd'],
            $alloc['provisionalContributionMarginVnd'],
            $alloc['finalContributionMarginVnd'],
            $alloc['balanceCheckDeltaVnd'],
            $nowStr,
            $nowStr,
            $nowStr,
        ]);

        // Mark referenced fee policy & store agreement as `is_locked = TRUE` so they can never be edited in place!
        if (!empty($alloc['feePolicyId']) && SchemaInspector::hasColumn($pdo, 'fee_policy_versions', 'is_locked')) {
            $pdo->prepare('UPDATE fee_policy_versions SET is_locked = 1 WHERE id = ?')->execute([(int)$alloc['feePolicyId']]);
        }
        if (!empty($alloc['storeAgreementId']) && SchemaInspector::hasColumn($pdo, 'store_commission_agreements', 'is_locked')) {
            $pdo->prepare('UPDATE store_commission_agreements SET is_locked = 1 WHERE id = ?')->execute([(int)$alloc['storeAgreementId']]);
        }
    }

    /**
     * Insert an append-only platform ledger entry idempotently via `event_key`.
     */
    public static function insertPlatformEntryOnce(PDO $pdo, array $row): ?int {
        if (!SchemaInspector::hasTable($pdo, 'platform_financial_entries')) {
            return null;
        }
        $chk = $pdo->prepare('SELECT id FROM platform_financial_entries WHERE event_key = ? LIMIT 1');
        $chk->execute([(string)$row['event_key']]);
        $existing = $chk->fetchColumn();
        if ($existing) {
            return (int)$existing;
        }
        $pdo->prepare(
            'INSERT INTO platform_financial_entries
             (event_key, idempotency_key, payload_hash, order_id, store_id, driver_id, refund_request_id,
              reversal_of_entry_id, entry_category, direction, amount_vnd,
              signed_revenue_vnd, signed_cost_vnd, signed_cash_in_vnd, signed_cash_out_vnd,
              effective_at, reference_code, description, created_by_user_id, created_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
        )->execute([
            $row['event_key'],
            $row['idempotency_key'] ?? null,
            $row['payload_hash'] ?? null,
            $row['order_id'] ?? null,
            $row['store_id'] ?? null,
            $row['driver_id'] ?? null,
            $row['refund_request_id'] ?? null,
            $row['reversal_of_entry_id'] ?? null,
            $row['entry_category'],
            $row['direction'],
            (int)$row['amount_vnd'],
            (int)($row['signed_revenue_vnd'] ?? 0),
            (int)($row['signed_cost_vnd'] ?? 0),
            (int)($row['signed_cash_in_vnd'] ?? 0),
            (int)($row['signed_cash_out_vnd'] ?? 0),
            $row['effective_at'],
            $row['reference_code'] ?? null,
            $row['description'],
            $row['created_by_user_id'] ?? null,
            $row['created_at'] ?? $row['effective_at'],
        ]);
        return (int)$pdo->lastInsertId();
    }

    /**
     * Record online PayOS cash collection ONCE when webhook verifies payment (`cash_collected_online`).
     * CRITICAL: Webhook `paid` does NOT recognize completed service revenue or merchant receivable!
     */
    public static function recordOnlineCashCollectedOnce(
        PDO $pdo,
        int $orderId,
        int $storeId,
        int $amountVnd,
        ?string $gatewayRef = null,
        ?int $nowTs = null
    ): void {
        if ($amountVnd <= 0) return;
        $nowStr = self::nowStr($nowTs);
        self::insertPlatformEntryOnce($pdo, [
            'event_key' => "order:$orderId:cash_in_online",
            'order_id' => $orderId,
            'store_id' => $storeId,
            'entry_category' => 'cash_collected_online',
            'direction' => 'credit',
            'amount_vnd' => $amountVnd,
            'signed_cash_in_vnd' => $amountVnd,
            'effective_at' => $nowStr,
            'reference_code' => $gatewayRef,
            'description' => 'Thu tiền khách thanh toán trực tuyến PayOS đơn #' . $orderId,
        ]);
    }

    /**
     * Recognize Platform Fee Revenue, Platform Promo Cost, and Merchant Receivable ONCE upon order `completed`.
     * Uses locked `order_financial_snapshots` (never recalculates using current policy rates!).
     */
    public static function recognizeCompletedOrderOnce(
        PDO $pdo,
        int $orderId,
        string $orderCode,
        ?int $driverId,
        ?int $actorUserId = null,
        ?int $nowTs = null
    ): ?array {
        if (!SchemaInspector::hasTable($pdo, 'order_financial_snapshots')) {
            return null;
        }
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $sStmt = $pdo->prepare('SELECT * FROM order_financial_snapshots WHERE order_id = ?' . $lock);
        $sStmt->execute([$orderId]);
        $snap = $sStmt->fetch(PDO::FETCH_ASSOC);
        if (!$snap) {
            return null; // Legacy historical order without snapshot — kept unallocated, never faked!
        }

        if ($snap['recognition_state'] === 'recognized_completed') {
            return $snap; // Idempotent repeat protection
        }
        if ($snap['recognition_state'] === 'voided_cancelled') {
            throw new FoodHubDomainException(409, 'SNAPSHOT_ALREADY_VOIDED', 'Đơn đã hủy nên không thể ghi nhận doanh thu hoàn tất.');
        }

        $pdo->prepare(
            "UPDATE order_financial_snapshots
             SET recognition_state = 'recognized_completed', recognized_at = ?, updated_at = ?
             WHERE id = ?"
        )->execute([$nowStr, $nowStr, (int)$snap['id']]);

        $storeId = (int)$snap['store_id'];
        $commVnd = (int)$snap['merchant_commission_vnd'];
        $svcVnd = (int)$snap['customer_service_fee_gross_vnd'];
        $spreadVnd = (int)$snap['delivery_spread_vnd'];
        $promoVnd = (int)$snap['platform_funded_discount_vnd'];
        $merchPayableVnd = (int)$snap['merchant_payable_vnd'];

        if ($commVnd > 0) {
            self::insertPlatformEntryOnce($pdo, [
                'event_key' => "order:$orderId:rev_commission",
                'order_id' => $orderId,
                'store_id' => $storeId,
                'driver_id' => $driverId,
                'entry_category' => 'merchant_commission_rev',
                'direction' => 'credit',
                'amount_vnd' => $commVnd,
                'signed_revenue_vnd' => $commVnd,
                'effective_at' => $nowStr,
                'description' => "Hoa hồng nhà hàng đơn #$orderCode",
                'created_by_user_id' => $actorUserId,
            ]);
        }

        if ($svcVnd > 0) {
            self::insertPlatformEntryOnce($pdo, [
                'event_key' => "order:$orderId:rev_service_fee",
                'order_id' => $orderId,
                'store_id' => $storeId,
                'driver_id' => $driverId,
                'entry_category' => 'customer_service_fee_rev',
                'direction' => 'credit',
                'amount_vnd' => $svcVnd,
                'signed_revenue_vnd' => $svcVnd,
                'effective_at' => $nowStr,
                'description' => "Phí dịch vụ khách hàng đơn #$orderCode",
                'created_by_user_id' => $actorUserId,
            ]);
        }

        if ($spreadVnd !== 0) {
            self::insertPlatformEntryOnce($pdo, [
                'event_key' => "order:$orderId:rev_delivery_spread",
                'order_id' => $orderId,
                'store_id' => $storeId,
                'driver_id' => $driverId,
                'entry_category' => 'delivery_spread_rev',
                'direction' => $spreadVnd >= 0 ? 'credit' : 'debit',
                'amount_vnd' => abs($spreadVnd),
                'signed_revenue_vnd' => $spreadVnd,
                'effective_at' => $nowStr,
                'description' => "Chênh lệch phí giao hàng đơn #$orderCode",
                'created_by_user_id' => $actorUserId,
            ]);
        }

        if ($promoVnd > 0) {
            self::insertPlatformEntryOnce($pdo, [
                'event_key' => "order:$orderId:cost_platform_promo",
                'order_id' => $orderId,
                'store_id' => $storeId,
                'driver_id' => $driverId,
                'entry_category' => 'platform_promo_cost',
                'direction' => 'debit',
                'amount_vnd' => $promoVnd,
                'signed_cost_vnd' => $promoVnd,
                'effective_at' => $nowStr,
                'description' => "Chi phí khuyến mãi FoodHub tài trợ đơn #$orderCode",
                'created_by_user_id' => $actorUserId,
            ]);
        }

        if ($snap['payment_cost_status'] === 'known' && $snap['payment_processing_cost_vnd'] !== null && (int)$snap['payment_processing_cost_vnd'] > 0) {
            $gwCost = (int)$snap['payment_processing_cost_vnd'];
            self::insertPlatformEntryOnce($pdo, [
                'event_key' => "order:$orderId:cost_payment_gateway",
                'order_id' => $orderId,
                'store_id' => $storeId,
                'entry_category' => 'payment_processing_cost',
                'direction' => 'debit',
                'amount_vnd' => $gwCost,
                'signed_cost_vnd' => $gwCost,
                'effective_at' => $nowStr,
                'description' => "Phí xử lý cổng thanh toán đơn #$orderCode",
                'created_by_user_id' => $actorUserId,
            ]);
        }

        // Record Merchant Ledger Receivable in store's open settlement period
        if (SchemaInspector::hasTable($pdo, 'merchant_ledger_entries')) {
            require_once __DIR__ . '/MerchantSettlementService.php';
            MerchantSettlementService::recordOrderReceivableOnce(
                $pdo,
                $storeId,
                $orderId,
                $orderCode,
                (int)$snap['items_gross_vnd'],
                (int)$snap['merchant_funded_item_discount_vnd'] + (int)$snap['merchant_funded_shipping_discount_vnd'],
                $commVnd,
                $merchPayableVnd,
                $actorUserId,
                $now
            );
        }

        $snap['recognition_state'] = 'recognized_completed';
        $snap['recognized_at'] = $nowStr;
        return $snap;
    }

    /**
     * Void obligation snapshot when an order is cancelled BEFORE completion (no revenue or merchant payable recognized!).
     */
    public static function voidSnapshotOnCancelBeforeCompletion(PDO $pdo, int $orderId, ?int $nowTs = null): void {
        if (!SchemaInspector::hasTable($pdo, 'order_financial_snapshots')) {
            return;
        }
        $nowStr = self::nowStr($nowTs);
        $pdo->prepare(
            "UPDATE order_financial_snapshots
             SET recognition_state = 'voided_cancelled', voided_at = ?, updated_at = ?
             WHERE order_id = ? AND recognition_state = 'quoted_obligation'"
        )->execute([$nowStr, $nowStr, $orderId]);
    }

    /**
     * Record financial impact of a verified refund (`refunded`) — supports full & partial refunds,
     * pre-completion refunds (cash-out only) and post-completion refunds (reversals & bearer allocation).
     */
    public static function recordVerifiedRefundAllocation(
        PDO $pdo,
        int $refundRequestId,
        int $orderId,
        string $orderCode,
        int $storeId,
        int $refundAmountVnd,
        string $orderStatus,
        array $allocationInput,
        string $referenceCode,
        int $actorUserId,
        ?int $nowTs = null
    ): array {
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        // Enforce cap: total refunded on this order must NEVER exceed total paid!
        $paidStmt = $pdo->prepare("SELECT COALESCE(SUM(amount), 0) FROM payments WHERE order_id = ? AND status IN ('paid', 'refunded')");
        $paidStmt->execute([$orderId]);
        $paidTotalVnd = (int)round((float)$paidStmt->fetchColumn());

        $prevRefStmt = $pdo->prepare("SELECT COALESCE(SUM(amount), 0) FROM refund_requests WHERE order_id = ? AND status = 'refunded' AND id <> ?");
        $prevRefStmt->execute([$orderId, $refundRequestId]);
        $alreadyRefundedVnd = (int)round((float)$prevRefStmt->fetchColumn());
        $maxRefundableVnd = max(0, $paidTotalVnd - $alreadyRefundedVnd);

        if ($refundAmountVnd <= 0 || $refundAmountVnd > $maxRefundableVnd) {
            throw new FoodHubDomainException(
                422,
                'REFUND_EXCEEDS_PAID_AMOUNT',
                'Số tiền hoàn (' . number_format($refundAmountVnd, 0, ',', '.') . 'đ) vượt quá số tiền tối đa còn có thể hoàn của đơn (' . number_format($maxRefundableVnd, 0, ',', '.') . 'đ).'
            );
        }

        $isFullRefund = ($refundAmountVnd + $alreadyRefundedVnd) >= $paidTotalVnd;
        $scope = $isFullRefund ? 'full' : 'partial';

        // Record actual cash-out for refund
        self::insertPlatformEntryOnce($pdo, [
            'event_key' => "refund:$refundRequestId:cash_out",
            'order_id' => $orderId,
            'store_id' => $storeId,
            'refund_request_id' => $refundRequestId,
            'entry_category' => 'cash_paid_refund',
            'direction' => 'debit',
            'amount_vnd' => $refundAmountVnd,
            'signed_cash_out_vnd' => $refundAmountVnd,
            'effective_at' => $nowStr,
            'reference_code' => $referenceCode,
            'description' => "Hoàn tiền thực tế cho khách đơn #$orderCode (Mã GD: $referenceCode)",
            'created_by_user_id' => $actorUserId,
        ]);

        $merchantBorneVnd = 0;
        $platformBorneVnd = 0;
        $driverBorneVnd = 0;
        $commissionReversedVnd = 0;
        $serviceFeeReversedVnd = 0;

        if (SchemaInspector::hasTable($pdo, 'order_financial_snapshots')) {
            $sStmt = $pdo->prepare('SELECT * FROM order_financial_snapshots WHERE order_id = ?' . $lock);
            $sStmt->execute([$orderId]);
            $snap = $sStmt->fetch(PDO::FETCH_ASSOC);

            if ($snap && in_array($snap['recognition_state'], ['recognized_completed', 'partially_refunded'], true)) {
                $bearerMode = strtolower(trim((string)($allocationInput['bearer'] ?? ($isFullRefund ? 'proportional' : 'platform'))));
                $snapCustPayable = max(1, (int)$snap['customer_payable_vnd']);
                $snapMerchPayable = (int)$snap['merchant_payable_vnd'];
                $snapComm = (int)$snap['merchant_commission_vnd'];
                $snapSvc = (int)$snap['customer_service_fee_gross_vnd'];

                if (isset($allocationInput['merchantBorneVnd']) || isset($allocationInput['platformBorneVnd'])) {
                    $merchantBorneVnd = max(0, min($snapMerchPayable, (int)($allocationInput['merchantBorneVnd'] ?? 0)));
                    $commissionReversedVnd = max(0, min($snapComm, (int)($allocationInput['commissionReversedVnd'] ?? 0)));
                    $serviceFeeReversedVnd = max(0, min($snapSvc, (int)($allocationInput['serviceFeeReversedVnd'] ?? 0)));
                    $platformBorneVnd = max(0, $refundAmountVnd - $merchantBorneVnd - $commissionReversedVnd - $serviceFeeReversedVnd);
                } elseif ($bearerMode === 'merchant') {
                    // Store fault (e.g. spoiled/missing food): reverse commission proportionally on refunded food & charge back merchant up to merchantPayable
                    $ratioBps = min(10000, (int)round(($refundAmountVnd * 10000) / $snapCustPayable));
                    $commissionReversedVnd = self::roundBps($snapComm, $ratioBps);
                    $merchantBorneVnd = min($snapMerchPayable, max(0, $refundAmountVnd - $commissionReversedVnd));
                    $platformBorneVnd = max(0, $refundAmountVnd - $merchantBorneVnd - $commissionReversedVnd);
                } elseif ($bearerMode === 'proportional' && $isFullRefund) {
                    $merchantBorneVnd = min($refundAmountVnd, $snapMerchPayable);
                    $rem = $refundAmountVnd - $merchantBorneVnd;
                    $commissionReversedVnd = min($rem, $snapComm);
                    $rem -= $commissionReversedVnd;
                    $serviceFeeReversedVnd = min($rem, $snapSvc);
                    $rem -= $serviceFeeReversedVnd;
                    $platformBorneVnd = max(0, $rem);
                } else {
                    // Platform bears goodwill/delivery refund
                    $platformBorneVnd = $refundAmountVnd;
                }

                $totalRevReversed = $commissionReversedVnd + $serviceFeeReversedVnd;
                if ($totalRevReversed > 0) {
                    self::insertPlatformEntryOnce($pdo, [
                        'event_key' => "refund:$refundRequestId:fee_reversal",
                        'order_id' => $orderId,
                        'store_id' => $storeId,
                        'refund_request_id' => $refundRequestId,
                        'entry_category' => 'fee_reversal',
                        'direction' => 'debit',
                        'amount_vnd' => $totalRevReversed,
                        'signed_revenue_vnd' => -$totalRevReversed,
                        'effective_at' => $nowStr,
                        'reference_code' => $referenceCode,
                        'description' => "Đảo thu phí do hoàn tiền đơn #$orderCode",
                        'created_by_user_id' => $actorUserId,
                    ]);
                }

                if ($platformBorneVnd > 0) {
                    self::insertPlatformEntryOnce($pdo, [
                        'event_key' => "refund:$refundRequestId:platform_refund_cost",
                        'order_id' => $orderId,
                        'store_id' => $storeId,
                        'refund_request_id' => $refundRequestId,
                        'entry_category' => 'platform_refund_cost',
                        'direction' => 'debit',
                        'amount_vnd' => $platformBorneVnd,
                        'signed_cost_vnd' => $platformBorneVnd,
                        'effective_at' => $nowStr,
                        'reference_code' => $referenceCode,
                        'description' => "Chi phí bồi hoàn FoodHub chịu cho đơn #$orderCode",
                        'created_by_user_id' => $actorUserId,
                    ]);
                }

                if ($merchantBorneVnd > 0 && SchemaInspector::hasTable($pdo, 'merchant_ledger_entries')) {
                    require_once __DIR__ . '/MerchantSettlementService.php';
                    MerchantSettlementService::recordRefundChargebackOnce(
                        $pdo,
                        $storeId,
                        $orderId,
                        $refundRequestId,
                        $orderCode,
                        $merchantBorneVnd,
                        $commissionReversedVnd,
                        $referenceCode,
                        $actorUserId,
                        $now
                    );
                }

                $nextState = $isFullRefund ? 'fully_refunded' : 'partially_refunded';
                $pdo->prepare('UPDATE order_financial_snapshots SET recognition_state = ?, updated_at = ? WHERE id = ?')
                    ->execute([$nextState, $nowStr, (int)$snap['id']]);
            }
        }

        if (SchemaInspector::hasColumn($pdo, 'refund_requests', 'refund_scope')) {
            $pdo->prepare(
                'UPDATE refund_requests
                 SET refund_scope = ?, merchant_borne_vnd = ?, platform_borne_vnd = ?, driver_borne_vnd = ?,
                     commission_reversed_vnd = ?, service_fee_reversed_vnd = ?
                 WHERE id = ?'
            )->execute([
                $scope,
                $merchantBorneVnd,
                $platformBorneVnd,
                $driverBorneVnd,
                $commissionReversedVnd,
                $serviceFeeReversedVnd,
                $refundRequestId,
            ]);
        }

        self::writeAuditLog(
            $pdo,
            $actorUserId,
            'admin',
            'refund_allocated',
            'refund_request',
            (string)$refundRequestId,
            $storeId,
            $orderId,
            "Phân bổ hoàn tiền đơn #$orderCode ($scope)",
            null,
            [
                'refundAmountVnd' => $refundAmountVnd,
                'merchantBorneVnd' => $merchantBorneVnd,
                'platformBorneVnd' => $platformBorneVnd,
                'commissionReversedVnd' => $commissionReversedVnd,
                'serviceFeeReversedVnd' => $serviceFeeReversedVnd,
                'referenceCode' => $referenceCode,
            ],
            $now
        );

        return [
            'refundScope' => strtoupper($scope),
            'merchantBorneVnd' => $merchantBorneVnd,
            'platformBorneVnd' => $platformBorneVnd,
            'commissionReversedVnd' => $commissionReversedVnd,
            'serviceFeeReversedVnd' => $serviceFeeReversedVnd,
        ];
    }

    /**
     * Admin records actual gateway payment processing cost on an order (`PATCH /admin/finance/orders/{id}/payment-cost`).
     * Transitions `payment_cost_status` from `'unknown'` to `'known'` (or adjusts via linked adjustment entry) with full audit trail.
     */
    public static function updateOrderPaymentProcessingCost(
        PDO $pdo,
        array $actor,
        int $orderId,
        int $costVnd,
        string $reason,
        ?string $referenceCode = null,
        ?int $nowTs = null
    ): array {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được cập nhật chi phí xử lý thanh toán.');
        }
        if ($costVnd < 0) {
            throw new FoodHubDomainException(422, 'INVALID_COST_AMOUNT', 'Chi phí xử lý thanh toán không được âm.');
        }
        $cleanReason = mb_substr(trim($reason), 0, 500, 'UTF-8');
        if (mb_strlen($cleanReason) < 3) {
            throw new FoodHubDomainException(422, 'REASON_REQUIRED', 'Vui lòng nhập lý do/nguồn đối soát phí cổng thanh toán.');
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);

        $pdo->beginTransaction();
        try {
            $sStmt = $pdo->prepare('SELECT * FROM order_financial_snapshots WHERE order_id = ?' . $lock);
            $sStmt->execute([$orderId]);
            $snap = $sStmt->fetch(PDO::FETCH_ASSOC);
            if (!$snap) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'SNAPSHOT_NOT_FOUND', 'Đơn hàng lịch sử chưa có snapshot tài chính để ghi nhận phí thanh toán.');
            }

            $prevStatus = (string)$snap['payment_cost_status'];
            $prevCost = $snap['payment_processing_cost_vnd'] !== null ? (int)$snap['payment_processing_cost_vnd'] : 0;
            $provMargin = (int)$snap['provisional_contribution_margin_vnd'];
            $finalMargin = $provMargin - $costVnd;

            $pdo->prepare(
                "UPDATE order_financial_snapshots
                 SET payment_cost_status = 'known',
                     payment_processing_cost_vnd = ?,
                     final_contribution_margin_vnd = ?,
                     updated_at = ?
                 WHERE id = ?"
            )->execute([$costVnd, $finalMargin, $nowStr, (int)$snap['id']]);

            if (in_array($snap['recognition_state'], ['recognized_completed', 'partially_refunded', 'fully_refunded'], true)) {
                $delta = $costVnd - ($prevStatus === 'known' ? $prevCost : 0);
                if ($delta !== 0) {
                    $eventKey = $prevStatus === 'unknown'
                        ? "order:$orderId:cost_payment_gateway"
                        : "order:$orderId:cost_payment_gateway_adj:" . bin2hex(random_bytes(6));
                    self::insertPlatformEntryOnce($pdo, [
                        'event_key' => $eventKey,
                        'order_id' => $orderId,
                        'store_id' => (int)$snap['store_id'],
                        'entry_category' => 'payment_processing_cost',
                        'direction' => $delta > 0 ? 'debit' : 'credit',
                        'amount_vnd' => abs($delta),
                        'signed_cost_vnd' => $delta,
                        'effective_at' => $nowStr,
                        'reference_code' => $referenceCode,
                        'description' => "Đối soát phí cổng thanh toán đơn #$orderId: $cleanReason",
                        'created_by_user_id' => (int)$actor['id'],
                    ]);
                }
            }

            self::writeAuditLog(
                $pdo,
                (int)$actor['id'],
                'admin',
                'update_payment_processing_cost',
                'order_financial_snapshot',
                (string)$orderId,
                (int)$snap['store_id'],
                $orderId,
                $cleanReason,
                ['paymentCostStatus' => $prevStatus, 'paymentProcessingCostVnd' => $snap['payment_processing_cost_vnd']],
                ['paymentCostStatus' => 'known', 'paymentProcessingCostVnd' => $costVnd, 'finalContributionMarginVnd' => $finalMargin],
                $now
            );

            $pdo->commit();
            return [
                'ok' => true,
                'orderId' => (string)$orderId,
                'paymentCostStatus' => 'KNOWN',
                'paymentProcessingCostVnd' => $costVnd,
                'provisionalContributionMarginVnd' => $provMargin,
                'finalContributionMarginVnd' => $finalMargin,
            ];
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }
    }

    public static function writeAuditLog(
        PDO $pdo,
        ?int $actorUserId,
        string $actorRole,
        string $actionType,
        string $entityType,
        string $entityId,
        ?int $storeId,
        ?int $orderId,
        string $reason,
        ?array $before,
        ?array $after,
        ?int $nowTs = null
    ): void {
        if (!SchemaInspector::hasTable($pdo, 'financial_audit_logs')) {
            return;
        }
        $pdo->prepare(
            'INSERT INTO financial_audit_logs
             (actor_user_id, actor_role, action_type, entity_type, entity_id, store_id, order_id, reason, before_json, after_json, created_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
        )->execute([
            $actorUserId,
            $actorRole,
            $actionType,
            $entityType,
            $entityId,
            $storeId,
            $orderId,
            mb_substr($reason, 0, 500, 'UTF-8'),
            $before !== null ? json_encode($before, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) : null,
            $after !== null ? json_encode($after, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) : null,
            self::nowStr($nowTs),
        ]);
    }
}

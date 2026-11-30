-- FoodHub Migration: Dish-Level Completed-Order Reviews & Platform Financial Governance Engine
-- Version: 2026-11-29
-- Target: MySQL 8.0 / TiDB Cloud (food_delivery_app)
-- Additive migration ONLY. Never drops or overwrites historical data.
-- Do NOT auto-run inside HTTP requests; do NOT apply to production without explicit authorization.

-- ============================================================================
-- 1. Dish-Level Reviews (Strict Completed-Order Dish Eligibility & Store Average)
-- ============================================================================
CREATE TABLE IF NOT EXISTS dish_reviews (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT UNSIGNED NOT NULL,
    order_item_id BIGINT UNSIGNED NULL,
    dish_id BIGINT UNSIGNED NOT NULL,
    store_id BIGINT UNSIGNED NOT NULL,
    customer_id BIGINT UNSIGNED NOT NULL,
    rating TINYINT UNSIGNED NOT NULL,
    comment TEXT NULL,
    images_json TEXT NULL,
    seller_reply TEXT NULL,
    seller_replied_at DATETIME NULL,
    moderation_status ENUM('visible', 'hidden') NOT NULL DEFAULT 'visible',
    moderation_note VARCHAR(500) NULL,
    moderated_by_user_id BIGINT UNSIGNED NULL,
    moderated_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_dish_review_order_dish (order_id, dish_id),
    KEY ix_dish_reviews_dish_vis (dish_id, moderation_status, created_at),
    KEY ix_dish_reviews_store_vis (store_id, moderation_status, created_at),
    KEY ix_dish_reviews_customer (customer_id, created_at),
    CONSTRAINT fk_dish_rev_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE,
    CONSTRAINT fk_dish_rev_dish FOREIGN KEY (dish_id) REFERENCES dishes(id) ON DELETE CASCADE,
    CONSTRAINT fk_dish_rev_store FOREIGN KEY (store_id) REFERENCES stores(id) ON DELETE CASCADE,
    CONSTRAINT fk_dish_rev_customer FOREIGN KEY (customer_id) REFERENCES users(id),
    CONSTRAINT fk_dish_rev_mod FOREIGN KEY (moderated_by_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================================
-- 2. Additive Columns on Existing Tables (Orders, Vouchers, Refunds, Driver Ledger)
-- ============================================================================
ALTER TABLE vouchers ADD COLUMN funding_source ENUM('platform', 'merchant') NULL DEFAULT NULL AFTER store_id;

ALTER TABLE orders ADD COLUMN service_fee DECIMAL(12,2) NOT NULL DEFAULT 0.00 AFTER delivery_fee;

ALTER TABLE reviews ADD COLUMN driver_comment TEXT NULL AFTER comment;

ALTER TABLE refund_requests ADD COLUMN refund_scope ENUM('full', 'partial') NOT NULL DEFAULT 'full' AFTER amount;
ALTER TABLE refund_requests ADD COLUMN merchant_borne_vnd BIGINT NOT NULL DEFAULT 0 AFTER refund_scope;
ALTER TABLE refund_requests ADD COLUMN platform_borne_vnd BIGINT NOT NULL DEFAULT 0 AFTER merchant_borne_vnd;
ALTER TABLE refund_requests ADD COLUMN driver_borne_vnd BIGINT NOT NULL DEFAULT 0 AFTER platform_borne_vnd;
ALTER TABLE refund_requests ADD COLUMN commission_reversed_vnd BIGINT NOT NULL DEFAULT 0 AFTER driver_borne_vnd;
ALTER TABLE refund_requests ADD COLUMN service_fee_reversed_vnd BIGINT NOT NULL DEFAULT 0 AFTER commission_reversed_vnd;

ALTER TABLE driver_ledger_entries MODIFY COLUMN entry_type ENUM('delivery_earning', 'cod_collected', 'cod_remittance', 'platform_payout', 'adjustment', 'reversal') NOT NULL;
ALTER TABLE driver_ledger_entries ADD COLUMN idempotency_key VARCHAR(120) NULL DEFAULT NULL AFTER settlement_period_id;
ALTER TABLE driver_ledger_entries ADD COLUMN payload_hash CHAR(64) NULL DEFAULT NULL AFTER idempotency_key;
ALTER TABLE driver_ledger_entries ADD COLUMN reversal_of_entry_id BIGINT UNSIGNED NULL DEFAULT NULL AFTER payload_hash;
ALTER TABLE driver_ledger_entries ADD UNIQUE INDEX uq_driver_ledger_idem (idempotency_key);
ALTER TABLE driver_ledger_entries ADD UNIQUE INDEX uq_driver_ledger_reversal (reversal_of_entry_id);

-- ============================================================================
-- 3. Versioned Fee Policies & Per-Store Commission Agreements
-- ============================================================================
CREATE TABLE IF NOT EXISTS fee_policy_versions (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    policy_code VARCHAR(64) NOT NULL,
    title VARCHAR(180) NOT NULL,
    commission_rate_bps INT UNSIGNED NOT NULL DEFAULT 0,
    customer_service_fee_vnd BIGINT NOT NULL DEFAULT 0,
    driver_payout_rate_bps INT UNSIGNED NOT NULL DEFAULT 8500,
    tax_mode ENUM('none', 'exclusive', 'inclusive') NOT NULL DEFAULT 'none',
    tax_rate_bps INT UNSIGNED NOT NULL DEFAULT 0,
    rounding_mode VARCHAR(24) NOT NULL DEFAULT 'HALF_UP_VND',
    status ENUM('draft', 'pending_approval', 'active', 'superseded', 'archived') NOT NULL DEFAULT 'pending_approval',
    effective_from DATETIME NOT NULL,
    effective_to DATETIME NULL,
    change_reason VARCHAR(500) NOT NULL,
    created_by_user_id BIGINT UNSIGNED NULL,
    approved_by_user_id BIGINT UNSIGNED NULL,
    approved_at DATETIME NULL,
    is_locked BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_fee_policy_code (policy_code),
    KEY ix_fee_policy_active_window (status, effective_from, effective_to),
    CONSTRAINT fk_fee_pol_creator FOREIGN KEY (created_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT fk_fee_pol_approver FOREIGN KEY (approved_by_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS store_commission_agreements (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    store_id BIGINT UNSIGNED NOT NULL,
    agreement_code VARCHAR(64) NOT NULL,
    commission_rate_bps INT UNSIGNED NOT NULL,
    custom_service_fee_vnd BIGINT NULL DEFAULT NULL,
    status ENUM('draft', 'pending_confirmation', 'active', 'superseded', 'terminated') NOT NULL DEFAULT 'pending_confirmation',
    effective_from DATETIME NOT NULL,
    effective_to DATETIME NULL,
    merchant_confirmed_by_user_id BIGINT UNSIGNED NULL,
    merchant_confirmed_at DATETIME NULL,
    admin_approved_by_user_id BIGINT UNSIGNED NULL,
    admin_approved_at DATETIME NULL,
    reason VARCHAR(500) NOT NULL,
    is_locked BOOLEAN NOT NULL DEFAULT FALSE,
    created_by_user_id BIGINT UNSIGNED NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_store_comm_code (agreement_code),
    KEY ix_store_comm_lookup (store_id, status, effective_from, effective_to),
    CONSTRAINT fk_store_comm_store FOREIGN KEY (store_id) REFERENCES stores(id) ON DELETE CASCADE,
    CONSTRAINT fk_store_comm_mconf FOREIGN KEY (merchant_confirmed_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT fk_store_comm_aappr FOREIGN KEY (admin_approved_by_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Seed safe baseline (0% commission, 0 VND service fee, 85% driver payout) as active fallback
-- AND seed proposed initial FoodHub policy (10% commission, 2.000 VND service fee, 85% driver payout)
-- in `pending_approval` so fees are NEVER auto-enabled on production without Admin approval!
INSERT IGNORE INTO fee_policy_versions
    (policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps, tax_mode, tax_rate_bps, rounding_mode, status, effective_from, change_reason, is_locked)
VALUES
    ('BASELINE_NO_FEE', 'Chính sách nền trước khi bật thu phí (0% hoa hồng, 0đ phí dịch vụ, 85% tài xế)', 0, 0, 8500, 'none', 0, 'HALF_UP_VND', 'active', '2026-01-01 00:00:00', 'Mặc định tương thích trước khi phê duyệt thu phí trên production', TRUE),
    ('FH_STD_2026_V1', 'Chính sách phí chuẩn FoodHub đề xuất (10% hoa hồng quán, 2.000đ phí dịch vụ, 85% tài xế)', 1000, 2000, 8500, 'none', 0, 'HALF_UP_VND', 'pending_approval', '2026-11-29 00:00:00', 'Khởi tạo chính sách đề xuất chờ Admin phê duyệt kích hoạt', FALSE);

-- ============================================================================
-- 4. Per-Order Financial Snapshot (Immutable Obligation & Recognition Record)
-- ============================================================================
CREATE TABLE IF NOT EXISTS order_financial_snapshots (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT UNSIGNED NOT NULL,
    store_id BIGINT UNSIGNED NOT NULL,
    customer_id BIGINT UNSIGNED NOT NULL,
    snapshot_source ENUM('checkout_regular', 'checkout_ai', 'legacy_unallocated') NOT NULL DEFAULT 'checkout_regular',
    fee_policy_id BIGINT UNSIGNED NULL,
    fee_policy_code VARCHAR(64) NOT NULL,
    store_agreement_id BIGINT UNSIGNED NULL,
    rounding_mode VARCHAR(24) NOT NULL DEFAULT 'HALF_UP_VND',
    items_gross_vnd BIGINT NOT NULL,
    merchant_funded_item_discount_vnd BIGINT NOT NULL DEFAULT 0,
    merchant_funded_shipping_discount_vnd BIGINT NOT NULL DEFAULT 0,
    platform_item_discount_vnd BIGINT NOT NULL DEFAULT 0,
    platform_shipping_discount_vnd BIGINT NOT NULL DEFAULT 0,
    platform_service_fee_discount_vnd BIGINT NOT NULL DEFAULT 0,
    platform_funded_discount_vnd BIGINT NOT NULL DEFAULT 0,
    voucher_id BIGINT UNSIGNED NULL,
    voucher_code VARCHAR(64) NULL,
    voucher_funding_source ENUM('none', 'platform', 'merchant') NOT NULL DEFAULT 'none',
    commission_base_vnd BIGINT NOT NULL,
    commission_rate_bps INT UNSIGNED NOT NULL,
    merchant_commission_vnd BIGINT NOT NULL,
    merchant_other_deduction_vnd BIGINT NOT NULL DEFAULT 0,
    merchant_payable_vnd BIGINT NOT NULL,
    shipping_fee_gross_vnd BIGINT NOT NULL,
    driver_payout_rate_bps INT UNSIGNED NOT NULL,
    driver_payable_vnd BIGINT NOT NULL,
    delivery_spread_vnd BIGINT NOT NULL,
    customer_service_fee_gross_vnd BIGINT NOT NULL DEFAULT 0,
    tax_mode ENUM('none', 'exclusive', 'inclusive') NOT NULL DEFAULT 'none',
    tax_rate_bps INT UNSIGNED NOT NULL DEFAULT 0,
    tax_amount_vnd BIGINT NOT NULL DEFAULT 0,
    customer_payable_vnd BIGINT NOT NULL,
    payment_method ENUM('cash', 'payos') NOT NULL,
    payment_cost_status ENUM('known', 'unknown') NOT NULL DEFAULT 'unknown',
    payment_processing_cost_vnd BIGINT NULL DEFAULT NULL,
    other_variable_cost_vnd BIGINT NOT NULL DEFAULT 0,
    provisional_contribution_margin_vnd BIGINT NOT NULL,
    final_contribution_margin_vnd BIGINT NULL DEFAULT NULL,
    balance_check_delta_vnd BIGINT NOT NULL DEFAULT 0,
    recognition_state ENUM('quoted_obligation', 'recognized_completed', 'voided_cancelled', 'partially_refunded', 'fully_refunded', 'legacy_unallocated') NOT NULL DEFAULT 'quoted_obligation',
    locked_at DATETIME NOT NULL,
    recognized_at DATETIME NULL,
    voided_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_fin_snap_order (order_id),
    KEY ix_fin_snap_recog (recognition_state, recognized_at),
    KEY ix_fin_snap_store_recog (store_id, recognition_state, recognized_at),
    CONSTRAINT fk_fin_snap_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE,
    CONSTRAINT fk_fin_snap_store FOREIGN KEY (store_id) REFERENCES stores(id),
    CONSTRAINT fk_fin_snap_customer FOREIGN KEY (customer_id) REFERENCES users(id),
    CONSTRAINT fk_fin_snap_policy FOREIGN KEY (fee_policy_id) REFERENCES fee_policy_versions(id) ON DELETE SET NULL,
    CONSTRAINT fk_fin_snap_agreement FOREIGN KEY (store_agreement_id) REFERENCES store_commission_agreements(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================================
-- 5. Append-Only Platform Financial Ledger Entries
-- ============================================================================
CREATE TABLE IF NOT EXISTS platform_financial_entries (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_key VARCHAR(140) NOT NULL,
    idempotency_key VARCHAR(120) NULL,
    payload_hash CHAR(64) NULL,
    order_id BIGINT UNSIGNED NULL,
    store_id BIGINT UNSIGNED NULL,
    driver_id BIGINT UNSIGNED NULL,
    refund_request_id BIGINT UNSIGNED NULL,
    reversal_of_entry_id BIGINT UNSIGNED NULL,
    entry_category ENUM(
        'merchant_commission_rev',
        'customer_service_fee_rev',
        'delivery_spread_rev',
        'fee_reversal',
        'platform_promo_cost',
        'payment_processing_cost',
        'driver_incentive_cost',
        'platform_refund_cost',
        'other_variable_cost',
        'cash_collected_online',
        'cash_collected_cod_remit',
        'cash_paid_merchant',
        'cash_paid_driver',
        'cash_paid_refund',
        'manual_adjustment'
    ) NOT NULL,
    direction ENUM('credit', 'debit') NOT NULL,
    amount_vnd BIGINT NOT NULL,
    signed_revenue_vnd BIGINT NOT NULL DEFAULT 0,
    signed_cost_vnd BIGINT NOT NULL DEFAULT 0,
    signed_cash_in_vnd BIGINT NOT NULL DEFAULT 0,
    signed_cash_out_vnd BIGINT NOT NULL DEFAULT 0,
    effective_at DATETIME NOT NULL,
    reference_code VARCHAR(180) NULL,
    description VARCHAR(500) NOT NULL,
    created_by_user_id BIGINT UNSIGNED NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_plat_fin_event_key (event_key),
    UNIQUE KEY uq_plat_fin_idem (idempotency_key),
    UNIQUE KEY uq_plat_fin_reversal (reversal_of_entry_id),
    KEY ix_plat_fin_effective (effective_at, entry_category),
    KEY ix_plat_fin_order (order_id),
    KEY ix_plat_fin_store (store_id, effective_at),
    CONSTRAINT fk_plat_fin_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE SET NULL,
    CONSTRAINT fk_plat_fin_store FOREIGN KEY (store_id) REFERENCES stores(id) ON DELETE SET NULL,
    CONSTRAINT fk_plat_fin_driver FOREIGN KEY (driver_id) REFERENCES drivers(id) ON DELETE SET NULL,
    CONSTRAINT fk_plat_fin_actor FOREIGN KEY (created_by_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================================
-- 6. Merchant Settlement Periods, Merchant Ledger, Payouts & Discrepancy Inquiries
-- ============================================================================
CREATE TABLE IF NOT EXISTS merchant_settlement_periods (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    store_id BIGINT UNSIGNED NOT NULL,
    period_code VARCHAR(40) NOT NULL,
    period_start DATETIME NOT NULL,
    period_end DATETIME NOT NULL,
    items_gross_vnd BIGINT NOT NULL DEFAULT 0,
    merchant_discount_vnd BIGINT NOT NULL DEFAULT 0,
    commission_vnd BIGINT NOT NULL DEFAULT 0,
    refund_deduction_vnd BIGINT NOT NULL DEFAULT 0,
    adjustment_vnd BIGINT NOT NULL DEFAULT 0,
    net_payable_vnd BIGINT NOT NULL DEFAULT 0,
    paid_amount_vnd BIGINT NOT NULL DEFAULT 0,
    remaining_payable_vnd BIGINT NOT NULL DEFAULT 0,
    status ENUM('open', 'closed_pending_payout', 'partially_paid', 'paid') NOT NULL DEFAULT 'open',
    closed_by_user_id BIGINT UNSIGNED NULL,
    closed_at DATETIME NULL,
    note VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_merch_settle_store_period (store_id, period_code),
    KEY ix_merch_settle_status (status, created_at),
    CONSTRAINT fk_merch_settle_store FOREIGN KEY (store_id) REFERENCES stores(id) ON DELETE CASCADE,
    CONSTRAINT fk_merch_settle_closer FOREIGN KEY (closed_by_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS merchant_ledger_entries (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    store_id BIGINT UNSIGNED NOT NULL,
    order_id BIGINT UNSIGNED NULL,
    settlement_period_id BIGINT UNSIGNED NULL,
    event_key VARCHAR(140) NOT NULL,
    idempotency_key VARCHAR(120) NULL,
    payload_hash CHAR(64) NULL,
    reversal_of_entry_id BIGINT UNSIGNED NULL,
    entry_type ENUM('order_receivable', 'refund_chargeback', 'manual_adjustment', 'reversal') NOT NULL,
    items_gross_vnd BIGINT NOT NULL DEFAULT 0,
    merchant_discount_vnd BIGINT NOT NULL DEFAULT 0,
    commission_vnd BIGINT NOT NULL DEFAULT 0,
    payable_delta_vnd BIGINT NOT NULL,
    reference_code VARCHAR(180) NULL,
    description VARCHAR(500) NOT NULL,
    effective_at DATETIME NOT NULL,
    created_by_user_id BIGINT UNSIGNED NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_merch_ledger_event (event_key),
    UNIQUE KEY uq_merch_ledger_idem (idempotency_key),
    UNIQUE KEY uq_merch_ledger_rev (reversal_of_entry_id),
    KEY ix_merch_ledger_store_eff (store_id, effective_at),
    KEY ix_merch_ledger_period (settlement_period_id),
    KEY ix_merch_ledger_order (order_id),
    CONSTRAINT fk_merch_ledger_store FOREIGN KEY (store_id) REFERENCES stores(id) ON DELETE CASCADE,
    CONSTRAINT fk_merch_ledger_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE SET NULL,
    CONSTRAINT fk_merch_ledger_period FOREIGN KEY (settlement_period_id) REFERENCES merchant_settlement_periods(id) ON DELETE SET NULL,
    CONSTRAINT fk_merch_ledger_actor FOREIGN KEY (created_by_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS merchant_payouts (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    store_id BIGINT UNSIGNED NOT NULL,
    settlement_period_id BIGINT UNSIGNED NOT NULL,
    idempotency_key VARCHAR(120) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    reversal_of_payout_id BIGINT UNSIGNED NULL,
    amount_vnd BIGINT NOT NULL,
    payout_method VARCHAR(40) NOT NULL DEFAULT 'bank_transfer_manual',
    reference_code VARCHAR(180) NOT NULL,
    proof_note VARCHAR(500) NOT NULL,
    status ENUM('recorded_paid', 'reversed') NOT NULL DEFAULT 'recorded_paid',
    paid_at DATETIME NOT NULL,
    recorded_by_user_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_merch_payout_idem (idempotency_key),
    UNIQUE KEY uq_merch_payout_rev (reversal_of_payout_id),
    KEY ix_merch_payout_period (settlement_period_id, status),
    KEY ix_merch_payout_store (store_id, paid_at),
    CONSTRAINT fk_merch_payout_store FOREIGN KEY (store_id) REFERENCES stores(id) ON DELETE CASCADE,
    CONSTRAINT fk_merch_payout_period FOREIGN KEY (settlement_period_id) REFERENCES merchant_settlement_periods(id) ON DELETE CASCADE,
    CONSTRAINT fk_merch_payout_actor FOREIGN KEY (recorded_by_user_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS merchant_settlement_inquiries (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    store_id BIGINT UNSIGNED NOT NULL,
    settlement_period_id BIGINT UNSIGNED NULL,
    order_id BIGINT UNSIGNED NULL,
    created_by_user_id BIGINT UNSIGNED NOT NULL,
    idempotency_key VARCHAR(120) NULL,
    subject VARCHAR(200) NOT NULL,
    message TEXT NOT NULL,
    status ENUM('open', 'in_review', 'resolved') NOT NULL DEFAULT 'open',
    admin_reply TEXT NULL,
    replied_by_user_id BIGINT UNSIGNED NULL,
    replied_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_merch_inq_idem (store_id, idempotency_key),
    KEY ix_merch_inq_store (store_id, created_at),
    KEY ix_merch_inq_status (status, created_at),
    CONSTRAINT fk_merch_inq_store FOREIGN KEY (store_id) REFERENCES stores(id) ON DELETE CASCADE,
    CONSTRAINT fk_merch_inq_creator FOREIGN KEY (created_by_user_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================================
-- 7. Financial Governance Audit Logs
-- ============================================================================
CREATE TABLE IF NOT EXISTS financial_audit_logs (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor_user_id BIGINT UNSIGNED NULL,
    actor_role VARCHAR(32) NOT NULL,
    action_type VARCHAR(64) NOT NULL,
    entity_type VARCHAR(64) NOT NULL,
    entity_id VARCHAR(64) NOT NULL,
    store_id BIGINT UNSIGNED NULL,
    order_id BIGINT UNSIGNED NULL,
    reason VARCHAR(500) NOT NULL,
    before_json MEDIUMTEXT NULL,
    after_json MEDIUMTEXT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY ix_fin_audit_entity (entity_type, entity_id),
    KEY ix_fin_audit_created (created_at),
    KEY ix_fin_audit_order (order_id),
    CONSTRAINT fk_fin_audit_actor FOREIGN KEY (actor_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

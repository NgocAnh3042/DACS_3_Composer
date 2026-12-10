"""Deploy FoodHub 8-Stage Platform Upgrade & Additive TiDB Migrations to Alwaysdata.

Safety guarantees:
- Verified SSH host-key SHA256 fingerprint BEFORE password authentication (via alwaysdata.py).
- Never prints or logs passwords, API keys, tokens, or private config contents.
- Saves full schema + row-count snapshot and PHP file backups under /home/chinh/private/foodhub/backups/upgrade-<ts>/.
- Applies additive TiDB Cloud (`food_delivery_app`) migrations idempotently via `information_schema` checks;
  never drops, resets, or overwrites existing rows.
- Lints every staged PHP file (`php -l`) BEFORE atomic rename into /home/chinh/www/food-delivery-api/,
  uploading `api/index.php` LAST and verifying SHA-256 checksums of all uploaded files.
"""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import stat
import time

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)


FILES_TO_DEPLOY = [
    'runtime.php',
    'database/connection.php',
    'domain/DomainException.php',
    'domain/DishOptionService.php',
    'domain/StoreHoursService.php',
    'domain/FinancialEngineService.php',
    'domain/MerchantSettlementService.php',
    'domain/AdminFinanceService.php',
    'domain/PaymentRefundService.php',
    'domain/ShipperLedgerService.php',
    'domain/OrderDomainService.php',
    'domain/OrderLifecycleService.php',
    'domain/ComplaintService.php',
    'domain/ReviewFavoriteService.php',
    'tools/dispatch-scheduled-orders.php',
    'ai/FoodHubSystemPrompt.php',
    'ai/FoodHubKnowledgeBase.php',
    'ai/ConversationContext.php',
    'ai/UserPersonalization.php',
    'ai/AiQualityMonitor.php',
    'ai/FoodHubSupport.php',
    'ai/MenuKnowledge.php',
    'ai/MealChat.php',
    'ai/MealAdvisor.php',
    'ai/AiOrderDraftService.php',
    'ai/AiOrderingOrchestrator.php',
    'ai/meal-advisor-route.php',
    'ai/ai-order-draft-route.php',
    'ai/ai-personalization-route.php',
    'recommendation/SearchHistoryService.php',
    'recommendation/RecommendationEngine.php',
    'recommendation/recommendation-route.php',
    # Keep entrypoint strictly LAST so all domain/AI dependencies exist before router switchover!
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
    $tables = ['users', 'stores', 'dishes', 'orders', 'payments', 'vouchers', 'deliveries'];
    $out = [];
    foreach ($tables as $t) {
        $out[$t] = (int)$pdo->query("SELECT COUNT(*) FROM `$t`")->fetchColumn();
    }
    return $out;
}

function hasTable(PDO $pdo, string $table): bool {
    $s = $pdo->prepare("SELECT 1 FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ? LIMIT 1");
    $s->execute([$table]);
    return (bool)$s->fetchColumn();
}

function hasColumn(PDO $pdo, string $table, string $column): bool {
    $s = $pdo->prepare("SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ? LIMIT 1");
    $s->execute([$table, $column]);
    return (bool)$s->fetchColumn();
}

function hasIndex(PDO $pdo, string $table, string $indexName): bool {
    $s = $pdo->prepare("SELECT 1 FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ? LIMIT 1");
    $s->execute([$table, $indexName]);
    return (bool)$s->fetchColumn();
}

// 1. Save full DDL + row-count snapshot BEFORE touching schema
$beforeCounts = rowCounts($pdo);
$allTables = $pdo->query("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE' ORDER BY table_name")->fetchAll(PDO::FETCH_COLUMN);
$ddlSnapshot = [];
foreach ($allTables as $tbl) {
    $row = $pdo->query("SHOW CREATE TABLE `$tbl`")->fetch(PDO::FETCH_NUM);
    $ddlSnapshot[$tbl] = $row[1] ?? '';
}
file_put_contents(
    $backupDir . '/tidb-schema-before.json',
    json_encode(['captured_at' => date('c'), 'database' => $dbName, 'counts' => $beforeCounts, 'ddl' => $ddlSnapshot], JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE)
);
@chmod($backupDir . '/tidb-schema-before.json', 0600);

$applied = [];

// 2. Additive CREATE TABLE IF NOT EXISTS statements (TiDB 8.0 / MySQL 8.0 compatible, all AUTO_INCREMENT PKs)
$createTables = [
    'order_idempotency' => "CREATE TABLE IF NOT EXISTS order_idempotency (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        user_id BIGINT UNSIGNED NOT NULL,
        idempotency_key VARCHAR(120) NOT NULL,
        payload_hash CHAR(64) NOT NULL,
        order_id BIGINT UNSIGNED NULL,
        status ENUM('processing', 'completed', 'failed') NOT NULL DEFAULT 'processing',
        response_json MEDIUMTEXT NULL,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
        UNIQUE KEY uq_order_idem_user_key (user_id, idempotency_key),
        KEY ix_order_idem_order (order_id),
        CONSTRAINT fk_order_idem_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
        CONSTRAINT fk_order_idem_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE SET NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'refund_requests' => "CREATE TABLE IF NOT EXISTS refund_requests (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        order_id BIGINT UNSIGNED NOT NULL,
        payment_id BIGINT UNSIGNED NULL,
        customer_id BIGINT UNSIGNED NOT NULL,
        requested_by_user_id BIGINT UNSIGNED NULL,
        amount DECIMAL(12,2) NOT NULL,
        reason VARCHAR(500) NOT NULL,
        trigger_source ENUM('customer_cancel','seller_cancel','admin_cancel','late_webhook_after_cancel','manual_admin','customer_request') NOT NULL DEFAULT 'manual_admin',
        status ENUM('pending_review','approved','refunded','rejected') NOT NULL DEFAULT 'pending_review',
        refund_reference VARCHAR(180) NULL,
        resolution_note VARCHAR(500) NULL,
        processed_by_user_id BIGINT UNSIGNED NULL,
        processed_at DATETIME NULL,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
        UNIQUE KEY uq_refund_order_payment (order_id, payment_id),
        KEY ix_refund_status_created (status, created_at),
        KEY ix_refund_customer (customer_id, created_at),
        CONSTRAINT fk_refund_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE,
        CONSTRAINT fk_refund_payment FOREIGN KEY (payment_id) REFERENCES payments(id) ON DELETE SET NULL,
        CONSTRAINT fk_refund_customer FOREIGN KEY (customer_id) REFERENCES users(id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'refund_request_logs' => "CREATE TABLE IF NOT EXISTS refund_request_logs (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        refund_request_id BIGINT UNSIGNED NOT NULL,
        actor_user_id BIGINT UNSIGNED NULL,
        from_status VARCHAR(32) NULL,
        to_status VARCHAR(32) NOT NULL,
        note VARCHAR(500) NULL,
        reference_code VARCHAR(180) NULL,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        KEY ix_refund_logs_req (refund_request_id, created_at),
        CONSTRAINT fk_refund_log_req FOREIGN KEY (refund_request_id) REFERENCES refund_requests(id) ON DELETE CASCADE,
        CONSTRAINT fk_refund_log_actor FOREIGN KEY (actor_user_id) REFERENCES users(id) ON DELETE SET NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'complaints' => "CREATE TABLE IF NOT EXISTS complaints (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        code VARCHAR(40) NOT NULL,
        order_id BIGINT UNSIGNED NOT NULL,
        customer_id BIGINT UNSIGNED NOT NULL,
        store_id BIGINT UNSIGNED NOT NULL,
        assigned_admin_id BIGINT UNSIGNED NULL,
        conversation_id BIGINT UNSIGNED NULL,
        idempotency_key VARCHAR(120) NULL,
        category ENUM('missing_item','wrong_item','food_quality','late_delivery','driver_behavior','payment_issue','other') NOT NULL DEFAULT 'other',
        title VARCHAR(180) NOT NULL,
        description TEXT NOT NULL,
        images_json TEXT NULL,
        status ENUM('open','in_review','responded','resolved','closed','reopened') NOT NULL DEFAULT 'open',
        resolution_type ENUM('explanation','voucher_compensation','refund_requested','rejected','other') NULL,
        resolution_note VARCHAR(600) NULL,
        resolved_at DATETIME NULL,
        closed_at DATETIME NULL,
        reopened_count SMALLINT UNSIGNED NOT NULL DEFAULT 0,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
        UNIQUE KEY uq_complaint_code (code),
        UNIQUE KEY uq_complaint_customer_idem (customer_id, idempotency_key),
        KEY ix_complaints_status_created (status, created_at),
        KEY ix_complaints_customer (customer_id, created_at),
        KEY ix_complaints_order (order_id),
        KEY ix_complaints_assigned (assigned_admin_id, status),
        CONSTRAINT fk_complaints_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE,
        CONSTRAINT fk_complaints_customer FOREIGN KEY (customer_id) REFERENCES users(id),
        CONSTRAINT fk_complaints_store FOREIGN KEY (store_id) REFERENCES stores(id),
        CONSTRAINT fk_complaints_admin FOREIGN KEY (assigned_admin_id) REFERENCES users(id) ON DELETE SET NULL,
        CONSTRAINT fk_complaints_conv FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE SET NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'complaint_logs' => "CREATE TABLE IF NOT EXISTS complaint_logs (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        complaint_id BIGINT UNSIGNED NOT NULL,
        actor_user_id BIGINT UNSIGNED NULL,
        actor_role VARCHAR(32) NOT NULL DEFAULT 'system',
        action VARCHAR(40) NOT NULL,
        from_status VARCHAR(32) NULL,
        to_status VARCHAR(32) NOT NULL,
        message TEXT NULL,
        attachments_json TEXT NULL,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        KEY ix_complaint_logs_cid (complaint_id, created_at),
        CONSTRAINT fk_complaint_logs_cid FOREIGN KEY (complaint_id) REFERENCES complaints(id) ON DELETE CASCADE,
        CONSTRAINT fk_complaint_logs_actor FOREIGN KEY (actor_user_id) REFERENCES users(id) ON DELETE SET NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'settlement_periods' => "CREATE TABLE IF NOT EXISTS settlement_periods (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        driver_id BIGINT UNSIGNED NOT NULL,
        period_code VARCHAR(40) NOT NULL,
        period_start DATETIME NOT NULL,
        period_end DATETIME NOT NULL,
        gross_shipping_fee DECIMAL(12,2) NOT NULL DEFAULT 0,
        driver_earning DECIMAL(12,2) NOT NULL DEFAULT 0,
        cod_collected DECIMAL(12,2) NOT NULL DEFAULT 0,
        cod_remitted DECIMAL(12,2) NOT NULL DEFAULT 0,
        platform_payable DECIMAL(12,2) NOT NULL DEFAULT 0,
        driver_payable DECIMAL(12,2) NOT NULL DEFAULT 0,
        adjustment_amount DECIMAL(12,2) NOT NULL DEFAULT 0,
        status ENUM('open','pending_settlement','settled') NOT NULL DEFAULT 'open',
        settled_by_user_id BIGINT UNSIGNED NULL,
        settlement_reference VARCHAR(180) NULL,
        note VARCHAR(500) NULL,
        settled_at DATETIME NULL,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
        UNIQUE KEY uq_settlement_driver_period (driver_id, period_code),
        KEY ix_settlement_status (status, created_at),
        CONSTRAINT fk_settlement_driver FOREIGN KEY (driver_id) REFERENCES drivers(id) ON DELETE CASCADE,
        CONSTRAINT fk_settlement_actor FOREIGN KEY (settled_by_user_id) REFERENCES users(id) ON DELETE SET NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'driver_ledger_entries' => "CREATE TABLE IF NOT EXISTS driver_ledger_entries (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        driver_id BIGINT UNSIGNED NOT NULL,
        order_id BIGINT UNSIGNED NULL,
        settlement_period_id BIGINT UNSIGNED NULL,
        entry_type ENUM('delivery_earning','cod_collected','cod_remittance','platform_payout','adjustment') NOT NULL,
        shipping_fee_paid_by_customer DECIMAL(12,2) NOT NULL DEFAULT 0,
        driver_earning_amount DECIMAL(12,2) NOT NULL DEFAULT 0,
        cod_collected_amount DECIMAL(12,2) NOT NULL DEFAULT 0,
        driver_payable_delta DECIMAL(12,2) NOT NULL DEFAULT 0,
        platform_payable_delta DECIMAL(12,2) NOT NULL DEFAULT 0,
        description VARCHAR(500) NOT NULL,
        reference_code VARCHAR(160) NULL,
        created_by_user_id BIGINT UNSIGNED NULL,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        UNIQUE KEY uq_ledger_order_entry (order_id, entry_type),
        KEY ix_ledger_driver_created (driver_id, created_at),
        KEY ix_ledger_settlement (settlement_period_id),
        CONSTRAINT fk_ledger_driver FOREIGN KEY (driver_id) REFERENCES drivers(id) ON DELETE CASCADE,
        CONSTRAINT fk_ledger_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE SET NULL,
        CONSTRAINT fk_ledger_period FOREIGN KEY (settlement_period_id) REFERENCES settlement_periods(id) ON DELETE SET NULL,
        CONSTRAINT fk_ledger_actor FOREIGN KEY (created_by_user_id) REFERENCES users(id) ON DELETE SET NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'reviews' => "CREATE TABLE IF NOT EXISTS reviews (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        order_id BIGINT UNSIGNED NOT NULL,
        customer_id BIGINT UNSIGNED NOT NULL,
        store_id BIGINT UNSIGNED NOT NULL,
        driver_id BIGINT UNSIGNED NULL,
        store_rating TINYINT UNSIGNED NOT NULL,
        driver_rating TINYINT UNSIGNED NULL,
        comment TEXT NULL,
        images_json TEXT NULL,
        seller_reply TEXT NULL,
        seller_replied_at DATETIME NULL,
        moderation_status ENUM('visible','hidden') NOT NULL DEFAULT 'visible',
        moderation_note VARCHAR(500) NULL,
        moderated_by_user_id BIGINT UNSIGNED NULL,
        moderated_at DATETIME NULL,
        created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
        updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
        UNIQUE KEY uq_review_order (order_id),
        KEY ix_reviews_store_visible (store_id, moderation_status, created_at),
        KEY ix_reviews_driver_visible (driver_id, moderation_status, created_at),
        CONSTRAINT fk_reviews_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE,
        CONSTRAINT fk_reviews_customer FOREIGN KEY (customer_id) REFERENCES users(id),
        CONSTRAINT fk_reviews_store FOREIGN KEY (store_id) REFERENCES stores(id),
        CONSTRAINT fk_reviews_driver FOREIGN KEY (driver_id) REFERENCES drivers(id) ON DELETE SET NULL,
        CONSTRAINT fk_reviews_moderator FOREIGN KEY (moderated_by_user_id) REFERENCES users(id) ON DELETE SET NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'dish_reviews' => "CREATE TABLE IF NOT EXISTS dish_reviews (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'fee_policy_versions' => "CREATE TABLE IF NOT EXISTS fee_policy_versions (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'store_commission_agreements' => "CREATE TABLE IF NOT EXISTS store_commission_agreements (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'order_financial_snapshots' => "CREATE TABLE IF NOT EXISTS order_financial_snapshots (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'platform_financial_entries' => "CREATE TABLE IF NOT EXISTS platform_financial_entries (
        id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
        event_key VARCHAR(140) NOT NULL,
        idempotency_key VARCHAR(120) NULL,
        payload_hash CHAR(64) NULL,
        order_id BIGINT UNSIGNED NULL,
        store_id BIGINT UNSIGNED NULL,
        driver_id BIGINT UNSIGNED NULL,
        refund_request_id BIGINT UNSIGNED NULL,
        reversal_of_entry_id BIGINT UNSIGNED NULL,
        entry_category ENUM('merchant_commission_rev','customer_service_fee_rev','delivery_spread_rev','fee_reversal','platform_promo_cost','payment_processing_cost','driver_incentive_cost','platform_refund_cost','other_variable_cost','cash_collected_online','cash_collected_cod_remit','cash_paid_merchant','cash_paid_driver','cash_paid_refund','manual_adjustment') NOT NULL,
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'merchant_settlement_periods' => "CREATE TABLE IF NOT EXISTS merchant_settlement_periods (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'merchant_ledger_entries' => "CREATE TABLE IF NOT EXISTS merchant_ledger_entries (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'merchant_payouts' => "CREATE TABLE IF NOT EXISTS merchant_payouts (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'merchant_settlement_inquiries' => "CREATE TABLE IF NOT EXISTS merchant_settlement_inquiries (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",

    'financial_audit_logs' => "CREATE TABLE IF NOT EXISTS financial_audit_logs (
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
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",
];

foreach ($createTables as $tbl => $sql) {
    $existed = hasTable($pdo, $tbl);
    $pdo->exec($sql);
    $applied[] = ($existed ? 'kept_table:' : 'created_table:') . $tbl;
}

// 3. Single-column additive ALTER TABLE statements guarded by information_schema
$alterColumns = [
    ['orders', 'scheduled_for', "ALTER TABLE orders ADD COLUMN scheduled_for DATETIME NULL DEFAULT NULL AFTER payment_status"],
    ['orders', 'prep_reminded_at', "ALTER TABLE orders ADD COLUMN prep_reminded_at DATETIME NULL DEFAULT NULL AFTER scheduled_for"],
    ['orders', 'dispatch_opened_at', "ALTER TABLE orders ADD COLUMN dispatch_opened_at DATETIME NULL DEFAULT NULL AFTER prep_reminded_at"],
    ['order_vouchers', 'voucher_state', "ALTER TABLE order_vouchers ADD COLUMN voucher_state ENUM('applied', 'restored') NOT NULL DEFAULT 'applied'"],
    ['order_vouchers', 'restored_at', "ALTER TABLE order_vouchers ADD COLUMN restored_at DATETIME NULL DEFAULT NULL"],
    ['store_opening_hours', 'is_closed', "ALTER TABLE store_opening_hours ADD COLUMN is_closed BOOLEAN NOT NULL DEFAULT FALSE AFTER weekday"],
    ['store_opening_hours', 'break_start', "ALTER TABLE store_opening_hours ADD COLUMN break_start TIME NULL DEFAULT NULL AFTER close_time"],
    ['store_opening_hours', 'break_end', "ALTER TABLE store_opening_hours ADD COLUMN break_end TIME NULL DEFAULT NULL AFTER break_start"],
    ['stores', 'closed_until', "ALTER TABLE stores ADD COLUMN closed_until DATETIME NULL DEFAULT NULL AFTER is_open"],
    ['stores', 'closure_reason', "ALTER TABLE stores ADD COLUMN closure_reason VARCHAR(255) NULL DEFAULT NULL AFTER closed_until"],
    ['deliveries', 'estimated_distance_km', "ALTER TABLE deliveries ADD COLUMN estimated_distance_km DECIMAL(8,2) NULL DEFAULT NULL AFTER driver_earning"],
    ['deliveries', 'route_distance_km', "ALTER TABLE deliveries ADD COLUMN route_distance_km DECIMAL(8,2) NULL DEFAULT NULL AFTER estimated_distance_km"],
    ['deliveries', 'estimated_minutes', "ALTER TABLE deliveries ADD COLUMN estimated_minutes SMALLINT UNSIGNED NULL DEFAULT NULL AFTER route_distance_km"],
    ['deliveries', 'otp_hash', "ALTER TABLE deliveries ADD COLUMN otp_hash VARCHAR(128) NULL DEFAULT NULL AFTER delivered_at"],
    ['deliveries', 'otp_expires_at', "ALTER TABLE deliveries ADD COLUMN otp_expires_at DATETIME NULL DEFAULT NULL AFTER otp_hash"],
    ['deliveries', 'otp_attempts', "ALTER TABLE deliveries ADD COLUMN otp_attempts SMALLINT UNSIGNED NOT NULL DEFAULT 0 AFTER otp_expires_at"],
    ['deliveries', 'otp_verified_at', "ALTER TABLE deliveries ADD COLUMN otp_verified_at DATETIME NULL DEFAULT NULL AFTER otp_attempts"],
    ['deliveries', 'otp_override_reason', "ALTER TABLE deliveries ADD COLUMN otp_override_reason VARCHAR(255) NULL DEFAULT NULL AFTER otp_verified_at"],
    // 2026-11-29 Additive columns (vouchers, orders, reviews, refund_requests, driver_ledger_entries)
    ['vouchers', 'funding_source', "ALTER TABLE vouchers ADD COLUMN funding_source ENUM('platform', 'merchant') NULL DEFAULT NULL AFTER store_id"],
    ['orders', 'service_fee', "ALTER TABLE orders ADD COLUMN service_fee DECIMAL(12,2) NOT NULL DEFAULT 0.00 AFTER delivery_fee"],
    ['reviews', 'driver_comment', "ALTER TABLE reviews ADD COLUMN driver_comment TEXT NULL AFTER comment"],
    ['refund_requests', 'refund_scope', "ALTER TABLE refund_requests ADD COLUMN refund_scope ENUM('full', 'partial') NOT NULL DEFAULT 'full' AFTER amount"],
    ['refund_requests', 'merchant_borne_vnd', "ALTER TABLE refund_requests ADD COLUMN merchant_borne_vnd BIGINT NOT NULL DEFAULT 0 AFTER refund_scope"],
    ['refund_requests', 'platform_borne_vnd', "ALTER TABLE refund_requests ADD COLUMN platform_borne_vnd BIGINT NOT NULL DEFAULT 0 AFTER merchant_borne_vnd"],
    ['refund_requests', 'driver_borne_vnd', "ALTER TABLE refund_requests ADD COLUMN driver_borne_vnd BIGINT NOT NULL DEFAULT 0 AFTER platform_borne_vnd"],
    ['refund_requests', 'commission_reversed_vnd', "ALTER TABLE refund_requests ADD COLUMN commission_reversed_vnd BIGINT NOT NULL DEFAULT 0 AFTER driver_borne_vnd"],
    ['refund_requests', 'service_fee_reversed_vnd', "ALTER TABLE refund_requests ADD COLUMN service_fee_reversed_vnd BIGINT NOT NULL DEFAULT 0 AFTER commission_reversed_vnd"],
    ['driver_ledger_entries', 'idempotency_key', "ALTER TABLE driver_ledger_entries ADD COLUMN idempotency_key VARCHAR(120) NULL DEFAULT NULL AFTER settlement_period_id"],
    ['driver_ledger_entries', 'payload_hash', "ALTER TABLE driver_ledger_entries ADD COLUMN payload_hash CHAR(64) NULL DEFAULT NULL AFTER idempotency_key"],
    ['driver_ledger_entries', 'reversal_of_entry_id', "ALTER TABLE driver_ledger_entries ADD COLUMN reversal_of_entry_id BIGINT UNSIGNED NULL DEFAULT NULL AFTER payload_hash"],
];

foreach ($alterColumns as [$tbl, $col, $sql]) {
    if (!hasColumn($pdo, $tbl, $col)) {
        $pdo->exec($sql);
        $applied[] = "added_col:$tbl.$col";
    } else {
        $applied[] = "kept_col:$tbl.$col";
    }
}

// Extend driver_ledger_entries.entry_type enum with 'reversal' if missing
$dleType = (string)$pdo->query("SELECT COLUMN_TYPE FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'driver_ledger_entries' AND column_name = 'entry_type' LIMIT 1")->fetchColumn();
if ($dleType !== '' && !str_contains($dleType, "'reversal'")) {
    $pdo->exec("ALTER TABLE driver_ledger_entries MODIFY COLUMN entry_type ENUM('delivery_earning', 'cod_collected', 'cod_remittance', 'platform_payout', 'adjustment', 'reversal') NOT NULL");
    $applied[] = 'extended_enum:driver_ledger_entries.entry_type';
} else {
    $applied[] = 'kept_enum:driver_ledger_entries.entry_type';
}

$extraIndexes = [
    ['orders', 'ix_orders_scheduled', "ALTER TABLE orders ADD INDEX ix_orders_scheduled (status, scheduled_for)"],
    ['driver_ledger_entries', 'uq_driver_ledger_idem', "ALTER TABLE driver_ledger_entries ADD UNIQUE INDEX uq_driver_ledger_idem (idempotency_key)"],
    ['driver_ledger_entries', 'uq_driver_ledger_reversal', "ALTER TABLE driver_ledger_entries ADD UNIQUE INDEX uq_driver_ledger_reversal (reversal_of_entry_id)"],
];
foreach ($extraIndexes as [$tbl, $idx, $sql]) {
    if (!hasIndex($pdo, $tbl, $idx)) {
        $pdo->exec($sql);
        $applied[] = "added_idx:$tbl.$idx";
    } else {
        $applied[] = "kept_idx:$tbl.$idx";
    }
}

// Seed safe production default fee policies (BASELINE_NO_FEE active 0%/0đ; FH_STD_2026_V1 pending_approval)
$pdo->exec("INSERT IGNORE INTO fee_policy_versions
    (policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps, tax_mode, tax_rate_bps, rounding_mode, status, effective_from, change_reason, is_locked)
    VALUES
    ('BASELINE_NO_FEE', 'Chính sách nền trước khi bật thu phí (0% hoa hồng, 0đ phí dịch vụ, 85% tài xế)', 0, 0, 8500, 'none', 0, 'HALF_UP_VND', 'active', '2026-01-01 00:00:00', 'Mặc định tương thích trước khi phê duyệt thu phí trên production', TRUE),
    ('FH_STD_2026_V1', 'Chính sách phí chuẩn FoodHub đề xuất (10% hoa hồng quán, 2.000đ phí dịch vụ, 85% tài xế)', 1000, 2000, 8500, 'none', 0, 'HALF_UP_VND', 'pending_approval', '2026-11-29 00:00:00', 'Khởi tạo chính sách đề xuất chờ Admin phê duyệt kích hoạt', FALSE)");
$applied[] = 'seeded_fee_policies:BASELINE_NO_FEE(active)+FH_STD_2026_V1(pending_approval)';

// 4. Verify integrity: table count, 0 missing AUTO_INCREMENT PKs, and unchanged row counts!
$afterCounts = rowCounts($pdo);
if ($afterCounts !== $beforeCounts) {
    throw new RuntimeException('Row count mismatch after additive migration!');
}
$totalTables = (int)$pdo->query("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'")->fetchColumn();
$missingAutoInc = (int)$pdo->query("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND column_name = 'id' AND column_key = 'PRI' AND extra NOT LIKE '%auto_increment%'")->fetchColumn();
if ($missingAutoInc !== 0) {
    throw new RuntimeException('Detected primary id column missing AUTO_INCREMENT: ' . $missingAutoInc);
}

echo json_encode([
    'database' => $dbName,
    'total_tables' => $totalTables,
    'missing_auto_increment' => $missingAutoInc,
    'counts_preserved' => true,
    'row_counts' => $afterCounts,
    'applied' => $applied,
], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) . PHP_EOL;
"""


def main():
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        if sftp.normalize('.') != deploy.HOME:
            raise RuntimeError('Unexpected SSH home directory.')

        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/upgrade-' + ts
        deploy.mkdir(sftp, backup, 0o700)

        # 1. Back up existing public PHP files before any change
        backed_up_files = 0
        for name in FILES_TO_DEPLOY:
            path = deploy.PUBLIC + '/' + name
            try:
                st = sftp.lstat(path)
                if not stat.S_ISREG(st.st_mode):
                    raise RuntimeError(f'Unexpected special file at {name}')
                target = backup + '/public/' + name
                deploy.mkdir(sftp, target.rsplit('/', 1)[0], 0o700)
                with sftp.open(path, 'rb') as src, sftp.open(target, 'wb') as dst:
                    dst.write(src.read())
                sftp.chmod(target, 0o600)
                backed_up_files += 1
            except FileNotFoundError:
                pass

        # 2. Upload all candidate PHP files into private staging & run `php -l` on EVERY file first!
        for name in FILES_TO_DEPLOY:
            local_src = deploy.ROOT / 'backenddd' / name
            if not local_src.is_file():
                raise RuntimeError(f'Missing local file: {name}')
            stage = backup + '/candidate/' + name
            deploy.upload_atomic(sftp, local_src, stage, 0o600)
            deploy.run(client, 'php -l ' + shlex.quote(stage))

        # 3. Upload migration script to private backup directory & execute against TiDB Cloud (`food_delivery_app`)
        mig_script_remote = backup + '/run_tidb_migration.php'
        with sftp.open(mig_script_remote, 'wb') as mf:
            mf.write(MIGRATION_PHP.encode('utf-8'))
        sftp.chmod(mig_script_remote, 0o600)

        mig_raw = deploy.run(
            client,
            'php -d display_errors=0 ' + shlex.quote(mig_script_remote) + ' ' + shlex.quote(backup),
            timeout=180
        )
        mig_result = json.loads(mig_raw.strip().splitlines()[-1])

        # 4. Atomically deploy all public PHP files (with `api/index.php` LAST) and verify SHA-256 checksums!
        for name in FILES_TO_DEPLOY:
            local_src = deploy.ROOT / 'backenddd' / name
            dest = deploy.PUBLIC + '/' + name
            deploy.mkdir(sftp, dest.rsplit('/', 1)[0], 0o755)
            deploy.upload_atomic(sftp, local_src, dest, 0o644)
            expected = hashlib.sha256(local_src.read_bytes()).hexdigest()
            actual = hashlib.sha256(sftp.open(dest, 'rb').read()).hexdigest()
            if actual != expected:
                raise RuntimeError(f'SHA-256 checksum mismatch for {name}')
            deploy.run(client, 'php -l ' + shlex.quote(dest))

        # 5. Clear stale catalog/account JSON caches in /home/chinh/private/foodhub/cache & run cron dispatcher smoke test
        post_php = r"""<?php
        require '/home/chinh/www/food-delivery-api/runtime.php';
        foodhubInvalidateJsonCache('catalog-stores.json', 'catalog-dishes.json', 'catalog-categories', 'catalog-vouchers.json');
        require '/home/chinh/www/food-delivery-api/database/connection.php';
        require '/home/chinh/www/food-delivery-api/tools/dispatch-scheduled-orders.php';
        $c = require '/home/chinh/private/foodhub/config.local.php';
        date_default_timezone_set((string)($c['timezone'] ?? 'Asia/Ho_Chi_Minh'));
        $pdo = foodhubConnectDatabase($c['mysql'], true);
        $cron = ScheduledOrderDispatcher::runOnce($pdo, $c);
        echo json_encode(['cache_cleared' => true, 'cron_smoke' => $cron], JSON_UNESCAPED_UNICODE);
        """
        post_res = json.loads(deploy.run(client, 'php -d display_errors=0 -r ' + shlex.quote(post_php.removeprefix('<?php'))))

        print(json.dumps({
            'ok': True,
            'backup_directory': backup,
            'backed_up_existing_files': backed_up_files,
            'deployed_files_count': len(FILES_TO_DEPLOY),
            'checksums_verified': True,
            'php_lint_verified': True,
            'tidb_migration': mig_result,
            'post_deploy': post_res,
        }, indent=2, ensure_ascii=False))
    finally:
        client.close()


if __name__ == '__main__':
    main()

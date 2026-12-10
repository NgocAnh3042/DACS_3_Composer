-- FoodHub Migration: Complaints, Scheduled Dispatch, Store Hours/Staff, Shipper Ledger/OTP, and Reviews
-- Version: 2026-11-28 (Part 2 — Stages 4, 5, 6, 7)
-- Target: MySQL 8.0 / MariaDB 10.4 / TiDB Cloud (food_delivery_app)
-- Run deliberately during deployment; never auto-executed inside normal HTTP requests.

-- 1. Stage 4: Structured Order Complaints & Audit History
CREATE TABLE IF NOT EXISTS complaints (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(40) NOT NULL,
    order_id BIGINT UNSIGNED NOT NULL,
    customer_id BIGINT UNSIGNED NOT NULL,
    store_id BIGINT UNSIGNED NOT NULL,
    assigned_admin_id BIGINT UNSIGNED NULL,
    conversation_id BIGINT UNSIGNED NULL,
    idempotency_key VARCHAR(120) NULL,
    category ENUM(
        'missing_item',
        'wrong_item',
        'food_quality',
        'late_delivery',
        'driver_behavior',
        'payment_issue',
        'other'
    ) NOT NULL DEFAULT 'other',
    title VARCHAR(180) NOT NULL,
    description TEXT NOT NULL,
    images_json TEXT NULL,
    status ENUM('open', 'in_review', 'responded', 'resolved', 'closed', 'reopened') NOT NULL DEFAULT 'open',
    resolution_type ENUM('explanation', 'voucher_compensation', 'refund_requested', 'rejected', 'other') NULL,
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS complaint_logs (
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Stage 5: Scheduled Order Dispatch Markers & Store Break/Temporary Closure Support
ALTER TABLE orders ADD COLUMN prep_reminded_at DATETIME NULL DEFAULT NULL AFTER scheduled_for;
ALTER TABLE orders ADD COLUMN dispatch_opened_at DATETIME NULL DEFAULT NULL AFTER prep_reminded_at;

ALTER TABLE store_opening_hours ADD COLUMN is_closed BOOLEAN NOT NULL DEFAULT FALSE AFTER weekday;
ALTER TABLE store_opening_hours ADD COLUMN break_start TIME NULL DEFAULT NULL AFTER close_time;
ALTER TABLE store_opening_hours ADD COLUMN break_end TIME NULL DEFAULT NULL AFTER break_start;

ALTER TABLE stores ADD COLUMN closed_until DATETIME NULL DEFAULT NULL AFTER is_open;
ALTER TABLE stores ADD COLUMN closure_reason VARCHAR(255) NULL DEFAULT NULL AFTER closed_until;

-- 3. Stage 6: Delivery OTP, Route Estimates, Shipper Ledger & Settlement Periods
ALTER TABLE deliveries ADD COLUMN estimated_distance_km DECIMAL(8,2) NULL DEFAULT NULL AFTER driver_earning;
ALTER TABLE deliveries ADD COLUMN route_distance_km DECIMAL(8,2) NULL DEFAULT NULL AFTER estimated_distance_km;
ALTER TABLE deliveries ADD COLUMN estimated_minutes SMALLINT UNSIGNED NULL DEFAULT NULL AFTER route_distance_km;
ALTER TABLE deliveries ADD COLUMN otp_hash VARCHAR(128) NULL DEFAULT NULL AFTER delivered_at;
ALTER TABLE deliveries ADD COLUMN otp_expires_at DATETIME NULL DEFAULT NULL AFTER otp_hash;
ALTER TABLE deliveries ADD COLUMN otp_attempts SMALLINT UNSIGNED NOT NULL DEFAULT 0 AFTER otp_expires_at;
ALTER TABLE deliveries ADD COLUMN otp_verified_at DATETIME NULL DEFAULT NULL AFTER otp_attempts;
ALTER TABLE deliveries ADD COLUMN otp_override_reason VARCHAR(255) NULL DEFAULT NULL AFTER otp_verified_at;

CREATE TABLE IF NOT EXISTS settlement_periods (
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
    status ENUM('open', 'pending_settlement', 'settled') NOT NULL DEFAULT 'open',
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS driver_ledger_entries (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    driver_id BIGINT UNSIGNED NOT NULL,
    order_id BIGINT UNSIGNED NULL,
    settlement_period_id BIGINT UNSIGNED NULL,
    entry_type ENUM('delivery_earning', 'cod_collected', 'cod_remittance', 'platform_payout', 'adjustment') NOT NULL,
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 4. Stage 7: Authentic Order/Store/Driver Reviews with Seller Reply & Admin Moderation
CREATE TABLE IF NOT EXISTS reviews (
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
    moderation_status ENUM('visible', 'hidden') NOT NULL DEFAULT 'visible',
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
    CONSTRAINT fk_reviews_moderator FOREIGN KEY (moderated_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT ck_review_store_stars CHECK (store_rating BETWEEN 1 AND 5),
    CONSTRAINT ck_review_driver_stars CHECK (driver_rating IS NULL OR (driver_rating BETWEEN 1 AND 5))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

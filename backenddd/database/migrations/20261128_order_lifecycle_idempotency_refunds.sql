-- FoodHub Migration: Order Lifecycle, Regular Order Idempotency, Voucher Restoration & Refund Requests
-- Version: 2026-11-28
-- Target: MySQL 8.0 / MariaDB 10.4 / TiDB Cloud (food_delivery_app)
-- Run deliberately during deployment; never auto-executed inside normal HTTP requests.

CREATE TABLE IF NOT EXISTS order_idempotency (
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE orders ADD COLUMN scheduled_for DATETIME NULL DEFAULT NULL AFTER payment_status;
ALTER TABLE orders ADD INDEX ix_orders_scheduled (status, scheduled_for);

ALTER TABLE order_vouchers ADD COLUMN voucher_state ENUM('applied', 'restored') NOT NULL DEFAULT 'applied';
ALTER TABLE order_vouchers ADD COLUMN restored_at DATETIME NULL DEFAULT NULL;

CREATE TABLE IF NOT EXISTS refund_requests (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT UNSIGNED NOT NULL,
    payment_id BIGINT UNSIGNED NULL,
    customer_id BIGINT UNSIGNED NOT NULL,
    requested_by_user_id BIGINT UNSIGNED NULL,
    amount DECIMAL(12,2) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    trigger_source ENUM(
        'customer_cancel',
        'seller_cancel',
        'admin_cancel',
        'late_webhook_after_cancel',
        'manual_admin',
        'customer_request'
    ) NOT NULL DEFAULT 'manual_admin',
    status ENUM('pending_review', 'approved', 'refunded', 'rejected') NOT NULL DEFAULT 'pending_review',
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS refund_request_logs (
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

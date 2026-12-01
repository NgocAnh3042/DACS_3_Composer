-- FoodHub Additive Migration — 2026-12-01 (Phase 1: Proof of Delivery)
-- Safe for TiDB Cloud (MySQL-compatible) & MariaDB 10.4+.
-- Adds proof-of-delivery photo columns on `deliveries`.
-- Note: `platform_categories` and `vouchers.store_id` / `vouchers.funding_source` already exist in schema.sql.

ALTER TABLE deliveries
    ADD COLUMN IF NOT EXISTS proof_image_url VARCHAR(1024) NULL AFTER otp_override_reason,
    ADD COLUMN IF NOT EXISTS proof_uploaded_at DATETIME NULL AFTER proof_image_url;

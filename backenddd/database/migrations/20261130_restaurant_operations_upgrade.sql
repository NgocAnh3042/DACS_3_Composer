-- FoodHub Restaurant Operations & RBAC Upgrade Migration (2026-11-30)
-- Additive-only, TiDB Cloud & MySQL 8 / MariaDB compatible.
-- Adds:
--   1. Order preparation time & merchant-shipper handover verification columns (distinct from customer delivery_otps!)
--   2. Dish temporary pause (`paused_until`), soft-hide (`is_hidden`), and ordering (`sort_order`)
--   3. Granular store_staff capability overrides (`can_manage_orders`, `can_manage_menu`, `can_view_finance`, `can_manage_staff`)

ALTER TABLE orders
  ADD COLUMN prep_minutes SMALLINT UNSIGNED NULL AFTER scheduled_for,
  ADD COLUMN estimated_ready_at DATETIME NULL AFTER prep_minutes,
  ADD COLUMN handover_code VARCHAR(16) NULL AFTER ready_at,
  ADD COLUMN handover_bag_count TINYINT UNSIGNED NOT NULL DEFAULT 1 AFTER handover_code,
  ADD COLUMN handover_confirmed_at DATETIME NULL AFTER handover_bag_count,
  ADD COLUMN handover_confirmed_by_user_id BIGINT UNSIGNED NULL AFTER handover_confirmed_at,
  ADD COLUMN handover_checklist_json TEXT NULL AFTER handover_confirmed_by_user_id;

ALTER TABLE dishes
  ADD COLUMN paused_until DATETIME NULL AFTER is_available,
  ADD COLUMN is_hidden BOOLEAN NOT NULL DEFAULT FALSE AFTER paused_until,
  ADD COLUMN sort_order INT NOT NULL DEFAULT 0 AFTER is_hidden;

ALTER TABLE store_staff
  ADD COLUMN can_manage_orders BOOLEAN NULL AFTER staff_role,
  ADD COLUMN can_manage_menu BOOLEAN NULL AFTER can_manage_orders,
  ADD COLUMN can_view_finance BOOLEAN NULL AFTER can_manage_menu,
  ADD COLUMN can_manage_staff BOOLEAN NULL AFTER can_view_finance;

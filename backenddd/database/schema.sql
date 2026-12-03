-- FoodHub MVP schema for MySQL 8 / XAMPP.
-- Firebase Authentication is the identity provider; never store passwords here.
-- Live driver/order coordinates and presence remain in Firebase Realtime Database.
CREATE DATABASE IF NOT EXISTS food_delivery CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE food_delivery;

CREATE TABLE IF NOT EXISTS users (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  firebase_uid VARCHAR(128) NOT NULL,
  name VARCHAR(160) NOT NULL DEFAULT '',
  email VARCHAR(254) NULL,
  phone VARCHAR(32) NULL,
  address_line VARCHAR(500) NULL,
  role ENUM('customer','seller','driver','admin') NOT NULL DEFAULT 'customer',
  avatar_url VARCHAR(1024) NULL,
  status ENUM('active','suspended','pending') NOT NULL DEFAULT 'active',
  last_login_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_at DATETIME NULL,
  PRIMARY KEY (id), UNIQUE KEY uq_users_firebase_uid (firebase_uid),
  UNIQUE KEY uq_users_email (email), KEY ix_users_role_status (role,status)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS user_addresses (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, user_id BIGINT UNSIGNED NOT NULL,
  label VARCHAR(60) NOT NULL DEFAULT 'Nhà riêng', receiver_name VARCHAR(160) NOT NULL,
  receiver_phone VARCHAR(32) NOT NULL, address_line VARCHAR(500) NOT NULL,
  ward VARCHAR(120) NULL, district VARCHAR(120) NULL, city VARCHAR(120) NULL,
  latitude DECIMAL(10,7) NULL, longitude DECIMAL(10,7) NULL, is_default BOOLEAN NOT NULL DEFAULT FALSE,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_addresses_user(user_id),
  CONSTRAINT fk_addresses_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS merchants (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, owner_user_id BIGINT UNSIGNED NOT NULL,
  brand_name VARCHAR(180) NOT NULL, hotline VARCHAR(32) NULL, description TEXT NULL,
  status ENUM('pending','active','suspended') NOT NULL DEFAULT 'active',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_merchants_owner(owner_user_id),
  CONSTRAINT fk_merchants_owner FOREIGN KEY(owner_user_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS stores (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, merchant_id BIGINT UNSIGNED NOT NULL,
  name VARCHAR(180) NOT NULL, description TEXT NULL, logo_url VARCHAR(1024) NULL,
  cover_url VARCHAR(1024) NULL, address_line VARCHAR(500) NULL, district VARCHAR(120) NULL,
  city VARCHAR(120) NULL, latitude DECIMAL(10,7) NULL, longitude DECIMAL(10,7) NULL,
  phone VARCHAR(32) NULL, email VARCHAR(254) NULL, is_open BOOLEAN NOT NULL DEFAULT TRUE,
  closed_until DATETIME NULL, closure_reason VARCHAR(255) NULL,
  status ENUM('active','paused','pending') NOT NULL DEFAULT 'active',
  rating_avg DECIMAL(3,2) NOT NULL DEFAULT 0, rating_count INT UNSIGNED NOT NULL DEFAULT 0,
  avg_prep_minutes SMALLINT UNSIGNED NULL, open_time TIME NULL, close_time TIME NULL,
  order_notify BOOLEAN NOT NULL DEFAULT TRUE, sound_notify BOOLEAN NOT NULL DEFAULT TRUE,
  push_notify BOOLEAN NOT NULL DEFAULT TRUE, email_notify BOOLEAN NOT NULL DEFAULT FALSE,
  promo_notify BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_at DATETIME NULL,
  PRIMARY KEY(id), KEY ix_stores_merchant(merchant_id), KEY ix_stores_discovery(status,is_open,city),
  CONSTRAINT fk_stores_merchant FOREIGN KEY(merchant_id) REFERENCES merchants(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS store_staff (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL, staff_role ENUM('owner','manager','staff') NOT NULL DEFAULT 'manager',
  can_manage_orders BOOLEAN NULL, can_manage_menu BOOLEAN NULL, can_view_finance BOOLEAN NULL, can_manage_staff BOOLEAN NULL,
  is_active BOOLEAN NOT NULL DEFAULT TRUE, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_store_staff(store_id,user_id),
  CONSTRAINT fk_staff_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE,
  CONSTRAINT fk_staff_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS store_opening_hours (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  weekday TINYINT UNSIGNED NOT NULL, is_closed BOOLEAN NOT NULL DEFAULT FALSE,
  open_time TIME NOT NULL, close_time TIME NOT NULL,
  break_start TIME NULL, break_end TIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_store_weekday(store_id,weekday),
  CONSTRAINT fk_hours_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS favorites (
  user_id BIGINT UNSIGNED NOT NULL, store_id BIGINT UNSIGNED NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY(user_id,store_id),
  CONSTRAINT fk_favorites_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT fk_favorites_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS platform_categories (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, name VARCHAR(100) NOT NULL, slug VARCHAR(120) NOT NULL,
  icon_url VARCHAR(1024) NULL, sort_order INT NOT NULL DEFAULT 0, is_active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_platform_category_slug(slug), KEY ix_platform_categories_active(is_active,sort_order)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS menu_categories (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  name VARCHAR(120) NOT NULL, sort_order INT NOT NULL DEFAULT 0, is_active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_menu_categories_store(store_id,is_active,sort_order),
  CONSTRAINT fk_menu_categories_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS dishes (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  menu_category_id BIGINT UNSIGNED NULL, platform_category_id BIGINT UNSIGNED NULL,
  name VARCHAR(180) NOT NULL, description TEXT NULL, image_url VARCHAR(1024) NULL,
  cloudinary_public_id VARCHAR(255) NULL, price DECIMAL(12,2) NOT NULL,
  original_price DECIMAL(12,2) NULL, is_available BOOLEAN NOT NULL DEFAULT TRUE,
  paused_until DATETIME NULL, is_hidden BOOLEAN NOT NULL DEFAULT FALSE, sort_order INT NOT NULL DEFAULT 0,
  stock_quantity INT UNSIGNED NULL, prep_minutes SMALLINT UNSIGNED NULL,
  rating_avg DECIMAL(3,2) NOT NULL DEFAULT 0, rating_count INT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_at DATETIME NULL, PRIMARY KEY(id), KEY ix_dishes_store_available(store_id,is_available),
  KEY ix_dishes_category(platform_category_id,is_available), KEY ix_dishes_menu(menu_category_id,is_available),
  CONSTRAINT fk_dishes_store FOREIGN KEY(store_id) REFERENCES stores(id),
  CONSTRAINT fk_dishes_menu_category FOREIGN KEY(menu_category_id) REFERENCES menu_categories(id) ON DELETE SET NULL,
  CONSTRAINT fk_dishes_platform_category FOREIGN KEY(platform_category_id) REFERENCES platform_categories(id) ON DELETE SET NULL,
  CONSTRAINT ck_dishes_price CHECK(price >= 0), CONSTRAINT ck_dishes_original_price CHECK(original_price IS NULL OR original_price >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS option_groups (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  name VARCHAR(120) NOT NULL, min_select SMALLINT UNSIGNED NOT NULL DEFAULT 0, max_select SMALLINT UNSIGNED NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_option_groups_store(store_id), CONSTRAINT fk_option_groups_store FOREIGN KEY(store_id) REFERENCES stores(id),
  CONSTRAINT ck_option_group_select CHECK(min_select <= max_select)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS options (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, option_group_id BIGINT UNSIGNED NOT NULL,
  name VARCHAR(120) NOT NULL, extra_price DECIMAL(12,2) NOT NULL DEFAULT 0, is_available BOOLEAN NOT NULL DEFAULT TRUE,
  sort_order INT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_options_group(option_group_id,is_available,sort_order),
  CONSTRAINT fk_options_group FOREIGN KEY(option_group_id) REFERENCES option_groups(id) ON DELETE CASCADE,
  CONSTRAINT ck_option_extra_price CHECK(extra_price >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS dish_option_groups (
  dish_id BIGINT UNSIGNED NOT NULL, option_group_id BIGINT UNSIGNED NOT NULL, sort_order INT NOT NULL DEFAULT 0,
  PRIMARY KEY(dish_id,option_group_id),
  CONSTRAINT fk_dog_dish FOREIGN KEY(dish_id) REFERENCES dishes(id) ON DELETE CASCADE,
  CONSTRAINT fk_dog_group FOREIGN KEY(option_group_id) REFERENCES option_groups(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS vouchers (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NULL,
  funding_source ENUM('platform','merchant') NULL DEFAULT NULL,
  code VARCHAR(64) NOT NULL, title VARCHAR(180) NOT NULL, description TEXT NULL, image_url VARCHAR(1500) NULL,
  discount_type ENUM('percentage','fixed','free_shipping') NOT NULL,
  discount_value DECIMAL(12,2) NOT NULL, max_discount DECIMAL(12,2) NULL,
  min_order_amount DECIMAL(12,2) NOT NULL DEFAULT 0, usage_limit INT UNSIGNED NULL,
  used_count INT UNSIGNED NOT NULL DEFAULT 0, starts_at DATETIME NULL, ends_at DATETIME NULL,
  is_active BOOLEAN NOT NULL DEFAULT TRUE, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_voucher_code(code), KEY ix_vouchers_active(is_active,starts_at,ends_at),
  CONSTRAINT fk_vouchers_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS carts (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, user_id BIGINT UNSIGNED NOT NULL,
  store_id BIGINT UNSIGNED NOT NULL, address_id BIGINT UNSIGNED NULL, voucher_id BIGINT UNSIGNED NULL,
  payment_method ENUM('cash','payos') NOT NULL DEFAULT 'cash',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_cart_user_store(user_id,store_id), KEY ix_carts_store(store_id),
  CONSTRAINT fk_carts_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT fk_carts_store FOREIGN KEY(store_id) REFERENCES stores(id),
  CONSTRAINT fk_carts_address FOREIGN KEY(address_id) REFERENCES user_addresses(id) ON DELETE SET NULL,
  CONSTRAINT fk_carts_voucher FOREIGN KEY(voucher_id) REFERENCES vouchers(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS cart_items (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, cart_id BIGINT UNSIGNED NOT NULL,
  dish_id BIGINT UNSIGNED NOT NULL, quantity SMALLINT UNSIGNED NOT NULL,
  note VARCHAR(500) NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_cart_items_cart(cart_id),
  CONSTRAINT fk_cart_items_cart FOREIGN KEY(cart_id) REFERENCES carts(id) ON DELETE CASCADE,
  CONSTRAINT fk_cart_items_dish FOREIGN KEY(dish_id) REFERENCES dishes(id),
  CONSTRAINT ck_cart_quantity CHECK(quantity > 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS cart_item_options (
  cart_item_id BIGINT UNSIGNED NOT NULL, option_id BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY(cart_item_id,option_id),
  CONSTRAINT fk_cio_item FOREIGN KEY(cart_item_id) REFERENCES cart_items(id) ON DELETE CASCADE,
  CONSTRAINT fk_cio_option FOREIGN KEY(option_id) REFERENCES options(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS orders (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, code VARCHAR(40) NOT NULL,
  customer_id BIGINT UNSIGNED NOT NULL, store_id BIGINT UNSIGNED NOT NULL,
  status ENUM('pending_payment','pending','processing','accepted','shipping','completed','cancelled') NOT NULL DEFAULT 'pending',
  receiver_name VARCHAR(160) NOT NULL, receiver_phone VARCHAR(32) NOT NULL, delivery_address VARCHAR(600) NOT NULL,
  delivery_lat DECIMAL(10,7) NULL, delivery_lng DECIMAL(10,7) NULL, customer_note VARCHAR(1000) NULL,
  subtotal DECIMAL(12,2) NOT NULL, delivery_fee DECIMAL(12,2) NOT NULL DEFAULT 0, service_fee DECIMAL(12,2) NOT NULL DEFAULT 0,
  discount_amount DECIMAL(12,2) NOT NULL DEFAULT 0, total_amount DECIMAL(12,2) NOT NULL,
  payment_method ENUM('cash','payos') NOT NULL, payment_status ENUM('pending','paid','failed','refunded') NOT NULL DEFAULT 'pending',
  scheduled_for DATETIME NULL, prep_minutes SMALLINT UNSIGNED NULL, estimated_ready_at DATETIME NULL,
  prep_reminded_at DATETIME NULL, dispatch_opened_at DATETIME NULL,
  placed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, accepted_at DATETIME NULL, ready_at DATETIME NULL,
  handover_code VARCHAR(16) NULL, handover_bag_count TINYINT UNSIGNED NOT NULL DEFAULT 1,
  handover_confirmed_at DATETIME NULL, handover_confirmed_by_user_id BIGINT UNSIGNED NULL,
  handover_checklist_json TEXT NULL,
  picked_up_at DATETIME NULL, delivered_at DATETIME NULL, cancelled_at DATETIME NULL, cancel_reason VARCHAR(500) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_order_code(code), KEY ix_orders_customer_placed(customer_id,placed_at),
  KEY ix_orders_store_status(store_id,status,placed_at), KEY ix_orders_status(status,placed_at), KEY ix_orders_scheduled(status,scheduled_for),
  CONSTRAINT fk_orders_customer FOREIGN KEY(customer_id) REFERENCES users(id),
  CONSTRAINT fk_orders_store FOREIGN KEY(store_id) REFERENCES stores(id),
  CONSTRAINT ck_order_amounts CHECK(subtotal >= 0 AND delivery_fee >= 0 AND discount_amount >= 0 AND total_amount >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS order_items (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL,
  dish_id BIGINT UNSIGNED NULL, dish_name VARCHAR(180) NOT NULL, unit_price DECIMAL(12,2) NOT NULL,
  quantity SMALLINT UNSIGNED NOT NULL, line_total DECIMAL(12,2) NOT NULL, note VARCHAR(500) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY(id), KEY ix_order_items_order(order_id),
  CONSTRAINT fk_order_items_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_order_items_dish FOREIGN KEY(dish_id) REFERENCES dishes(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS order_item_options (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_item_id BIGINT UNSIGNED NOT NULL,
  option_id BIGINT UNSIGNED NULL, option_name VARCHAR(120) NOT NULL, extra_price DECIMAL(12,2) NOT NULL DEFAULT 0,
  PRIMARY KEY(id), KEY ix_order_item_options_item(order_item_id),
  CONSTRAINT fk_oio_item FOREIGN KEY(order_item_id) REFERENCES order_items(id) ON DELETE CASCADE,
  CONSTRAINT fk_oio_option FOREIGN KEY(option_id) REFERENCES options(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS order_status_logs (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL,
  status VARCHAR(32) NOT NULL, note VARCHAR(500) NULL, actor_user_id BIGINT UNSIGNED NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY(id), KEY ix_order_logs(order_id,created_at),
  CONSTRAINT fk_order_logs_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_order_logs_actor FOREIGN KEY(actor_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS order_vouchers (
  order_id BIGINT UNSIGNED NOT NULL, voucher_id BIGINT UNSIGNED NOT NULL,
  discount_amount DECIMAL(12,2) NOT NULL,
  voucher_state ENUM('applied','restored') NOT NULL DEFAULT 'applied',
  restored_at DATETIME NULL,
  PRIMARY KEY(order_id,voucher_id),
  CONSTRAINT fk_order_vouchers_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_order_vouchers_voucher FOREIGN KEY(voucher_id) REFERENCES vouchers(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS payments (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL,
  provider ENUM('payos','cash') NOT NULL, method VARCHAR(40) NOT NULL,
  payos_order_code BIGINT UNSIGNED NULL, payment_link_id VARCHAR(120) NULL,
  gateway_txn_id VARCHAR(160) NULL, amount DECIMAL(12,2) NOT NULL,
  status ENUM('pending','processing','paid','failed','cancelled','refunded') NOT NULL DEFAULT 'pending',
  checkout_url VARCHAR(1500) NULL, paid_at DATETIME NULL, failed_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_payment_payos_code(payos_order_code), KEY ix_payments_order(order_id,created_at),
  CONSTRAINT fk_payments_order FOREIGN KEY(order_id) REFERENCES orders(id), CONSTRAINT ck_payment_amount CHECK(amount >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS payment_webhook_events (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, payment_id BIGINT UNSIGNED NULL,
  provider_event_id VARCHAR(180) NULL, payload_hash CHAR(64) NOT NULL, event_type VARCHAR(100) NOT NULL,
  received_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, processed_at DATETIME NULL,
  process_status ENUM('received','processed','ignored','failed') NOT NULL DEFAULT 'received',
  PRIMARY KEY(id), UNIQUE KEY uq_webhook_event(provider_event_id), KEY ix_webhook_payment(payment_id),
  CONSTRAINT fk_webhook_payment FOREIGN KEY(payment_id) REFERENCES payments(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS drivers (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, user_id BIGINT UNSIGNED NOT NULL,
  vehicle_type VARCHAR(60) NULL, vehicle_model VARCHAR(120) NULL, license_plate VARCHAR(32) NULL,
  work_status ENUM('offline','available','busy') NOT NULL DEFAULT 'offline',
  rating_avg DECIMAL(3,2) NOT NULL DEFAULT 0, completed_trips INT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_driver_user(user_id), KEY ix_driver_work_status(work_status),
  CONSTRAINT fk_driver_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS deliveries (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL, driver_id BIGINT UNSIGNED NULL,
  status ENUM('unassigned','assigned','accepted','picked_up','delivered','cancelled') NOT NULL DEFAULT 'unassigned',
  delivery_fee DECIMAL(12,2) NOT NULL DEFAULT 0, driver_earning DECIMAL(12,2) NOT NULL DEFAULT 0,
  estimated_distance_km DECIMAL(8,2) NULL, route_distance_km DECIMAL(8,2) NULL, estimated_minutes SMALLINT UNSIGNED NULL,
  assigned_at DATETIME NULL, accepted_at DATETIME NULL, picked_up_at DATETIME NULL, delivered_at DATETIME NULL,
  otp_hash VARCHAR(128) NULL, otp_expires_at DATETIME NULL, otp_attempts SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  otp_verified_at DATETIME NULL, otp_override_reason VARCHAR(255) NULL,
  proof_image_url VARCHAR(1024) NULL, proof_uploaded_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_delivery_order(order_id), KEY ix_deliveries_driver_status(driver_id,status),
  CONSTRAINT fk_delivery_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_delivery_driver FOREIGN KEY(driver_id) REFERENCES drivers(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS conversations (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NULL,
  type ENUM('customer_store','customer_driver','support') NOT NULL DEFAULT 'customer_store',
  created_by BIGINT UNSIGNED NOT NULL, status ENUM('open','closed') NOT NULL DEFAULT 'open',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_conversations_order(order_id),
  CONSTRAINT fk_conversations_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE SET NULL,
  CONSTRAINT fk_conversations_creator FOREIGN KEY(created_by) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS conversation_participants (
  conversation_id BIGINT UNSIGNED NOT NULL, user_id BIGINT UNSIGNED NOT NULL,
  joined_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, last_read_at DATETIME NULL,
  PRIMARY KEY(conversation_id,user_id), KEY ix_participants_user(user_id),
  CONSTRAINT fk_participant_conversation FOREIGN KEY(conversation_id) REFERENCES conversations(id) ON DELETE CASCADE,
  CONSTRAINT fk_participant_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS messages (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, conversation_id BIGINT UNSIGNED NOT NULL,
  sender_user_id BIGINT UNSIGNED NOT NULL, message_type ENUM('text','image') NOT NULL DEFAULT 'text',
  content TEXT NULL, image_url VARCHAR(1500) NULL, is_seen BOOLEAN NOT NULL DEFAULT FALSE,
  is_delivered BOOLEAN NOT NULL DEFAULT FALSE, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, deleted_at DATETIME NULL,
  PRIMARY KEY(id), KEY ix_messages_conversation_time(conversation_id,created_at),
  CONSTRAINT fk_messages_conversation FOREIGN KEY(conversation_id) REFERENCES conversations(id) ON DELETE CASCADE,
  CONSTRAINT fk_messages_sender FOREIGN KEY(sender_user_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS notifications (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, user_id BIGINT UNSIGNED NOT NULL,
  type VARCHAR(60) NOT NULL, title VARCHAR(180) NOT NULL, body VARCHAR(1000) NOT NULL,
  related_order_id BIGINT UNSIGNED NULL, is_read BOOLEAN NOT NULL DEFAULT FALSE,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, read_at DATETIME NULL,
  PRIMARY KEY(id), KEY ix_notifications_user(user_id,is_read,created_at),
  CONSTRAINT fk_notifications_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT fk_notifications_order FOREIGN KEY(related_order_id) REFERENCES orders(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS user_device_tokens (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, user_id BIGINT UNSIGNED NOT NULL,
  fcm_token VARCHAR(512) NOT NULL, platform ENUM('android','ios','web') NOT NULL DEFAULT 'android',
  last_seen_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_fcm_token(fcm_token), KEY ix_device_tokens_user(user_id),
  CONSTRAINT fk_device_token_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS activity_logs (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, actor_user_id BIGINT UNSIGNED NULL,
  store_id BIGINT UNSIGNED NULL, type VARCHAR(60) NOT NULL, title VARCHAR(180) NOT NULL,
  description VARCHAR(1000) NULL, details TEXT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_activity_store(store_id,created_at), KEY ix_activity_actor(actor_user_id,created_at),
  CONSTRAINT fk_activity_actor FOREIGN KEY(actor_user_id) REFERENCES users(id) ON DELETE SET NULL,
  CONSTRAINT fk_activity_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE SET NULL
) ENGINE=InnoDB;

-- Deliberately omitted for the current app: wallets, KYC documents, regions/hubs,
-- ads, loyalty, and dining tables.

CREATE TABLE IF NOT EXISTS order_idempotency (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, user_id BIGINT UNSIGNED NOT NULL,
  idempotency_key VARCHAR(120) NOT NULL, payload_hash CHAR(64) NOT NULL,
  order_id BIGINT UNSIGNED NULL, status ENUM('processing','completed','failed') NOT NULL DEFAULT 'processing',
  response_json MEDIUMTEXT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_order_idem_user_key(user_id,idempotency_key), KEY ix_order_idem_order(order_id),
  CONSTRAINT fk_order_idem_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT fk_order_idem_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS refund_requests (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL,
  payment_id BIGINT UNSIGNED NULL, customer_id BIGINT UNSIGNED NOT NULL, requested_by_user_id BIGINT UNSIGNED NULL,
  amount DECIMAL(12,2) NOT NULL, refund_scope ENUM('full','partial') NOT NULL DEFAULT 'full',
  merchant_borne_vnd BIGINT NOT NULL DEFAULT 0, platform_borne_vnd BIGINT NOT NULL DEFAULT 0,
  driver_borne_vnd BIGINT NOT NULL DEFAULT 0, commission_reversed_vnd BIGINT NOT NULL DEFAULT 0,
  service_fee_reversed_vnd BIGINT NOT NULL DEFAULT 0, reason VARCHAR(500) NOT NULL,
  trigger_source ENUM('customer_cancel','seller_cancel','admin_cancel','late_webhook_after_cancel','manual_admin','customer_request') NOT NULL DEFAULT 'manual_admin',
  status ENUM('pending_review','approved','refunded','rejected') NOT NULL DEFAULT 'pending_review',
  refund_reference VARCHAR(180) NULL, resolution_note VARCHAR(500) NULL,
  processed_by_user_id BIGINT UNSIGNED NULL, processed_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_refund_order_payment(order_id,payment_id), KEY ix_refund_status_created(status,created_at),
  CONSTRAINT fk_refund_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_refund_payment FOREIGN KEY(payment_id) REFERENCES payments(id) ON DELETE SET NULL,
  CONSTRAINT fk_refund_customer FOREIGN KEY(customer_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS refund_request_logs (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, refund_request_id BIGINT UNSIGNED NOT NULL,
  actor_user_id BIGINT UNSIGNED NULL, from_status VARCHAR(32) NULL, to_status VARCHAR(32) NOT NULL,
  note VARCHAR(500) NULL, reference_code VARCHAR(180) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_refund_logs_req(refund_request_id,created_at),
  CONSTRAINT fk_refund_log_req FOREIGN KEY(refund_request_id) REFERENCES refund_requests(id) ON DELETE CASCADE,
  CONSTRAINT fk_refund_log_actor FOREIGN KEY(actor_user_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS complaints (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, code VARCHAR(40) NOT NULL,
  order_id BIGINT UNSIGNED NOT NULL, customer_id BIGINT UNSIGNED NOT NULL, store_id BIGINT UNSIGNED NOT NULL,
  assigned_admin_id BIGINT UNSIGNED NULL, conversation_id BIGINT UNSIGNED NULL, idempotency_key VARCHAR(120) NULL,
  category ENUM('missing_item','wrong_item','food_quality','late_delivery','driver_behavior','payment_issue','other') NOT NULL DEFAULT 'other',
  title VARCHAR(180) NOT NULL, description TEXT NOT NULL, images_json TEXT NULL,
  status ENUM('open','in_review','responded','resolved','closed','reopened') NOT NULL DEFAULT 'open',
  resolution_type ENUM('explanation','voucher_compensation','refund_requested','rejected','other') NULL,
  resolution_note VARCHAR(600) NULL, resolved_at DATETIME NULL, closed_at DATETIME NULL,
  reopened_count SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_complaint_code(code), UNIQUE KEY uq_complaint_customer_idem(customer_id,idempotency_key),
  KEY ix_complaints_status_created(status,created_at), KEY ix_complaints_customer(customer_id,created_at), KEY ix_complaints_order(order_id),
  CONSTRAINT fk_complaints_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_complaints_customer FOREIGN KEY(customer_id) REFERENCES users(id),
  CONSTRAINT fk_complaints_store FOREIGN KEY(store_id) REFERENCES stores(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS complaint_logs (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, complaint_id BIGINT UNSIGNED NOT NULL,
  actor_user_id BIGINT UNSIGNED NULL, actor_role VARCHAR(32) NOT NULL DEFAULT 'system',
  action VARCHAR(40) NOT NULL, from_status VARCHAR(32) NULL, to_status VARCHAR(32) NOT NULL,
  message TEXT NULL, attachments_json TEXT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_complaint_logs_cid(complaint_id,created_at),
  CONSTRAINT fk_complaint_logs_cid FOREIGN KEY(complaint_id) REFERENCES complaints(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS settlement_periods (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, driver_id BIGINT UNSIGNED NOT NULL,
  period_code VARCHAR(40) NOT NULL, period_start DATETIME NOT NULL, period_end DATETIME NOT NULL,
  gross_shipping_fee DECIMAL(12,2) NOT NULL DEFAULT 0, driver_earning DECIMAL(12,2) NOT NULL DEFAULT 0,
  cod_collected DECIMAL(12,2) NOT NULL DEFAULT 0, cod_remitted DECIMAL(12,2) NOT NULL DEFAULT 0,
  platform_payable DECIMAL(12,2) NOT NULL DEFAULT 0, driver_payable DECIMAL(12,2) NOT NULL DEFAULT 0,
  adjustment_amount DECIMAL(12,2) NOT NULL DEFAULT 0,
  status ENUM('open','pending_settlement','settled') NOT NULL DEFAULT 'open',
  settled_by_user_id BIGINT UNSIGNED NULL, settlement_reference VARCHAR(180) NULL, note VARCHAR(500) NULL, settled_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_settlement_driver_period(driver_id,period_code),
  CONSTRAINT fk_settlement_driver FOREIGN KEY(driver_id) REFERENCES drivers(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS driver_ledger_entries (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, driver_id BIGINT UNSIGNED NOT NULL,
  order_id BIGINT UNSIGNED NULL, settlement_period_id BIGINT UNSIGNED NULL,
  idempotency_key VARCHAR(120) NULL, payload_hash CHAR(64) NULL, reversal_of_entry_id BIGINT UNSIGNED NULL,
  entry_type ENUM('delivery_earning','cod_collected','cod_remittance','platform_payout','adjustment','reversal') NOT NULL,
  shipping_fee_paid_by_customer DECIMAL(12,2) NOT NULL DEFAULT 0, driver_earning_amount DECIMAL(12,2) NOT NULL DEFAULT 0,
  cod_collected_amount DECIMAL(12,2) NOT NULL DEFAULT 0, driver_payable_delta DECIMAL(12,2) NOT NULL DEFAULT 0,
  platform_payable_delta DECIMAL(12,2) NOT NULL DEFAULT 0, description VARCHAR(500) NOT NULL,
  reference_code VARCHAR(160) NULL, created_by_user_id BIGINT UNSIGNED NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_ledger_order_entry(order_id,entry_type),
  UNIQUE KEY uq_driver_ledger_idem(idempotency_key), UNIQUE KEY uq_driver_ledger_reversal(reversal_of_entry_id),
  KEY ix_ledger_driver_created(driver_id,created_at),
  CONSTRAINT fk_ledger_driver FOREIGN KEY(driver_id) REFERENCES drivers(id) ON DELETE CASCADE,
  CONSTRAINT fk_ledger_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS reviews (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL,
  customer_id BIGINT UNSIGNED NOT NULL, store_id BIGINT UNSIGNED NOT NULL, driver_id BIGINT UNSIGNED NULL,
  store_rating TINYINT UNSIGNED NOT NULL, driver_rating TINYINT UNSIGNED NULL,
  comment TEXT NULL, driver_comment TEXT NULL, images_json TEXT NULL, seller_reply TEXT NULL, seller_replied_at DATETIME NULL,
  moderation_status ENUM('visible','hidden') NOT NULL DEFAULT 'visible', moderation_note VARCHAR(500) NULL,
  moderated_by_user_id BIGINT UNSIGNED NULL, moderated_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_review_order(order_id), KEY ix_reviews_store_visible(store_id,moderation_status,created_at),
  CONSTRAINT fk_reviews_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_reviews_customer FOREIGN KEY(customer_id) REFERENCES users(id),
  CONSTRAINT fk_reviews_store FOREIGN KEY(store_id) REFERENCES stores(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS dish_reviews (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL, order_item_id BIGINT UNSIGNED NULL,
  dish_id BIGINT UNSIGNED NOT NULL, store_id BIGINT UNSIGNED NOT NULL, customer_id BIGINT UNSIGNED NOT NULL,
  rating TINYINT UNSIGNED NOT NULL, comment TEXT NULL, images_json TEXT NULL,
  seller_reply TEXT NULL, seller_replied_at DATETIME NULL,
  moderation_status ENUM('visible','hidden') NOT NULL DEFAULT 'visible', moderation_note VARCHAR(500) NULL,
  moderated_by_user_id BIGINT UNSIGNED NULL, moderated_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_dish_review_order_dish(order_id,dish_id),
  KEY ix_dish_reviews_dish_vis(dish_id,moderation_status,created_at),
  KEY ix_dish_reviews_store_vis(store_id,moderation_status,created_at),
  CONSTRAINT fk_dish_rev_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
  CONSTRAINT fk_dish_rev_dish FOREIGN KEY(dish_id) REFERENCES dishes(id) ON DELETE CASCADE,
  CONSTRAINT fk_dish_rev_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE,
  CONSTRAINT fk_dish_rev_customer FOREIGN KEY(customer_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS fee_policy_versions (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, policy_code VARCHAR(64) NOT NULL, title VARCHAR(180) NOT NULL,
  commission_rate_bps INT UNSIGNED NOT NULL DEFAULT 0, customer_service_fee_vnd BIGINT NOT NULL DEFAULT 0,
  driver_payout_rate_bps INT UNSIGNED NOT NULL DEFAULT 8500,
  tax_mode ENUM('none','exclusive','inclusive') NOT NULL DEFAULT 'none', tax_rate_bps INT UNSIGNED NOT NULL DEFAULT 0,
  rounding_mode VARCHAR(24) NOT NULL DEFAULT 'HALF_UP_VND',
  status ENUM('draft','pending_approval','active','superseded','archived') NOT NULL DEFAULT 'pending_approval',
  effective_from DATETIME NOT NULL, effective_to DATETIME NULL, change_reason VARCHAR(500) NOT NULL,
  created_by_user_id BIGINT UNSIGNED NULL, approved_by_user_id BIGINT UNSIGNED NULL, approved_at DATETIME NULL,
  is_locked BOOLEAN NOT NULL DEFAULT FALSE,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_fee_policy_code(policy_code), KEY ix_fee_policy_active_window(status,effective_from,effective_to)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS store_commission_agreements (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL, agreement_code VARCHAR(64) NOT NULL,
  commission_rate_bps INT UNSIGNED NOT NULL, custom_service_fee_vnd BIGINT NULL DEFAULT NULL,
  status ENUM('draft','pending_confirmation','active','superseded','terminated') NOT NULL DEFAULT 'pending_confirmation',
  effective_from DATETIME NOT NULL, effective_to DATETIME NULL,
  merchant_confirmed_by_user_id BIGINT UNSIGNED NULL, merchant_confirmed_at DATETIME NULL,
  admin_approved_by_user_id BIGINT UNSIGNED NULL, admin_approved_at DATETIME NULL,
  reason VARCHAR(500) NOT NULL, is_locked BOOLEAN NOT NULL DEFAULT FALSE, created_by_user_id BIGINT UNSIGNED NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_store_comm_code(agreement_code), KEY ix_store_comm_lookup(store_id,status,effective_from,effective_to),
  CONSTRAINT fk_store_comm_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS order_financial_snapshots (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, order_id BIGINT UNSIGNED NOT NULL,
  store_id BIGINT UNSIGNED NOT NULL, customer_id BIGINT UNSIGNED NOT NULL,
  snapshot_source ENUM('checkout_regular','checkout_ai','legacy_unallocated') NOT NULL DEFAULT 'checkout_regular',
  fee_policy_id BIGINT UNSIGNED NULL, fee_policy_code VARCHAR(64) NOT NULL, store_agreement_id BIGINT UNSIGNED NULL,
  rounding_mode VARCHAR(24) NOT NULL DEFAULT 'HALF_UP_VND',
  items_gross_vnd BIGINT NOT NULL, merchant_funded_item_discount_vnd BIGINT NOT NULL DEFAULT 0,
  merchant_funded_shipping_discount_vnd BIGINT NOT NULL DEFAULT 0, platform_item_discount_vnd BIGINT NOT NULL DEFAULT 0,
  platform_shipping_discount_vnd BIGINT NOT NULL DEFAULT 0, platform_service_fee_discount_vnd BIGINT NOT NULL DEFAULT 0,
  platform_funded_discount_vnd BIGINT NOT NULL DEFAULT 0, voucher_id BIGINT UNSIGNED NULL, voucher_code VARCHAR(64) NULL,
  voucher_funding_source ENUM('none','platform','merchant') NOT NULL DEFAULT 'none',
  commission_base_vnd BIGINT NOT NULL, commission_rate_bps INT UNSIGNED NOT NULL,
  merchant_commission_vnd BIGINT NOT NULL, merchant_other_deduction_vnd BIGINT NOT NULL DEFAULT 0,
  merchant_payable_vnd BIGINT NOT NULL, shipping_fee_gross_vnd BIGINT NOT NULL,
  driver_payout_rate_bps INT UNSIGNED NOT NULL, driver_payable_vnd BIGINT NOT NULL,
  delivery_spread_vnd BIGINT NOT NULL, customer_service_fee_gross_vnd BIGINT NOT NULL DEFAULT 0,
  tax_mode ENUM('none','exclusive','inclusive') NOT NULL DEFAULT 'none', tax_rate_bps INT UNSIGNED NOT NULL DEFAULT 0,
  tax_amount_vnd BIGINT NOT NULL DEFAULT 0, customer_payable_vnd BIGINT NOT NULL,
  payment_method ENUM('cash','payos') NOT NULL, payment_cost_status ENUM('known','unknown') NOT NULL DEFAULT 'unknown',
  payment_processing_cost_vnd BIGINT NULL DEFAULT NULL, other_variable_cost_vnd BIGINT NOT NULL DEFAULT 0,
  provisional_contribution_margin_vnd BIGINT NOT NULL, final_contribution_margin_vnd BIGINT NULL DEFAULT NULL,
  balance_check_delta_vnd BIGINT NOT NULL DEFAULT 0,
  recognition_state ENUM('quoted_obligation','recognized_completed','voided_cancelled','partially_refunded','fully_refunded','legacy_unallocated') NOT NULL DEFAULT 'quoted_obligation',
  locked_at DATETIME NOT NULL, recognized_at DATETIME NULL, voided_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_fin_snap_order(order_id), KEY ix_fin_snap_recog(recognition_state,recognized_at),
  KEY ix_fin_snap_store_recog(store_id,recognition_state,recognized_at),
  CONSTRAINT fk_fin_snap_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS platform_financial_entries (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, event_key VARCHAR(140) NOT NULL,
  idempotency_key VARCHAR(120) NULL, payload_hash CHAR(64) NULL,
  order_id BIGINT UNSIGNED NULL, store_id BIGINT UNSIGNED NULL, driver_id BIGINT UNSIGNED NULL,
  refund_request_id BIGINT UNSIGNED NULL, reversal_of_entry_id BIGINT UNSIGNED NULL,
  entry_category ENUM('merchant_commission_rev','customer_service_fee_rev','delivery_spread_rev','fee_reversal','platform_promo_cost','payment_processing_cost','driver_incentive_cost','platform_refund_cost','other_variable_cost','cash_collected_online','cash_collected_cod_remit','cash_paid_merchant','cash_paid_driver','cash_paid_refund','manual_adjustment') NOT NULL,
  direction ENUM('credit','debit') NOT NULL, amount_vnd BIGINT NOT NULL,
  signed_revenue_vnd BIGINT NOT NULL DEFAULT 0, signed_cost_vnd BIGINT NOT NULL DEFAULT 0,
  signed_cash_in_vnd BIGINT NOT NULL DEFAULT 0, signed_cash_out_vnd BIGINT NOT NULL DEFAULT 0,
  effective_at DATETIME NOT NULL, reference_code VARCHAR(180) NULL, description VARCHAR(500) NOT NULL,
  created_by_user_id BIGINT UNSIGNED NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_plat_fin_event_key(event_key), UNIQUE KEY uq_plat_fin_idem(idempotency_key),
  UNIQUE KEY uq_plat_fin_reversal(reversal_of_entry_id), KEY ix_plat_fin_effective(effective_at,entry_category),
  KEY ix_plat_fin_order(order_id), KEY ix_plat_fin_store(store_id,effective_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS merchant_settlement_periods (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  period_code VARCHAR(40) NOT NULL, period_start DATETIME NOT NULL, period_end DATETIME NOT NULL,
  items_gross_vnd BIGINT NOT NULL DEFAULT 0, merchant_discount_vnd BIGINT NOT NULL DEFAULT 0,
  commission_vnd BIGINT NOT NULL DEFAULT 0, refund_deduction_vnd BIGINT NOT NULL DEFAULT 0,
  adjustment_vnd BIGINT NOT NULL DEFAULT 0, net_payable_vnd BIGINT NOT NULL DEFAULT 0,
  paid_amount_vnd BIGINT NOT NULL DEFAULT 0, remaining_payable_vnd BIGINT NOT NULL DEFAULT 0,
  status ENUM('open','closed_pending_payout','partially_paid','paid') NOT NULL DEFAULT 'open',
  closed_by_user_id BIGINT UNSIGNED NULL, closed_at DATETIME NULL, note VARCHAR(500) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_merch_settle_store_period(store_id,period_code), KEY ix_merch_settle_status(status,created_at),
  CONSTRAINT fk_merch_settle_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS merchant_ledger_entries (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  order_id BIGINT UNSIGNED NULL, settlement_period_id BIGINT UNSIGNED NULL,
  event_key VARCHAR(140) NOT NULL, idempotency_key VARCHAR(120) NULL, payload_hash CHAR(64) NULL,
  reversal_of_entry_id BIGINT UNSIGNED NULL,
  entry_type ENUM('order_receivable','refund_chargeback','manual_adjustment','reversal') NOT NULL,
  items_gross_vnd BIGINT NOT NULL DEFAULT 0, merchant_discount_vnd BIGINT NOT NULL DEFAULT 0,
  commission_vnd BIGINT NOT NULL DEFAULT 0, payable_delta_vnd BIGINT NOT NULL,
  reference_code VARCHAR(180) NULL, description VARCHAR(500) NOT NULL, effective_at DATETIME NOT NULL,
  created_by_user_id BIGINT UNSIGNED NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_merch_ledger_event(event_key), UNIQUE KEY uq_merch_ledger_idem(idempotency_key),
  UNIQUE KEY uq_merch_ledger_rev(reversal_of_entry_id), KEY ix_merch_ledger_store_eff(store_id,effective_at),
  KEY ix_merch_ledger_period(settlement_period_id), KEY ix_merch_ledger_order(order_id),
  CONSTRAINT fk_merch_ledger_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS merchant_payouts (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  settlement_period_id BIGINT UNSIGNED NOT NULL, idempotency_key VARCHAR(120) NOT NULL, payload_hash CHAR(64) NOT NULL,
  reversal_of_payout_id BIGINT UNSIGNED NULL, amount_vnd BIGINT NOT NULL,
  payout_method VARCHAR(40) NOT NULL DEFAULT 'bank_transfer_manual', reference_code VARCHAR(180) NOT NULL,
  proof_note VARCHAR(500) NOT NULL, status ENUM('recorded_paid','reversed') NOT NULL DEFAULT 'recorded_paid',
  paid_at DATETIME NOT NULL, recorded_by_user_id BIGINT UNSIGNED NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_merch_payout_idem(idempotency_key), UNIQUE KEY uq_merch_payout_rev(reversal_of_payout_id),
  KEY ix_merch_payout_period(settlement_period_id,status), KEY ix_merch_payout_store(store_id,paid_at),
  CONSTRAINT fk_merch_payout_store FOREIGN KEY(store_id) REFERENCES stores(id) ON DELETE CASCADE,
  CONSTRAINT fk_merch_payout_period FOREIGN KEY(settlement_period_id) REFERENCES merchant_settlement_periods(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS merchant_settlement_inquiries (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, store_id BIGINT UNSIGNED NOT NULL,
  settlement_period_id BIGINT UNSIGNED NULL, order_id BIGINT UNSIGNED NULL,
  created_by_user_id BIGINT UNSIGNED NOT NULL, idempotency_key VARCHAR(120) NULL,
  subject VARCHAR(200) NOT NULL, message TEXT NOT NULL,
  status ENUM('open','in_review','resolved') NOT NULL DEFAULT 'open',
  admin_reply TEXT NULL, replied_by_user_id BIGINT UNSIGNED NULL, replied_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY(id), UNIQUE KEY uq_merch_inq_idem(store_id,idempotency_key), KEY ix_merch_inq_store(store_id,created_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS financial_audit_logs (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT, actor_user_id BIGINT UNSIGNED NULL, actor_role VARCHAR(32) NOT NULL,
  action_type VARCHAR(64) NOT NULL, entity_type VARCHAR(64) NOT NULL, entity_id VARCHAR(64) NOT NULL,
  store_id BIGINT UNSIGNED NULL, order_id BIGINT UNSIGNED NULL, reason VARCHAR(500) NOT NULL,
  before_json MEDIUMTEXT NULL, after_json MEDIUMTEXT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(id), KEY ix_fin_audit_entity(entity_type,entity_id), KEY ix_fin_audit_created(created_at), KEY ix_fin_audit_order(order_id)
) ENGINE=InnoDB;

-- verify-schema.sql: CHẠY THỦ CÔNG trên TiDB Cloud (chỉ đọc, không thay đổi dữ liệu).
-- Sinh tự động bởi backend/db/tools/gen_verify.py từ các bảng/cột mà Spring Boot giai đoạn 1-4 sử dụng.

-- 1) Danh sách bảng hiện có (tên bảng phải viết thường)
SHOW TABLES;

-- 2) Bảng nào mà Spring cần nhưng DB chưa có (kết quả mong đợi: 0 dòng)
SELECT t.table_name AS missing_table FROM (
  SELECT 'activity_logs' AS table_name UNION ALL
  SELECT 'ai_feedback' AS table_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name UNION ALL
  SELECT 'complaint_logs' AS table_name UNION ALL
  SELECT 'complaints' AS table_name UNION ALL
  SELECT 'conversation_participants' AS table_name UNION ALL
  SELECT 'conversations' AS table_name UNION ALL
  SELECT 'deliveries' AS table_name UNION ALL
  SELECT 'dish_option_groups' AS table_name UNION ALL
  SELECT 'dish_reviews' AS table_name UNION ALL
  SELECT 'dishes' AS table_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name UNION ALL
  SELECT 'drivers' AS table_name UNION ALL
  SELECT 'favorites' AS table_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name UNION ALL
  SELECT 'menu_categories' AS table_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name UNION ALL
  SELECT 'merchant_payouts' AS table_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name UNION ALL
  SELECT 'merchants' AS table_name UNION ALL
  SELECT 'messages' AS table_name UNION ALL
  SELECT 'notifications' AS table_name UNION ALL
  SELECT 'option_groups' AS table_name UNION ALL
  SELECT 'options' AS table_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name UNION ALL
  SELECT 'order_item_options' AS table_name UNION ALL
  SELECT 'order_items' AS table_name UNION ALL
  SELECT 'order_status_logs' AS table_name UNION ALL
  SELECT 'order_vouchers' AS table_name UNION ALL
  SELECT 'orders' AS table_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name UNION ALL
  SELECT 'payments' AS table_name UNION ALL
  SELECT 'platform_categories' AS table_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name UNION ALL
  SELECT 'refund_request_logs' AS table_name UNION ALL
  SELECT 'refund_requests' AS table_name UNION ALL
  SELECT 'reviews' AS table_name UNION ALL
  SELECT 'settlement_periods' AS table_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name UNION ALL
  SELECT 'store_opening_hours' AS table_name UNION ALL
  SELECT 'store_staff' AS table_name UNION ALL
  SELECT 'stores' AS table_name UNION ALL
  SELECT 'user_addresses' AS table_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name UNION ALL
  SELECT 'user_device_tokens' AS table_name UNION ALL
  SELECT 'user_recommendation_preferences' AS table_name UNION ALL
  SELECT 'user_search_history' AS table_name UNION ALL
  SELECT 'users' AS table_name UNION ALL
  SELECT 'vouchers' AS table_name
) t
LEFT JOIN information_schema.tables it ON it.table_schema = DATABASE() AND it.table_name = t.table_name
WHERE it.table_name IS NULL;

-- 3) Cột nào mà Spring cần nhưng DB chưa có (kết quả mong đợi: 0 dòng)
SELECT x.table_name, x.column_name AS missing_column FROM (
  SELECT 'activity_logs' AS table_name, 'actor_user_id' AS column_name UNION ALL
  SELECT 'activity_logs' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'activity_logs' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'activity_logs' AS table_name, 'details' AS column_name UNION ALL
  SELECT 'activity_logs' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'activity_logs' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'activity_logs' AS table_name, 'title' AS column_name UNION ALL
  SELECT 'activity_logs' AS table_name, 'type' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'conversation_id' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'message_id' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'prompt_version' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'rating' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'reason' AS column_name UNION ALL
  SELECT 'ai_feedback' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'active_quote_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'address_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'conversation_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'customer_note' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'draft_uid' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'expires_at' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'items_json' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'payment_method' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'reordered_from_order_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'scheduled_for' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'state' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'submitted_order_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'version' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'voucher_auto' AS column_name UNION ALL
  SELECT 'ai_order_drafts' AS table_name, 'voucher_code' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'draft_uid' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'idempotency_key' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'quote_uid' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'response_json' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'ai_order_idempotency' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'address_id' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'confirmation_token' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'confirmed_at' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'delivery_discount_vnd' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'delivery_fee_vnd' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'discount_vnd' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'draft_id' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'draft_version' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'eta_max_minutes' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'eta_min_minutes' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'expires_at' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'payment_method' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'quote_payload_json' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'quote_uid' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'scheduled_for' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'service_fee_vnd' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'subtotal_vnd' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'tax_vnd' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'total_vnd' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'voucher_code' AS column_name UNION ALL
  SELECT 'ai_order_quotes' AS table_name, 'voucher_id' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'action' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'actor_role' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'actor_user_id' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'attachments_json' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'complaint_id' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'from_status' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'message' AS column_name UNION ALL
  SELECT 'complaint_logs' AS table_name, 'to_status' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'assigned_admin_id' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'category' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'closed_at' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'code' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'conversation_id' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'customer_id' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'idempotency_key' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'images_json' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'reopened_count' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'resolution_note' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'resolution_type' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'resolved_at' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'title' AS column_name UNION ALL
  SELECT 'complaints' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'conversation_participants' AS table_name, 'conversation_id' AS column_name UNION ALL
  SELECT 'conversation_participants' AS table_name, 'joined_at' AS column_name UNION ALL
  SELECT 'conversation_participants' AS table_name, 'last_read_at' AS column_name UNION ALL
  SELECT 'conversation_participants' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'conversations' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'conversations' AS table_name, 'created_by' AS column_name UNION ALL
  SELECT 'conversations' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'conversations' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'conversations' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'conversations' AS table_name, 'type' AS column_name UNION ALL
  SELECT 'conversations' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'accepted_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'assigned_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'delivered_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'delivery_fee' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'driver_earning' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'driver_id' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'estimated_distance_km' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'estimated_minutes' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'otp_attempts' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'otp_expires_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'otp_hash' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'otp_override_reason' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'otp_verified_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'picked_up_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'proof_image_url' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'proof_uploaded_at' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'route_distance_km' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'deliveries' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'dish_option_groups' AS table_name, 'dish_id' AS column_name UNION ALL
  SELECT 'dish_option_groups' AS table_name, 'option_group_id' AS column_name UNION ALL
  SELECT 'dish_option_groups' AS table_name, 'sort_order' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'comment' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'customer_id' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'dish_id' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'images_json' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'moderated_at' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'moderated_by_user_id' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'moderation_note' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'moderation_status' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'order_item_id' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'rating' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'seller_replied_at' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'seller_reply' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'dish_reviews' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'deleted_at' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'image_url' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'is_available' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'is_hidden' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'menu_category_id' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'name' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'original_price' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'paused_until' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'platform_category_id' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'prep_minutes' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'price' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'rating_avg' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'rating_count' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'sort_order' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'stock_quantity' AS column_name UNION ALL
  SELECT 'dishes' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'cod_collected_amount' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'created_by_user_id' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'driver_earning_amount' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'driver_id' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'driver_payable_delta' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'entry_type' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'idempotency_key' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'payload_hash' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'platform_payable_delta' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'reference_code' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'reversal_of_entry_id' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'settlement_period_id' AS column_name UNION ALL
  SELECT 'driver_ledger_entries' AS table_name, 'shipping_fee_paid_by_customer' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'completed_trips' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'license_plate' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'rating_avg' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'vehicle_model' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'vehicle_type' AS column_name UNION ALL
  SELECT 'drivers' AS table_name, 'work_status' AS column_name UNION ALL
  SELECT 'favorites' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'favorites' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'favorites' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'approved_at' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'approved_by_user_id' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'change_reason' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'commission_rate_bps' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'created_by_user_id' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'customer_service_fee_vnd' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'driver_payout_rate_bps' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'effective_from' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'effective_to' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'is_locked' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'policy_code' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'rounding_mode' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'tax_mode' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'tax_rate_bps' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'title' AS column_name UNION ALL
  SELECT 'fee_policy_versions' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'action_type' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'actor_role' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'actor_user_id' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'after_json' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'before_json' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'entity_id' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'entity_type' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'reason' AS column_name UNION ALL
  SELECT 'financial_audit_logs' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'menu_categories' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'menu_categories' AS table_name, 'is_active' AS column_name UNION ALL
  SELECT 'menu_categories' AS table_name, 'name' AS column_name UNION ALL
  SELECT 'menu_categories' AS table_name, 'sort_order' AS column_name UNION ALL
  SELECT 'menu_categories' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'commission_vnd' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'created_by_user_id' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'effective_at' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'entry_type' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'event_key' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'idempotency_key' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'items_gross_vnd' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'merchant_discount_vnd' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'payable_delta_vnd' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'payload_hash' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'reference_code' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'reversal_of_entry_id' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'settlement_period_id' AS column_name UNION ALL
  SELECT 'merchant_ledger_entries' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'amount_vnd' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'idempotency_key' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'paid_at' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'payload_hash' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'payout_method' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'proof_note' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'recorded_by_user_id' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'reference_code' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'reversal_of_payout_id' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'settlement_period_id' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'merchant_payouts' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'admin_reply' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'created_by_user_id' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'idempotency_key' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'message' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'replied_at' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'replied_by_user_id' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'settlement_period_id' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'subject' AS column_name UNION ALL
  SELECT 'merchant_settlement_inquiries' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'adjustment_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'closed_at' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'closed_by_user_id' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'commission_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'items_gross_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'merchant_discount_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'net_payable_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'note' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'paid_amount_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'period_code' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'period_end' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'period_start' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'refund_deduction_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'remaining_payable_vnd' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'merchant_settlement_periods' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'merchants' AS table_name, 'brand_name' AS column_name UNION ALL
  SELECT 'merchants' AS table_name, 'hotline' AS column_name UNION ALL
  SELECT 'merchants' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'merchants' AS table_name, 'owner_user_id' AS column_name UNION ALL
  SELECT 'merchants' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'content' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'conversation_id' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'deleted_at' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'image_url' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'is_delivered' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'is_seen' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'message_type' AS column_name UNION ALL
  SELECT 'messages' AS table_name, 'sender_user_id' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'body' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'is_read' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'read_at' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'related_order_id' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'title' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'type' AS column_name UNION ALL
  SELECT 'notifications' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'option_groups' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'option_groups' AS table_name, 'max_select' AS column_name UNION ALL
  SELECT 'option_groups' AS table_name, 'min_select' AS column_name UNION ALL
  SELECT 'option_groups' AS table_name, 'name' AS column_name UNION ALL
  SELECT 'option_groups' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'options' AS table_name, 'extra_price' AS column_name UNION ALL
  SELECT 'options' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'options' AS table_name, 'is_available' AS column_name UNION ALL
  SELECT 'options' AS table_name, 'name' AS column_name UNION ALL
  SELECT 'options' AS table_name, 'option_group_id' AS column_name UNION ALL
  SELECT 'options' AS table_name, 'sort_order' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'balance_check_delta_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'commission_base_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'commission_rate_bps' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'customer_id' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'customer_payable_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'customer_service_fee_gross_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'delivery_spread_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'driver_payable_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'driver_payout_rate_bps' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'fee_policy_code' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'fee_policy_id' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'final_contribution_margin_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'items_gross_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'locked_at' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'merchant_commission_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'merchant_funded_item_discount_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'merchant_funded_shipping_discount_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'merchant_other_deduction_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'merchant_payable_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'other_variable_cost_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'payment_cost_status' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'payment_method' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'payment_processing_cost_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'platform_funded_discount_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'platform_item_discount_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'platform_service_fee_discount_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'platform_shipping_discount_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'provisional_contribution_margin_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'recognition_state' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'recognized_at' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'rounding_mode' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'shipping_fee_gross_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'snapshot_source' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'store_agreement_id' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'tax_amount_vnd' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'tax_mode' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'tax_rate_bps' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'voided_at' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'voucher_code' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'voucher_funding_source' AS column_name UNION ALL
  SELECT 'order_financial_snapshots' AS table_name, 'voucher_id' AS column_name UNION ALL
  SELECT 'order_item_options' AS table_name, 'extra_price' AS column_name UNION ALL
  SELECT 'order_item_options' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'order_item_options' AS table_name, 'option_id' AS column_name UNION ALL
  SELECT 'order_item_options' AS table_name, 'option_name' AS column_name UNION ALL
  SELECT 'order_item_options' AS table_name, 'order_item_id' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'dish_id' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'dish_name' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'line_total' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'note' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'quantity' AS column_name UNION ALL
  SELECT 'order_items' AS table_name, 'unit_price' AS column_name UNION ALL
  SELECT 'order_status_logs' AS table_name, 'actor_user_id' AS column_name UNION ALL
  SELECT 'order_status_logs' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'order_status_logs' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'order_status_logs' AS table_name, 'note' AS column_name UNION ALL
  SELECT 'order_status_logs' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'order_status_logs' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'order_vouchers' AS table_name, 'discount_amount' AS column_name UNION ALL
  SELECT 'order_vouchers' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'order_vouchers' AS table_name, 'restored_at' AS column_name UNION ALL
  SELECT 'order_vouchers' AS table_name, 'voucher_id' AS column_name UNION ALL
  SELECT 'order_vouchers' AS table_name, 'voucher_state' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'accepted_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'cancel_reason' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'cancelled_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'code' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'customer_id' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'customer_note' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'delivered_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'delivery_address' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'delivery_fee' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'delivery_lat' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'delivery_lng' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'discount_amount' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'estimated_ready_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'payment_method' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'payment_status' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'picked_up_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'placed_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'prep_minutes' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'ready_at' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'receiver_name' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'receiver_phone' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'scheduled_for' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'service_fee' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'subtotal' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'total_amount' AS column_name UNION ALL
  SELECT 'orders' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'event_type' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'payload_hash' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'payment_id' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'process_status' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'processed_at' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'provider_event_id' AS column_name UNION ALL
  SELECT 'payment_webhook_events' AS table_name, 'received_at' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'amount' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'checkout_url' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'failed_at' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'gateway_txn_id' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'method' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'paid_at' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'payment_link_id' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'payos_order_code' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'provider' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'payments' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'icon_url' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'is_active' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'name' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'slug' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'sort_order' AS column_name UNION ALL
  SELECT 'platform_categories' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'amount_vnd' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'created_by_user_id' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'direction' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'driver_id' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'effective_at' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'entry_category' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'event_key' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'idempotency_key' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'payload_hash' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'reference_code' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'refund_request_id' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'reversal_of_entry_id' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'signed_cash_in_vnd' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'signed_cash_out_vnd' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'signed_cost_vnd' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'signed_revenue_vnd' AS column_name UNION ALL
  SELECT 'platform_financial_entries' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'actor_user_id' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'from_status' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'note' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'reference_code' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'refund_request_id' AS column_name UNION ALL
  SELECT 'refund_request_logs' AS table_name, 'to_status' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'amount' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'commission_reversed_vnd' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'customer_id' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'driver_borne_vnd' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'merchant_borne_vnd' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'payment_id' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'platform_borne_vnd' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'processed_at' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'processed_by_user_id' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'reason' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'refund_reference' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'refund_scope' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'requested_by_user_id' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'resolution_note' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'service_fee_reversed_vnd' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'trigger_source' AS column_name UNION ALL
  SELECT 'refund_requests' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'comment' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'customer_id' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'driver_comment' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'driver_id' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'driver_rating' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'images_json' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'moderated_at' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'moderated_by_user_id' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'moderation_note' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'moderation_status' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'order_id' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'seller_replied_at' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'seller_reply' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'store_rating' AS column_name UNION ALL
  SELECT 'reviews' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'adjustment_amount' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'cod_collected' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'cod_remitted' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'driver_earning' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'driver_id' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'driver_payable' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'gross_shipping_fee' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'note' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'period_code' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'period_end' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'period_start' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'platform_payable' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'settled_at' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'settled_by_user_id' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'settlement_reference' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'settlement_periods' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'admin_approved_at' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'admin_approved_by_user_id' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'agreement_code' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'commission_rate_bps' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'created_by_user_id' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'custom_service_fee_vnd' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'effective_from' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'effective_to' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'is_locked' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'merchant_confirmed_at' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'merchant_confirmed_by_user_id' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'reason' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'store_commission_agreements' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'break_end' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'break_start' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'close_time' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'is_closed' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'open_time' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'store_opening_hours' AS table_name, 'weekday' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'can_manage_menu' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'can_manage_orders' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'can_manage_staff' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'can_view_finance' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'is_active' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'staff_role' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'store_staff' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'address_line' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'avg_prep_minutes' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'close_time' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'closed_until' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'closure_reason' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'cover_url' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'deleted_at' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'email' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'email_notify' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'is_open' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'latitude' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'logo_url' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'longitude' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'merchant_id' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'name' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'open_time' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'order_notify' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'phone' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'promo_notify' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'push_notify' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'rating_avg' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'rating_count' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'sound_notify' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'stores' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'address_line' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'city' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'district' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'is_default' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'label' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'latitude' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'longitude' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'receiver_name' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'receiver_phone' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'user_addresses' AS table_name, 'ward' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'communication_style' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'consent_updated_at' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'consent_version' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'emoji_preference' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'food_preferences_json' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'personalization_enabled' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'preferred_language' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'preferred_pronoun' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'remember_communication' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'response_length' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'schema_version' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'use_food_preferences' AS column_name UNION ALL
  SELECT 'user_ai_preferences' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'user_device_tokens' AS table_name, 'fcm_token' AS column_name UNION ALL
  SELECT 'user_device_tokens' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'user_device_tokens' AS table_name, 'last_seen_at' AS column_name UNION ALL
  SELECT 'user_device_tokens' AS table_name, 'platform' AS column_name UNION ALL
  SELECT 'user_device_tokens' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'user_recommendation_preferences' AS table_name, 'retention_days' AS column_name UNION ALL
  SELECT 'user_recommendation_preferences' AS table_name, 'search_personalization_enabled' AS column_name UNION ALL
  SELECT 'user_recommendation_preferences' AS table_name, 'updated_at' AS column_name UNION ALL
  SELECT 'user_recommendation_preferences' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'user_search_history' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'user_search_history' AS table_name, 'normalized_query' AS column_name UNION ALL
  SELECT 'user_search_history' AS table_name, 'search_query' AS column_name UNION ALL
  SELECT 'user_search_history' AS table_name, 'searched_at' AS column_name UNION ALL
  SELECT 'user_search_history' AS table_name, 'user_id' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'address_line' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'avatar_url' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'deleted_at' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'email' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'firebase_uid' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'last_login_at' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'name' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'phone' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'role' AS column_name UNION ALL
  SELECT 'users' AS table_name, 'status' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'code' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'created_at' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'description' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'discount_type' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'discount_value' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'ends_at' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'funding_source' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'id' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'image_url' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'is_active' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'max_discount' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'min_order_amount' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'starts_at' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'store_id' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'title' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'usage_limit' AS column_name UNION ALL
  SELECT 'vouchers' AS table_name, 'used_count' AS column_name
) x
LEFT JOIN information_schema.columns ic ON ic.table_schema = DATABASE() AND ic.table_name = x.table_name AND ic.column_name = x.column_name
WHERE ic.column_name IS NULL;

-- 4) Bảng có tên chứa chữ hoa (TiDB/Linux phân biệt hoa thường; mong đợi 0 dòng)
SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name <> LOWER(table_name);

-- 5) Kiểu dữ liệu các cột tiền/số lượng quan trọng để đối chiếu thủ công
SELECT table_name, column_name, column_type, is_nullable FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name IN ('orders','order_items','payments','refund_requests','driver_ledger_entries','order_financial_snapshots','merchant_settlement_periods','ai_order_quotes')
ORDER BY table_name, ordinal_position;

-- 6) Sql mode hiện tại (kiểm tra ONLY_FULL_GROUP_BY)
SELECT @@sql_mode;

-- 7) DESCRIBE chi tiết các bảng giai đoạn 1-4
DESCRIBE activity_logs;
DESCRIBE ai_feedback;
DESCRIBE ai_order_drafts;
DESCRIBE ai_order_idempotency;
DESCRIBE ai_order_quotes;
DESCRIBE complaint_logs;
DESCRIBE complaints;
DESCRIBE conversation_participants;
DESCRIBE conversations;
DESCRIBE deliveries;
DESCRIBE dish_option_groups;
DESCRIBE dish_reviews;
DESCRIBE dishes;
DESCRIBE driver_ledger_entries;
DESCRIBE drivers;
DESCRIBE favorites;
DESCRIBE fee_policy_versions;
DESCRIBE financial_audit_logs;
DESCRIBE menu_categories;
DESCRIBE merchant_ledger_entries;
DESCRIBE merchant_payouts;
DESCRIBE merchant_settlement_inquiries;
DESCRIBE merchant_settlement_periods;
DESCRIBE merchants;
DESCRIBE messages;
DESCRIBE notifications;
DESCRIBE option_groups;
DESCRIBE options;
DESCRIBE order_financial_snapshots;
DESCRIBE order_item_options;
DESCRIBE order_items;
DESCRIBE order_status_logs;
DESCRIBE order_vouchers;
DESCRIBE orders;
DESCRIBE payment_webhook_events;
DESCRIBE payments;
DESCRIBE platform_categories;
DESCRIBE platform_financial_entries;
DESCRIBE refund_request_logs;
DESCRIBE refund_requests;
DESCRIBE reviews;
DESCRIBE settlement_periods;
DESCRIBE store_commission_agreements;
DESCRIBE store_opening_hours;
DESCRIBE store_staff;
DESCRIBE stores;
DESCRIBE user_addresses;
DESCRIBE user_ai_preferences;
DESCRIBE user_device_tokens;
DESCRIBE user_recommendation_preferences;
DESCRIBE user_search_history;
DESCRIBE users;
DESCRIBE vouchers;

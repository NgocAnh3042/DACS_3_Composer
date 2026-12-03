# Database FoodHub

## Nguồn định nghĩa và môi trường

- Database **đang dùng: `food_delivery_app` trên TiDB Cloud**, bộ ký tự `utf8mb4`, schema mặc định `utf8mb4_unicode_ci`, các bảng khai báo InnoDB. `food_delivery` là tên schema gốc và bản MariaDB cũ.
- Engine local kiểm tra ngày 12/11/2026: **10.4.32-MariaDB**, tổng cộng **32 bảng**.
- Từ **14/11/2026**, API dùng **TiDB Cloud 8.0.11-TiDB-v8.5.3-serverless / food_delivery_app**, 32 bảng. Đã bổ sung phần local phát sinh sau lần import; đối chiếu khóa/dấu băm dữ liệu toàn bộ 32 bảng trước chuyển API. Tại thời điểm chuyển: users=5, stores=1, dishes=4, orders=6. Giữ nguyên ID và Firebase UID, không xóa DB local.
- Bản import TiDB `food_delivery` có dữ liệu nhưng mất AUTO_INCREMENT ở 27 bảng. Vì [TiDB không hỗ trợ thêm lại thuộc tính này bằng ALTER](https://docs.pingcap.com/tidb/stable/auto-increment/), đã tạo `food_delivery_app` bằng SHOW CREATE TABLE từ MariaDB, chép dữ liệu TiDB hiện tại giữ nguyên khóa và xác minh tất cả bảng. Cả hai bản cũ vẫn còn. Công cụ check-database phát hiện các cột primary `id` thiếu tự tăng để tránh coi chỉ đủ 32 bảng là đã sẵn sàng.
- DDL chuẩn của repo: [`backenddd/database/schema.sql`](../backenddd/database/schema.sql).
- Migration hiện có trong repo:
  - [`2026_11_12_shipper_profile.sql`](../backenddd/migration/2026_11_12_shipper_profile.sql): thêm `users.address_line` cho DB cũ.
  - [`20261125_ai_order_drafts.sql`](../backenddd/database/migrations/20261125_ai_order_drafts.sql): `ai_order_drafts`, `ai_order_quotes`, `ai_order_idempotency` (đã áp dụng trên TiDB Cloud ngày 25/11/2026).
  - [`20261128_order_lifecycle_idempotency_refunds.sql`](../backenddd/database/migrations/20261128_order_lifecycle_idempotency_refunds.sql): thêm `order_idempotency`, `orders.scheduled_for`, `order_vouchers.voucher_state`/`restored_at`, `refund_requests`, `refund_request_logs` (**đã chạy & xác minh trên TiDB Cloud `food_delivery_app` ngày 28/11/2026**).
  - [`20261128_stage4_to_7_complaints_schedule_ledger_reviews.sql`](../backenddd/database/migrations/20261128_stage4_to_7_complaints_schedule_ledger_reviews.sql): thêm `complaints`, `complaint_logs`, `orders.prep_reminded_at`/`dispatch_opened_at`, `store_opening_hours.is_closed`/`break_start`/`break_end`, `stores.closed_until`/`closure_reason`, các cột OTP/ETA của `deliveries`, `settlement_periods`, `driver_ledger_entries`, `reviews` (**đã chạy & xác minh trên TiDB Cloud `food_delivery_app` ngày 28/11/2026** — tổng 47 bảng, `missing_auto_increment = 0`, bảo toàn 100% dữ liệu hiện có).
  - [`20261129_dish_reviews_and_platform_finance.sql`](../backenddd/database/migrations/20261129_dish_reviews_and_platform_finance.sql): thêm `dish_reviews`, `reviews.driver_comment`, hệ thống chính sách phí/tài chính nền tảng & đối soát nhà hàng (**đã chạy & xác minh trên TiDB Cloud ngày 30/11/2026** — tổng 57 bảng).
  - [`20261130_restaurant_operations_upgrade.sql`](../backenddd/database/migrations/20261130_restaurant_operations_upgrade.sql): bổ sung 14 cột cộng thêm cho `orders` (`prep_minutes`, `estimated_ready_at`, `handover_code`, `handover_bag_count`, `handover_confirmed_at`, `handover_confirmed_by_user_id`, `handover_checklist_json`), `dishes` (`paused_until`, `is_hidden`, `sort_order`) và `store_staff` (`can_manage_orders`, `can_manage_menu`, `can_view_finance`, `can_manage_staff`) (**đã sao lưu và áp dụng thành công trên TiDB Cloud `food_delivery_app` ngày 30/11/2026** — tổng 57 bảng, `missing_auto_increment = 0`, bảo toàn 100% dữ liệu hiện có).
  - [`20261201_phase1_pod_and_categories.sql`](../backenddd/database/migrations/20261201_phase1_pod_and_categories.sql): bổ sung 2 cột cộng thêm cho `deliveries` (`proof_image_url`, `proof_uploaded_at`) phục vụ ảnh bằng chứng giao hàng (POD). **Chưa chạy trên TiDB Cloud / chưa đồng bộ lên Alwaysdata** (đang chờ xác nhận triển khai).
- Không chạy `ALTER TABLE` tự động trong HTTP request runtime; nâng cấp schema phải thực hiện qua các file migration có phiên bản ở trên sau khi sao lưu.
- Dòng chú thích “MySQL 8” đầu file DDL không có nghĩa máy local đang chạy MySQL 8.
- Schema có `CREATE TABLE IF NOT EXISTS`; import lại không tự nâng cấp các cột của bảng đã tồn tại và không phải lệnh reset dữ liệu.

## 1. Quy ước

- Phần lớn khóa chính là số `BIGINT UNSIGNED`. API thường trả khóa số dưới dạng chuỗi để khớp model Android.
- `users.firebase_uid` là unique và liên kết Firebase Authentication. Không có cột mật khẩu trong MySQL.
- Các khóa ngoại `user_id`, `customer_id`, `driver_id`, `store_id` tham chiếu khóa số MySQL, không phải Firebase UID.
- `driver_id` trong `deliveries` tham chiếu `drivers.id`; `drivers.user_id` mới tham chiếu `users.id`.
- API trả `Order.shipperId` là Firebase UID của người giao, dùng để kiểm tra/tổng hợp phía Android.
- Trạng thái trong DB chủ yếu là chữ thường. Model đơn hàng và thanh toán Android thường dùng chữ hoa qua lớp ánh xạ API.
- Tiền lưu bằng `DECIMAL(12,2)` ở các bảng nghiệp vụ. UI dùng VND và thường định dạng không có phần lẻ.
- Tọa độ địa chỉ/quán/đơn có thể null. Không dùng một tọa độ mẫu cố định như dữ liệu GPS thật.
- Xóa mềm có ở một số bảng qua `deleted_at`; không phải mọi endpoint DELETE đều xóa mềm.

## 2. Sơ đồ quan hệ chính

```mermaid
erDiagram
    users ||--o{ user_addresses : owns
    users ||--o{ merchants : owns
    merchants ||--o{ stores : operates
    stores ||--o{ dishes : sells
    stores ||--o{ menu_categories : groups
    menu_categories ||--o{ dishes : contains
    users ||--o{ orders : places
    stores ||--o{ orders : receives
    orders ||--o{ order_items : snapshots
    orders ||--o{ order_status_logs : logs
    orders ||--o{ payments : pays
    orders ||--o| deliveries : delivery
    users ||--o| drivers : driver_profile
    drivers ||--o{ deliveries : assigned
    orders ||--o{ order_vouchers : discounts
    vouchers ||--o{ order_vouchers : applied
    conversations ||--o{ conversation_participants : has
    users ||--o{ conversation_participants : joins
    conversations ||--o{ messages : stores
    users ||--o{ messages : sends
    users ||--o{ notifications : receives
    users ||--o{ user_device_tokens : registers
```

Sơ đồ này chỉ trình bày quan hệ chính. Khóa ngoại, unique key và quy tắc xóa chính xác nằm trong DDL.

## 3. Danh mục đủ 32 bảng

“Có luồng” nghĩa là đã tìm thấy API hoặc code sử dụng, không khẳng định mọi thao tác đã qua kiểm thử end-to-end.

| # | Bảng | Vai trò và liên kết | Mức sử dụng hiện tại |
| --- | --- | --- | --- |
| 1 | `users` | Hồ sơ, Firebase UID, email, role, trạng thái, avatar, địa chỉ hồ sơ | Có luồng auth/profile/admin |
| 2 | `user_addresses` | Địa chỉ nhận hàng, tên/sđt người nhận, tọa độ, mặc định; FK user | Có luồng khách hàng |
| 3 | `merchants` | Chủ kinh doanh; FK `owner_user_id` | API tạo cùng quán |
| 4 | `stores` | Quán, hình ảnh, liên hệ, giờ hoạt động, địa chỉ/tọa độ; FK merchant | Có luồng nhà hàng/khách |
| 5 | `store_staff` | Thành viên và quyền nhân viên theo quán (`owner`, `manager`, `staff`) | Có luồng API `stores/mine/staff` & kiểm tra RBAC |
| 6 | `store_opening_hours` | Giờ hoạt động từng ngày trong tuần, ngày nghỉ và giờ nghỉ giữa ca | Có luồng API `stores/mine/hours` & kiểm tra đặt đơn/hẹn giờ |
| 7 | `favorites` | Khách yêu thích quán; khóa ghép user/store | Có luồng API `favorites` & nút tim trên `RestaurantDetailScreen` |
| 8 | `platform_categories` | Danh mục chung; món có thể tham chiếu | Có cấu trúc/FK, chưa có CRUD danh mục riêng |
| 9 | `menu_categories` | Danh mục menu của quán | API món có thể tìm/tạo theo tên |
| 10 | `dishes` | Món, giá, ảnh, mô tả, còn bán, tồn kho; FK quán/danh mục | Có CRUD món & kiểm chứng tồn kho |
| 11 | `option_groups` | Nhóm lựa chọn thêm/bớt cho quán (size, topping, min/max) | Có luồng API `dishes/{id}/option-groups` & UI Quán/Khách |
| 12 | `options` | Tùy chọn cụ thể, phụ thu và trạng thái còn bán; FK nhóm | Có luồng API & kiểm chứng phụ thu trên server |
| 13 | `dish_option_groups` | Gắn nhóm tùy chọn vào món | Có luồng API & UI |
| 14 | `vouchers` | Mã giảm, loại giảm, hạn, giới hạn, lượt dùng, quán tùy chọn | Có luồng admin, đặt hàng và hoàn lượt an toàn |
| 15 | `carts` | Giỏ hàng lưu server, chủ giỏ/quán | Schema dự phòng; ứng dụng chọn phương án lưu giỏ cục bộ bền vững theo tài khoản (`SqliteCartPersistenceStore`) |
| 16 | `cart_items` | Dòng món trong giỏ server | Schema dự phòng (không dùng song song 2 nguồn giỏ thiếu đồng bộ) |
| 17 | `cart_item_options` | Tùy chọn của dòng giỏ server | Schema dự phòng |
| 18 | `orders` | Đơn, khách/quán, địa chỉ snapshot, giờ hẹn `scheduled_for`, tổng tiền, trạng thái và mốc điều phối | Có máy trạng thái dùng chung, đặt thường & AI |
| 19 | `order_items` | Snapshot tên, đơn giá (gồm phụ thu tùy chọn), số lượng món lúc đặt | Server ghi khi tạo đơn |
| 20 | `order_item_options` | Snapshot tên nhóm, tên tùy chọn và phụ thu lúc đặt | Server ghi & trả về trong chi tiết đơn |
| 21 | `order_status_logs` | Lịch sử đổi trạng thái, người thực hiện và lý do can thiệp | API ghi log kiểm toán |
| 22 | `order_vouchers` | Voucher, số tiền giảm và `voucher_state` (`applied`/`restored`) | Server ghi & chống hoàn lượt nhiều lần |
| 23 | `payments` | Số tiền, phương thức, checkout, payment link, giao dịch và trạng thái | Có tái sử dụng link PayOS, đối soát Admin & webhook an toàn |
| 24 | `payment_webhook_events` | Dấu sự kiện gateway, hash và trạng thái xử lý | Chống xử lý lặp webhook PayOS |
| 25 | `drivers` | Hồ sơ hoạt động, phương tiện, trạng thái, số chuyến | Có luồng shipper |
| 26 | `deliveries` | Giao hàng cho đơn, driver nhận, phí, thu nhập ròng, ETA, mã OTP băm và mốc lấy/giao | Có luồng nhận đơn, OTP giao hàng & hoàn tất |
| 27 | `conversations` | Hội thoại khách/quán, khách/shipper hoặc hỗ trợ | Có API chat & liên kết khiếu nại |
| 28 | `conversation_participants` | Thành viên, thời điểm đọc | Có API chat |
| 29 | `messages` | Nội dung/URL ảnh, người gửi, đã đọc/đã gửi | Có API chat |
| 30 | `notifications` | Hộp thư thông báo lưu lâu dài | Có API và ghi sự kiện |
| 31 | `user_device_tokens` | Token thiết bị phục vụ FCM | Client đăng ký, server dùng gửi push |
| 32 | `activity_logs` | Nhật ký hoạt động, actor/quán và can thiệp Admin | Có API và luồng kiểm toán |

### Các bảng bổ sung trong `schema.sql` & migrations `20261125`–`20261128`

| Bảng mới | Mục đích & ràng buộc chính |
| --- | --- |
| `ai_order_drafts`, `ai_order_quotes`, `ai_order_idempotency` | Giỏ nháp, báo giá có TTL và chống trùng đơn cho AI Ordering Agent (đã chạy trên TiDB ngày 25/11/2026) |
| `order_idempotency` | Chống tạo đơn trùng cho `POST /orders` thường (`UNIQUE(user_id, idempotency_key)` + `payload_hash`) |
| `refund_requests`, `refund_request_logs` | Hồ sơ yêu cầu hoàn tiền thủ công có bằng chứng giao dịch (`refund_reference`) và nhật ký kiểm toán |
| `complaints`, `complaint_logs` | Hồ sơ khiếu nại có cấu trúc (gắn đơn, ảnh đính kèm, phân công, kết quả xử lý, giới hạn mở lại) |
| `settlement_periods`, `driver_ledger_entries` | Sổ cái tách bạch thu nhập ròng shipper, tiền thu hộ COD phải nộp, chống ghi trùng (`UNIQUE(idempotency_key)`) và đảo bút toán (`UNIQUE(reversal_of_entry_id)`) |
| `reviews`, `dish_reviews` | Đánh giá đơn hoàn tất (`UNIQUE(order_id)`) và đánh giá từng món ăn đã đặt & nhận thành công (`UNIQUE(order_id, dish_id)`); `stores.rating_avg` là trung bình cộng chính xác toàn bộ điểm sao hiển thị của quán |
| `fee_policy_versions`, `store_commission_agreements` | Phiên bản chính sách phí nền tảng (`BASELINE_NO_FEE` `0%`/`0đ` active mặc định, `FH_STD_2026_V1` `10%`/`2.000đ`/`85%` `pending_approval`) và thỏa thuận hoa hồng riêng từng quán có khóa bất biến `is_locked` |
| `order_financial_snapshots` | Bản ghi bất biến chốt phân bổ tiền từng đơn (giá món gộp, giảm giá quán/sàn, hoa hồng, phải trả quán, phí ship, trả shipper, chênh lệch giao hàng, phí dịch vụ, phí cổng thanh toán `known`/`unknown`, lãi đóng góp tạm tính/chốt, `balance_check_delta_vnd = 0`) |
| `platform_financial_entries` | Sổ cái bút toán tài chính nền tảng chỉ thêm mới (`UNIQUE(event_key)`, `UNIQUE(idempotency_key)`), tách rõ bút toán doanh thu phí, chi phí biến đổi và sự kiện thu/chi tiền thực tế |
| `merchant_settlement_periods`, `merchant_ledger_entries`, `merchant_payouts`, `merchant_settlement_inquiries` | Chu kỳ đối soát nhà hàng (`open -> closed_pending_payout -> partially_paid -> paid`), sổ công nợ quán, lệnh chi có mã giao dịch ngân hàng/chống trùng/đảo lệnh và yêu cầu kiểm tra chênh lệch |
| `financial_audit_logs` | Nhật ký kiểm toán mọi thay đổi chính sách phí, đối soát cổng thanh toán, phân bổ hoàn tiền và chi trả đối tác |

> **Trạng thái môi trường hiện tại (30/11/2026)**: Toàn bộ schema `20261125`–`20261129` (**57 bảng**, `missing_auto_increment = 0`, gồm cả `dish_reviews`, `reviews.driver_comment`, `fee_policy_versions` với `BASELINE_NO_FEE` `0%`/`0đ` active mặc định và `FH_STD_2026_V1` `pending_approval`, `store_commission_agreements`, `order_financial_snapshots`, `platform_financial_entries`, `merchant_settlement_periods`, `merchant_ledger_entries`, `merchant_payouts`, `merchant_settlement_inquiries`, `financial_audit_logs`) **đã được sao lưu và áp dụng thành công lên TiDB Cloud (`food_delivery_app`)** với 100% số dòng dữ liệu hiện có được bảo toàn (`users=23, stores=15, dishes=129, orders=18, payments=18, vouchers=8, deliveries=18`).

## 4. Trường và ánh xạ cần nhớ

| Dữ liệu Android/API | Dữ liệu DB | Ý nghĩa |
| --- | --- | --- |
| `User.uid` | `users.firebase_uid` | Danh tính Firebase |
| `User.id` | `users.id` | Khóa hồ sơ MySQL |
| `User.role` | `users.role` qua `externalUser()` | `customer→user`, `seller→restaurant`, `driver→shipper` |
| `address`, `addressDetail` ở API địa chỉ | `user_addresses.address_line` | API hiện trả cả hai từ cùng một cột; UI tránh in trùng |
| `restaurantId` | `stores.id` | API nhận/trả chuỗi, DB là khóa số |
| `Order.time` | `orders.placed_at` | Ngày đặt đơn, không phải ngày thu nhập |
| `Order.completedAt` | `COALESCE(orders.delivered_at, deliveries.delivered_at, log completed)` | Ngày hoàn tất dùng cho biểu đồ shipper |
| `Order.customerLat/Lng` | `orders.delivery_lat/delivery_lng` | Snapshot điểm giao của đơn |
| `Order.restaurantLat/Lng` | `stores.latitude/longitude` qua JOIN | Điểm lấy hàng hiện tại từ quán |
| `Order.shipperId` | `users.firebase_uid` qua drivers/deliveries | UID Firebase, khác `deliveries.driver_id` |
| `shippingFee` | `orders.delivery_fee` | Phí giao hàng, đang được tổng hợp thành thu nhập shipper |
| `isPaid` | `orders.payment_status='paid'` | Trạng thái trả tiền theo server |
| `coverImage`, `avatarUrl` của quán | `stores.cover_url`, `stores.logo_url` | URL Cloudinary |

`deliveries.driver_earning` mặc định 0 và chưa được báo cáo shipper dùng làm thu nhập thực nhận. `drivers.completed_trips` là counter cập nhật khi hoàn tất; biểu đồ hiện đếm đơn hoàn tất thay vì tin hoàn toàn vào counter.

## 5. Trạng thái

| Nhóm | Các giá trị trong DB |
| --- | --- |
| Tài khoản | `active`, `suspended`, `pending` |
| Đơn hàng | `pending_payment`, `pending`, `processing`, `accepted`, `shipping`, `completed`, `cancelled` |
| Trạng thái thanh toán trên đơn | `pending`, `paid`, `failed`, `refunded` |
| Payment | `pending`, `processing`, `paid`, `failed`, `cancelled`, `refunded` |
| Driver | `offline`, `available`, `busy` |
| Delivery | `unassigned`, `assigned`, `accepted`, `picked_up`, `delivered`, `cancelled` |
| Voucher | `discount_type`: `percentage`, `fixed`, `free_shipping`; hoạt động bằng `is_active` và khoảng ngày |
| Conversation | `type`: `customer_store`, `customer_driver`, `support` |

## 6. Kiểm tra dữ liệu không làm thay đổi DB

```sql
USE food_delivery_app;
SELECT VERSION();
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE';
SELECT role, status FROM users WHERE email = 'admin@gmail.com';
SELECT status, COUNT(*) FROM orders GROUP BY status;
SELECT COUNT(*) FROM orders WHERE status = 'completed' AND delivered_at IS NULL;
```

Muốn kiểm tra schema thực tế, dùng `SHOW CREATE TABLE ten_bang` và so với DDL. Việc có file schema mới trong repo không chứng minh database đang chạy đã được nâng cấp.

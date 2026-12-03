# Các luồng xử lý

## 1. Đăng ký, đăng nhập và hồ sơ

```mermaid
sequenceDiagram
    participant UI as Android
    participant FA as Firebase Auth
    participant API as PHP API
    participant DB as MySQL
    UI->>FA: Email/password hoặc Google credential
    FA-->>UI: Firebase user và ID token
    UI->>API: GET users/me + Bearer token
    API->>DB: users.firebase_uid = token.sub
    alt Chưa có hồ sơ
        API-->>UI: 404
        UI->>API: POST users/me
        API->>DB: Tạo hồ sơ, giới hạn role đăng ký
    end
    API-->>UI: Hồ sơ và role chuẩn cho Android
    UI->>UI: Lưu role gắn với UID, mở màn hình tương ứng
```

- Email/password và Google đều được Firebase xác thực. Không lưu mật khẩu vào `users`.
- Google dùng Credential Manager → Google ID token → Firebase credential. ID token gọi API là **Firebase ID token**, không phải Google ID token ban đầu.
- Nếu đổi Firebase project, UID mới chưa có trong TiDB. Backend local có thể nối UID mới với hồ sơ cũ khi token chứa email đã được Firebase xác minh và email trùng khớp; việc này giữ nguyên ID, quyền và dữ liệu đơn hàng. Email chưa xác minh không được dùng để nhận hồ sơ cũ.
- Việc Firebase còn tài khoản nhưng MySQL chưa có hồ sơ là tình huống hợp lệ sau chuyển database. Không đăng ký lại cùng email để giải quyết; dùng đăng nhập và đồng bộ `users/me`.
- Đăng ký thông thường chỉ tạo khách hàng/nhà hàng/shipper. Admin được cấp từ môi trường quản trị, không thêm lựa chọn admin vào form đăng ký.
- Tài khoản thử `admin@gmail.com` đã được cập nhật trong Firebase, gán `role=admin`, `status=active` trong MySQL và kiểm tra đăng nhập/API ngày 12/11/2026.

## 2. Chọn địa chỉ của khách hàng và nhà hàng

### Gõ và chọn gợi ý

1. Gõ từ 3 ký tự; giao diện chờ ngắn trước khi gọi Photon, hủy yêu cầu cũ khi tiếp tục gõ.
2. Photon trả địa chỉ và tọa độ. Sử dụng `lang=default`, vì máy chủ công khai đã trả lỗi khi gửi `lang=vi`.
3. Gợi ý phân biệt tên đường/số nhà với khu vực; số nhà khớp được ưu tiên trong kết quả hiện có.
4. Chọn kết quả sẽ điền địa chỉ và tọa độ; không bắt buộc kéo bản đồ.
5. Người dùng bấm lưu. Khách hàng gọi `addresses`; nhà hàng gọi `stores/mine`.
6. Khi đã sửa nội dung tìm nhưng chưa chọn kết quả mới, form ngăn lưu nhầm địa chỉ cũ.

### GPS và kéo ghim

1. Chỉ xin/lấy GPS khi người dùng chọn nút định vị.
2. Yêu cầu vị trí có giới hạn thời gian; tránh dùng vị trí cache quá cũ.
3. Ưu tiên Android Geocoder với thời gian chờ giới hạn; nếu không có kết quả thì dùng Photon reverse.
4. Hiển thị tên địa chỉ cạnh ghim, gồm số nhà khi nguồn có dữ liệu. Không thay tọa độ thật bằng tọa độ của địa chỉ lân cận được tra ra.
5. Nếu thiếu số nhà, nhắc bổ sung số nhà/cổng/ghi chú. Địa chỉ reverse được ghi là gần ghim vì độ chính xác phụ thuộc GPS và dữ liệu.
6. Chỉ tra lại khi bản đồ dừng; hủy tra cũ khi kéo tiếp. Cache nhỏ, có giới hạn; không tự đưa camera về mức zoom cũ sau mỗi lần kéo.

`AddressLocationPicker` được dùng chung cho hồ sơ khách hàng, địa chỉ trong giỏ hàng, hồ sơ quán và form quản lý quán. Địa chỉ đầu tiên của khách được đặt mặc định; quán dùng địa chỉ trong `stores` làm điểm lấy hàng.

### Ngữ cảnh địa chỉ nhận hàng dùng chung ở tài khoản Khách hàng

- `CustomerSessionViewModel` (phạm vi `MainRouteContainerUser`, tách biệt theo Firebase UID và xóa sạch khi đăng xuất/đổi tài khoản) tách rạch ròi 3 nguồn vị trí: **địa chỉ đang chọn cho phiên** (`sessionAddress`), **địa chỉ mặc định tài khoản** (`defaultAddress`) và **GPS thiết bị** (`deviceGps`).
- Cập nhật GPS nền không bao giờ tự ghi đè địa chỉ phiên mà khách đã chọn; chọn địa chỉ một lần/tạm thời không tự đổi địa chỉ mặc định của tài khoản; đổi địa chỉ không sửa snapshot địa chỉ của đơn đã đặt.
- Địa chỉ phiên được dùng chung xuyên suốt Trang chủ, Tất cả quán (`all_restaurants`), Tìm kiếm có bộ lọc, Chi tiết quán, Giỏ hàng/Checkout (kiểm tra phạm vi giao `≤ 25 km` và hỏi trước khi xóa giỏ) và Đã lưu (`favorites`).
- **Đặt hộ người khác (P2)**: trong màn Giỏ hàng/Checkout có tùy chọn nhập tên & SĐT người nhận riêng chỉ gắn vào snapshot đơn hàng hiện tại, không thay đổi hồ sơ người đặt và không chia sẻ quyền truy cập tài khoản/lịch sử đơn.
- **Đặt lại đơn cũ (`POST /orders/{id}/reorder-preview`)**: luôn kiểm tra lại trạng thái mở cửa hiện tại của quán, giá món mới nhất, món tạm ngưng/hết và tùy chọn bắt buộc trước khi đưa món hợp lệ vào Giỏ hàng để khách rà soát — không tự đặt đơn mù một chạm.

## 3. Nhà hàng quản lý món, tùy chọn, giờ mở cửa và nhân sự

- `RestaurantStoreRepository.ensureStore()` thử lấy `stores/mine`; chỉ tự tạo quán khi API trả 404, không coi mọi lỗi mạng là quán chưa tồn tại. `GET /stores/mine` trả kèm trạng thái vận hành thực tế (`operationalStatus`: `OPEN`/`PAUSED`/`CLOSED_MANUAL`/`OUTSIDE_HOURS`/`BREAK`/`ADMIN_LOCKED`), bộ quyền chi tiết `capabilities` (`canManageOrders`, `canManageMenu`, `canViewFinance`, `canManageStaff`, `canManageStore`) và các bộ đếm cảnh báo vận hành.
- Ảnh đại diện, ảnh bìa, ảnh món upload lên Cloudinary trước; URL trả về được lưu qua API.
- Quản lý món dùng `dishes`, ràng buộc quyền `canManageMenu` trên backend, hỗ trợ lọc `Đang bán / Hết món / Đã ẩn`, tạm ngừng `30m`/`end_of_day` (`paused_until`), ẩn mềm (`is_hidden`), nhân bản món kèm Size/Topping (`POST /dishes/{id}/duplicate`), cập nhật hàng loạt (`POST /dishes/bulk`), chống lưu trùng bằng `idempotencyKey` và hiển thị cảnh báo thay đổi giá chỉ áp dụng cho báo giá/đơn mới.
- Quản lý tùy chọn món (`GET/POST/PUT/DELETE dishes/{id}/option-groups` và tích hợp trực tiếp trong màn chi tiết món): nhóm bắt buộc/tùy chọn, số lựa chọn tối thiểu/tối đa (`min_select`, `max_select`), phụ thu từng tùy chọn và trạng thái còn/hết bán.
- Giờ hoạt động & tạm ngừng nhận đơn (`StoreHoursService`, `GET/PUT stores/mine/hours`, `POST stores/mine/pause`): hỗ trợ lịch tuần 7 ngày (`store_opening_hours` gồm `is_closed`, khung nghỉ giữa ca `break_start`–`break_end`), tạm nghỉ nhanh `15m`/`30m`/`60m`/`end_of_day`/`resume` (chặn đơn giao ngay mới ở cả đặt thường & AI, không hủy đơn đang làm, không vượt quyền khóa Admin hay lịch bán). Nhân sự quán quản lý qua `GET/POST/DELETE stores/mine/staff` với phân quyền chi tiết theo năng lực và chặn tự nâng quyền.
- Quy trình nhận đơn → chuẩn bị → bàn giao tài xế trên tài khoản Nhà hàng: 5 tab thống nhất (**Tổng quan · Đơn hàng · Thực đơn · Tài chính · Quản lý**), chọn thời gian chuẩn bị `15/20/30` phút khi nhận đơn (`prep_minutes`, `estimated_ready_at`), chỉnh giờ chuẩn bị có ghi nhật ký (`PATCH /orders/{id}/prep-time`), và xác nhận bàn giao đúng tài xế (`POST /orders/{id}/handover` với `handover_code` tách biệt hoàn toàn khỏi OTP khách và không tự đánh dấu hoàn tất giao khách).

## 4. Đặt hàng, tùy chọn món, chống trùng đơn và voucher (đồng nhất Đặt thường & AI)

1. Giỏ hàng trên Android được lưu bền vững cục bộ theo từng tài khoản (`SqliteCartPersistenceStore`, khóa băm `SHA-256(uid)`), cách ly tuyệt đối khi đăng xuất/đổi tài khoản, giữ quy tắc 1 nhà hàng/đơn (hỏi xác nhận trước khi đổi quán) và kiểm tra lại giá/món/quán khi khôi phục (`revalidationSeq` chống kết quả cũ ghi đè). Cùng một món nhưng khác tập tùy chọn tạo thành các dòng giỏ riêng biệt (`lineKey`).
2. Cả luồng đặt thường (`POST orders` qua `OrderDomainService`) và đặt qua AI (`AiOrderDraftService`) dùng chung quy tắc kiểm chứng trạng thái mở cửa quán, giờ hẹn giao (`scheduled_for` theo múi giờ `+07:00`, trước 30 phút–72 giờ, nằm trong giờ mở cửa & ngoài giờ nghỉ), tồn kho món, tùy chọn thuộc đúng món, phí giao theo km và voucher.
3. Chống tạo đơn trùng (`order_idempotency` có `UNIQUE(user_id, idempotency_key)` + `payload_hash` SHA-256): gửi lại cùng khóa và cùng nội dung trả về đúng đơn đã tạo; cùng khóa nhưng khác nội dung bị từ chối `409 IDEMPOTENCY_PAYLOAD_MISMATCH`. Android giữ nguyên `idempotencyKey` khi timeout mạng và chỉ xóa giỏ sau khi xác nhận tạo đơn thành công.
4. Nếu giá món hoặc tổng thanh toán thay đổi so với `expectedUnitPrice`/`expectedTotal` lúc khách xem giỏ, server trả `409 PRICE_CHANGED` để khách xác nhận lại.
5. Trong một transaction có khóa hàng (`FOR UPDATE`), server tạo `orders`, snapshot `order_items` + `order_item_options`, `order_vouchers` (`voucher_state = 'applied'`), `order_status_logs`, `deliveries`, `payments` và tăng `vouchers.used_count` an toàn (chống vượt `usage_limit` ở lượt cuối). Với đơn `payos` (`pending_payment`), hệ thống chưa báo đơn mới cho nhà hàng cho tới khi thanh toán được xác nhận.

## 5. Máy trạng thái đơn hàng, hẹn giờ giao và giao hàng

```mermaid
flowchart LR
    Online[pending_payment / PayOS] -->|Webhook thanh toán hợp lệ| Pending[pending]
    COD[Đặt COD] --> Pending
    Pending -->|Quán nhận chuẩn bị| Processing[processing]
    Processing -->|Món sẵn sàng bàn giao| Accepted[accepted]
    Accepted -->|Shipper nhận & lấy món| Shipping[shipping]
    Shipping -->|Giao xong / xác thực OTP| Completed[completed]
    Online -->|Khách/Quán/Admin hủy| Cancelled[cancelled]
    Pending -->|Khách/Quán/Admin hủy| Cancelled
    Processing -->|Quán/Admin hủy| Cancelled
```

- `OrderLifecycleService` áp dụng bộ quy tắc chuyển trạng thái dùng chung trong transaction có khóa hàng `SELECT ... FOR UPDATE`:
  - Chặn nhảy bước trái quy tắc (`INVALID_STATE_TRANSITION`), chặn khách hủy đơn đang chế biến/đang giao/đã hoàn tất, chặn quán sửa đơn quán khác, chặn shipper cập nhật đơn không thuộc mình.
  - Chặn đơn online (`payos`) chưa `paid` đi vào `processing`/`accepted`/`shipping`/`completed` (`ONLINE_PAYMENT_UNPAID`).
  - Thao tác lặp cùng trạng thái đích trả kết quả an toàn (`idempotent: true`), không cộng lặp `completed_trips` hoặc bút toán tiền.
  - Admin can thiệp trái luồng thông thường bắt buộc có lý do (`reason`) và tự động lưu nhật ký kiểm toán (`order_status_logs` + `activity_logs`).
- **Đơn hẹn giờ (`orders.scheduled_for`)**: chưa đưa vào `GET orders/available` hay cho `acceptDelivery` khi chưa tới cửa sổ chuẩn bị/điều phối (`scheduled_for - (avg_prep_minutes + 20 phút)`). Tác vụ nền idempotent `backenddd/tools/dispatch-scheduled-orders.php` nhắc quán chuẩn bị (`prep_reminded_at`), mở điều phối đúng giờ (`dispatch_opened_at`) và cảnh báo nếu quán đóng đột xuất.
- **Giao hàng, GPS & OTP**: Shipper tiết lưu cập nhật GPS (tối thiểu 8 giây hoặc dịch chuyển ≥ 10m, kèm `updatedAt`) và tự ngắt khi không còn đơn đang giao. Tuyến OSRM có cache + timeout 3,5 giây + fallback đường thẳng, không bao giờ tự sửa `orders.delivery_fee` đã chốt. Đơn giá trị cao hoặc có yêu cầu xác thực dùng mã OTP giao hàng 6 số băm HMAC (`POST/PATCH deliveries/{orderId}/otp`, giới hạn 5 lần thử, hết hạn 6 giờ, không ghi lộ OTP vào log).

## 6. Sổ cái thu nhập shipper, tiền thu hộ COD và đối soát

- Hệ thống tách bạch rõ trên API (`GET drivers/me/ledger`, `POST drivers/reconcile`) và màn hình `ShipperEarningsScreen`:
  1. **Phí giao khách trả (`orders.delivery_fee`)**: tổng phí ship trên đơn hoàn tất theo `completedAt` (giữ tương thích thống kê biểu đồ).
  2. **Thu nhập ròng tài xế (`driver_net_earning`)**: phần phí giao thực nhận của shipper (mặc định 85% phí giao), ghi vào `driver_ledger_entries` với ràng buộc `UNIQUE(order_id, entry_type)`.
  3. **Tiền mặt thu hộ COD (`cod_collected` / `driver_payable`)**: khoản tiền mặt shipper thu từ khách và phải nộp về sàn — **không phải thu nhập của shipper**.
  4. **Đối soát theo kỳ (`settlement_periods`)**: theo dõi các khoản đã tất toán (`settled`) và chưa tất toán (`unsettled`) kèm điều chỉnh kiểm toán của Admin.

## 7. PayOS, hủy đơn và hoàn tiền có kiểm soát

1. Đơn online bắt đầu ở `pending_payment` kèm bản ghi `payments (status = 'pending')`.
2. `POST payments/create-link`: nếu đơn đã có link PayOS còn hiệu lực (< 25 phút), hệ thống tái sử dụng lại link/QR hiện có (`reused: true`) khi khách rời màn hình rồi quay lại thay vì tạo link trùng.
3. Webhook `/payos/webhook` (`PaymentRefundService::handlePayosWebhook`):
   - Xác minh chữ ký HMAC với checksum key, khóa hàng theo thứ tự cố định `orders -> payments` (`FOR UPDATE`), chống xử lý lặp qua `payment_webhook_events`, đối chiếu khớp số tiền `amount`.
   - **An toàn khi webhook đến muộn sau khi đơn đã hủy**: tuyệt đối **không tự động mở lại đơn đã hủy**; hệ thống ghi nhận `payments.status = 'paid'` và tự động mở yêu cầu hoàn tiền cần đối soát (`refund_requests`, lý do `late_webhook_after_cancel`) kèm thông báo cho khách và Admin.
4. **Phân biệt hủy đơn và hoàn tiền**:
   - Hủy đơn chưa hoàn tất hoàn lại đúng 1 lần lượt dùng voucher (`order_vouchers.voucher_state = 'restored'`) và tồn kho món; đơn đã `completed` không hoàn lại lượt voucher.
   - Hủy đơn đã thanh toán online tạo bản ghi `refund_requests (status = 'pending')`, **không tự gán `payment_status = 'refunded'`**. Chỉ khi Admin xử lý hoàn tiền và nhập mã tham chiếu giao dịch hoàn thực tế (`refundReference`) kèm ghi chú trên `AdminPaymentScreen` (`PATCH refund-requests/{id}`), trạng thái mới chuyển sang `refunded` và lưu lịch sử `refund_request_logs`.

## 8. Chat, ảnh và thông báo

- Nội dung và ảnh chat: Cloudinary URL + MySQL `messages`; thành viên trong `conversation_participants`.
- Nhánh RTDB typing chỉ là dữ liệu tạm. Nội dung tin nhắn không được chuyển lại Firestore.
- Client polling lấy hội thoại và tin nhắn; API có cập nhật đã đọc.
- PHP lưu notification vào MySQL, tìm token thiết bị, lấy OAuth access token bằng service account rồi gửi FCM HTTP v1.
- Android đồng bộ token sau đăng nhập và trong `onNewToken`; quyền thông báo cần được cho phép trên các phiên bản Android có yêu cầu.

## 9. Quản trị tài chính Admin, đối soát Nhà hàng và đánh giá món ăn

- **Quản trị tài chính nền tảng (`AdminAnalyticsViewModel`, `AdminDashboardContent`, `AdminFinanceService`)**:
  - Tổng hợp trực tiếp từ máy chủ theo múi giờ `+07:00` qua `GET /admin/finance/summary` và `GET /admin/finance/daily` (tổng chuỗi ngày luôn bằng đúng tổng kỳ trên mọi bộ lọc `Ngày/Tuần/Tháng/Tùy chọn`, `storeId`, `COD/PayOS`, `unsettled/settled`).
  - **Không gọi `Order.totalPrice` là doanh thu FoodHub**: tách riêng 5 nhóm chỉ số gồm (1) Quy mô giao dịch (`itemsGrossVnd`, `completedOrderValueVnd` — "Tổng giá trị đơn hoàn tất"), (2) Thu nhập phí ròng FoodHub (`merchantCommission + customerServiceFee + deliverySpread - feeReversals`, không cộng trùng phí ship), (3) Chi phí biến đổi (`platformPromoCost`, `knownPaymentProcessingCost` tách rõ trạng thái `unknown`, thưởng shipper, bồi hoàn sàn chịu), (4) Lãi đóng góp tạm tính vs Lãi đóng góp chốt + cảnh báo đơn lịch sử `legacy_unallocated` (không gọi là lợi nhuận ròng), và (5) Công nợ phải trả quán/shipper, phải thu COD từ shipper và dòng tiền thực thu/thực chi.
  - Quản lý phiên bản chính sách phí (`fee_policy_versions`), thỏa thuận hoa hồng riêng theo quán (`store_commission_agreements`), đối soát/chi trả nhà hàng (`AdminPaymentScreen` Tab Đối soát Quán), đối soát COD/thù lao shipper chống ghi trùng (`Tab Công nợ Shipper`) và xuất báo cáo CSV UTF-8 BOM. Xem chi tiết tại `docs/FINANCIAL_MODEL.md`.
- **Minh bạch tài chính Nhà hàng (`RestaurantRevenueDetailScreen`, `GET /stores/mine/finance`)**:
  - Hiển thị rõ tỷ lệ hoa hồng đang áp dụng, tổng tiền bán món trước giảm, khuyến mãi quán tự tài trợ, hoa hồng FoodHub, tiền thực nhận ròng, số tiền đã chi trả, số dư chờ thanh toán và kênh gửi yêu cầu kiểm tra chênh lệch (`POST /stores/mine/settlement-inquiries`).
- **Đánh giá món ăn sau khi nhận hàng thành công & điểm sao trung bình cửa hàng (`DishDetailScreen`, `OrderDetailScreen`, `ReviewFavoriteService`)**:
  - Chỉ khách hàng đã đặt và nhận món thành công (`orders.status = 'completed'`, đúng chủ đơn và món có trong `order_items`) mới được gửi đánh giá cho món ăn đó (`UNIQUE(order_id, dish_id)`).
  - Điểm sao cửa hàng (`stores.rating_avg`, `stores.rating_count`) được tính bằng trung bình cộng chính xác của toàn bộ các đánh giá hiển thị thuộc cửa hàng đó để người mua tham khảo trên Trang chủ, Chi tiết quán và Chi tiết món.
- **Hồ sơ admin**: đọc email từ API; form sửa tên/số điện thoại, upload avatar lên Cloudinary; đăng xuất có xác nhận.

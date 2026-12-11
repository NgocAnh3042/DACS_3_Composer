# Checklist Test Thủ Công App Android (`renderDebug`)

- **Build Variant:** Trong Android Studio → **Build Variants** → chọn **`renderDebug`** (trỏ tới `https://foodhub-spring-api.onrender.com/api/`).
- **Cảnh báo dữ liệu chung:** App và Web Laravel LIVE dùng **chung 1 database TiDB Cloud**. Mọi thao tác **tài chính, hoàn tiền, đối soát shipper, quyết toán quán** chỉ được thực hiện trên **tài khoản test / quán test / đơn hàng test**!

---

## Smoke Test nhanh bằng curl / Postman (trước khi mở App)

| Mục tiêu | Request | Kết quả mong đợi |
|---|---|---|
| Kiểm tra API & TiDB | `GET https://foodhub-spring-api.onrender.com/api` | `200 OK` |
| Kiểm tra danh sách quán public | `GET https://foodhub-spring-api.onrender.com/api/stores` | `200 OK`, trả mảng `data` |
| Kiểm tra xác thực token | `GET https://foodhub-spring-api.onrender.com/api/users/me` (Header `Authorization: Bearer <ID_TOKEN>`) | `200 OK`, trả đúng `role` & thông tin user |

---

## Phần A — Luồng lõi (Chạy trước tiên)

### Khách hàng (`customer`)
| STT | Màn hình / Luồng | Thao tác | Endpoint tương ứng | Kết quả mong đợi |
|---|---|---|---|---|
| 1 | Đăng nhập / Đăng ký | Đăng nhập Google hoặc Email/Password | `GET/POST /api/users/me` | Vào trang chủ, không báo lỗi role |
| 2 | Trang chủ & Chi tiết quán | Xem quán, tìm kiếm, xem món + topping | `GET /api/categories`, `GET /api/stores`, `GET /api/dishes`, `GET /api/dishes/{id}` | Hiện đúng giá, `isOpen`, nhóm option |
| 3 | Địa chỉ & Báo giá | Chọn/thêm địa chỉ trên bản đồ, áp voucher | `GET/POST /api/addresses`, `POST /api/orders/quote` | Tính đúng `subtotal`, `shippingFee`, `serviceFee`, `discountAmount` |
| 4 | Đặt đơn COD | Đặt 1 đơn tiền mặt tại quán test | `POST /api/orders` | Tạo đơn `PENDING`, trừ tồn kho/voucher |
| 5 | Đặt đơn PayOS | Chọn thanh toán PayOS, mở link, thanh toán/hủy thử | `POST /api/payments/create-link`, `GET /api/orders/{id}` | Mở được checkout PayOS và cập nhật trạng thái |

---

## Phần B — Kiểm thử theo từng vai trò (Giai đoạn 1 → 4)

### 1. Vai trò Khách hàng (`customer`)
- **Giai đoạn 1:**
  - Yêu thích quán (`GET/POST /api/favorites`, `DELETE /api/favorites/{storeId}`): thêm/bỏ tim đồng bộ khi reload.
  - Đánh giá đơn & từng món (`POST /api/reviews`, `GET/POST /api/dishes/{id}/reviews`): đơn `completed` hiện nút đánh giá, gửi sao/ảnh thành công.
  - Khiếu nại (`GET/POST /api/complaints`): gửi khiếu nại đơn, xem lại danh sách.
  - Lịch sử tìm kiếm & Gợi ý cá nhân hóa (`GET/POST/DELETE /api/search/history`, `GET /api/recommendations/personalized`, `GET/PATCH /api/recommendations/preferences`).
  - Thông báo đẩy (`POST /api/device-tokens`, `POST /api/notifications/test`, `POST /api/device-tokens/unregister`): bấm nút test push nhận được thông báo.
- **Nhiệm vụ 2 (Đặt lại đơn):**
  - Vào chi tiết đơn cũ → bấm **Đặt lại** (`GET/POST /api/orders/{id}/reorder-preview`): cảnh báo nếu có món hết/tăng giá, món còn bán thêm lại đúng giỏ.
- **Giai đoạn 4 (Trợ lý AI & Vision):**
  - Cài đặt cá nhân hóa AI (`GET/PUT /api/ai/preferences`, `PUT /api/ai/preferences/consent`, `DELETE /api/ai/preferences/{field}`).
  - Chat gợi ý món theo ngân sách (`POST /api/ai/meal-advisor`): trả lời tự nhiên, món gợi ý đúng thực đơn thật.
  - Tìm món qua ảnh (`POST /api/ai/meal-advisor` kèm `imageUrl`): trả `visionAnalysis` + các món tương đồng; nếu chưa cấu hình key hoặc model lỗi vẫn fallback sang text mượt, không crash.
  - Đặt đơn qua hội thoại AI (`POST/PATCH /api/ai/order-drafts`, `/quote`, `/confirm`): hiện conflict nếu khác quán, tạo đơn thật khi xác nhận.
  - Đánh giá câu trả lời AI (`POST /api/ai/feedback`): gửi like/dislike, gửi trùng trả `409`.

### 2. Vai trò Chủ quán (`seller`)
- **Giai đoạn 2:**
  - Danh mục & Tùy chọn món (`GET /api/platform-categories`, `GET/PUT/POST /api/dishes/{id}/option-groups`).
  - Nhân bản & cập nhật hàng loạt món (`POST /api/dishes/{id}/duplicate`, `POST /api/dishes/bulk`).
  - Giờ mở cửa, tạm nghỉ 30 phút, nhân viên & voucher quán (`GET/PUT /api/stores/mine/hours`, `POST /api/stores/mine/pause`, `GET/POST/DELETE /api/stores/mine/staff`, `GET/POST/PATCH/DELETE /api/stores/mine/vouchers`).
- **Nhiệm vụ 2 (Vận hành đơn & Copilot):**
  - Cập nhật thời gian chuẩn bị khi đơn `processing` (`PATCH /api/orders/{id}/prep-time`).
  - Xác nhận bàn giao túi cho tài xế (`POST /api/orders/{id}/handover`).
  - Xem Merchant Copilot & phản hồi đánh giá (`GET /api/stores/mine/copilot`, `POST /api/stores/mine/copilot/reply-draft`, `POST /api/reviews/{id}/reply`).
- **Giai đoạn 3 *(chỉ test trên quán test)*:**
  - Xem tài chính & đối soát quán (`GET /api/stores/mine/finance`, `GET /api/stores/mine/settlements`, `POST /api/stores/mine/settlement-inquiries`).

### 3. Vai trò Shipper (`driver`)
- **Luồng nhận & giao đơn:**
  - Bật sẵn sàng (`PATCH /api/drivers/me`), nhận đơn (`POST /api/deliveries/{orderId}/accept`), cập nhật trạng thái `shipping` → `completed`.
- **Giai đoạn 3 *(chỉ test trên đơn test)*:**
  - Cấp mã OTP giao hàng & gửi ảnh POD (`POST /api/deliveries/{orderId}/otp`, `POST /api/deliveries/{orderId}/proof`).
  - Xem sổ cái thu nhập shipper (`GET /api/drivers/me/ledger`).

### 4. Vai trò Quản trị viên (`admin`)
- **Giai đoạn 1 & 2:**
  - Xử lý khiếu nại (`GET/PATCH /api/complaints/{id}`), kiểm duyệt đánh giá (`PATCH /api/reviews/{id}`), quản lý danh mục nền tảng (`POST/PATCH/DELETE /api/platform-categories`).
- **Giai đoạn 3 *(chỉ test trên dữ liệu test — tuyệt đối không sửa policy đang live nếu không chủ đích)*:**
  - Yêu cầu hoàn tiền (`GET/POST/PATCH /api/refund-requests`).
  - Đối soát tài xế (`GET /api/drivers/ledger`, `POST /api/drivers/reconcile`).
  - Báo cáo tài chính tổng quan, theo ngày, xuất CSV, chi tiết đơn (`GET /api/admin/finance/summary`, `daily`, `export-csv`, `orders/{id}`).
  - Chính sách phí, thỏa thuận hoa hồng, kỳ quyết toán & chi trả quán (`GET/POST /api/admin/fee-policies`, `stores/{id}/commission-agreements`, `admin/merchant-settlements`).
- **Giai đoạn 4:**
  - Xem báo cáo chất lượng AI (`GET /api/ai/metrics?days=7`).

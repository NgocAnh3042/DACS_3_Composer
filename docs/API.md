# API hiện tại

`POST ai/meal-advisor` hỗ trợ duyệt toàn bộ thực đơn đang bán bằng các trang 8 món sắp theo ID tăng dần. `data.kind=page`, `hasMore` và `menuCursor` mô tả vị trí tiếp theo theo quán, giới hạn tiền món và ID cuối. Khi tiếp tục, Android gửi lại cursor trong phần tử cuối của `history`; mỗi lượt nhận tối đa 8 ID. Có thể gửi `answer` (tối đa 700 ký tự) bên cạnh câu hỏi và ID để giữ ngữ cảnh bốn lượt. Client cũ vẫn gửi câu hỏi và ID để khôi phục trang từ lịch sử gần nhất. Các đề xuất riêng lẻ giữ tối đa 3 thẻ. `kind=meal` là một bữa cùng quán, tổng tiền được tính trên giá hiện tại và phí giao chỉ tính một lần.

Từ 19/11/2026, `POST ai/meal-advisor` nhận thêm `history` tùy chọn, tối đa bốn phần tử theo thứ tự cũ tới mới. Mỗi phần tử có `question` (tối đa 500 ký tự) và `dishIds` (tối đa ba ID chuỗi theo thứ tự hiển thị). Tin nhắn tiếp theo dùng các ID này để tra lại giá/quán/mô tả hiện hành. Trường `data.message` chứa câu trả lời và `data.recommendations` chứa các thẻ món mở được. Ứng dụng cũ có thể bỏ qua lịch sử.

**Tối ưu Alwaysdata 16/11/2026:** `POST ai/meal-advisor` cho customer/admin active, Firebase Bearer token. Giữ payload `message`, `budget`, `budgetScope` (`food`/`total`) và tối đa ba thẻ món thật. Giữ Gemini 4 Hydrogen theo người dùng; một lượt model chọn ID, bộ lọc đơn giản trả ngay, cache riêng tài khoản 5 phút, ngắt chờ Google sau 5,5 giây và dùng kết quả lọc có thông báo rõ. Thêm source/cacheHit/geminiMs/elapsedMs/fallbackReason, tương thích APK hiện tại. Google còn có lúc trả 429/timeout; không coi bộ lọc là câu trả lời Gemini. Xem [AI_MEAL_ADVISOR.md](AI_MEAL_ADVISOR.md).

Nguồn: `backenddd/api/index.php`, đối chiếu ngày 12/11/2026. Đây là danh mục implementation hiện có, không phải đặc tả của toàn bộ PRD.

Cập nhật ngày 14/11/2026: endpoint/JSON giữ nguyên, **host đã chuyển sang Alwaysdata**, backend dùng `food_delivery_app` trên TiDB Cloud qua PDO MySQL/TLS. PayOS confirm-webhook đã xác nhận URL mới; mã Android đã đổi BASE_URL. App đã cài trước đó cần build/cài lại. Xem ALWAYSDATA và SESSION_HANDOFF.

## 1. Địa chỉ và xác thực

- Android hiện cấu hình: `https://chinh.alwaysdata.net/food-delivery-api/api/`.
- Thay đổi base URL tại `FoodHubClient.BASE_URL`, không sửa rải rác trong từng màn hình.
- Mọi route nghiệp vụ đi qua xác minh Firebase ID token: chữ ký RS256, `kid`, `aud`, `iss`, `sub`, `exp`, `iat`.
- Header: `Authorization: Bearer <Firebase ID token>` và `Accept: application/json`.
- `GET /` là health check không cần đăng nhập. `OPTIONS` xử lý preflight. `POST /payos/webhook` dùng chữ ký PayOS thay Bearer token.

Không gửi token hoặc các khóa dịch vụ vào nội dung tài liệu, issue hay log chia sẻ.

### PHP built-in server local

Khi chạy `php -S 0.0.0.0:8080 -t backenddd backenddd/router.php`, Android dùng base URL `/api/`. Router local đổi URI này sang dạng `/food-delivery-api/api/` trước khi gọi `api/index.php`, vì bộ tách route PHP hiện tại cần tiền tố đó. Apache/Alwaysdata giữ URL `/food-delivery-api/api/` trực tiếp. `OPTIONS` trả 204 trước bước tách route nên chỉ chứng minh router/preflight phản hồi, không chứng minh endpoint nghiệp vụ đã được phân giải đúng.

## 2. Dạng phản hồi

| Tình huống | Dạng thường gặp |
| --- | --- |
| Danh sách | `{"data": [...]}` |
| Một đối tượng | `{"data": {...}}` |
| Tạo mới | `{"id": "123"}`; một số route có thêm `data` |
| Cập nhật/xóa | `{"ok": true}` |
| Lỗi chuẩn hóa | `{"error": "...", "code": "ERROR_CODE", "message": "Thông báo tiếng Việt", "details": {...}}` kèm HTTP status |
| Tạo checkout | Trả `checkoutUrl`, `paymentLinkId`, `qrCode`, `reused` trực tiếp |

`FoodHubClient.list/get/create/update/delete` chuyển các cấu trúc này sang model. Tạo checkout dùng response riêng, không giả định mọi POST đều có cùng dạng.

## 3. Endpoint

Các đường dẫn dưới đây nối sau base `/api/`. Quyền chi tiết nằm ở từng nhánh router; kiểm tra mã nếu thay đổi hành vi.

| Method | Route | Công dụng / phạm vi hiện có |
| --- | --- | --- |
| GET | `/` | Health check và kết nối DB |
| GET | `users/me` | Hồ sơ tài khoản đang đăng nhập |
| POST/PUT/PATCH | `users/me` | Tạo/đồng bộ hồ sơ; khi tạo chỉ nhận role đăng ký thường |
| GET | `users` | Danh sách tài khoản, yêu cầu admin |
| GET | `users/{firebaseUid}` | Admin hoặc người có quan hệ hội thoại theo kiểm tra trong router |
| PATCH | `users/{firebaseUid}` | Admin sửa hồ sơ, vai trò hoặc trạng thái |
| DELETE | `users/{firebaseUid}` | Admin xóa mềm / đình chỉ hồ sơ MySQL |
| GET | `addresses` | Địa chỉ của tài khoản hiện tại |
| POST | `addresses` | Thêm địa chỉ |
| PUT/PATCH | `addresses/{id}` | Sửa địa chỉ thuộc tài khoản |
| DELETE | `addresses/{id}` | Xóa địa chỉ thuộc tài khoản |
| GET | `stores` | Danh sách quán đang hoạt động kèm `operationalStatus`, `operationalStatusLabel`, `isAcceptingImmediate`, `closedUntil`; hỗ trợ lọc tùy chọn `q`, `onlyOpen`, `minRating`, `maxDistanceKm`, `sort` (`recommended`/`nearest`/`rating`), `lat`, `lng` |
| GET | `stores/{id}` | Chi tiết quán kèm `operationalStatus`, `operationalStatusLabel`, `isAcceptingImmediate` và `weeklyHours` |
| GET | `stores/mine` | Quán của chủ/nhân viên hiện tại (gồm `weeklyHours`, `closedUntil`, `closureReason`, `avgPrepMinutes`, `isOpen`) |
| POST | `stores/mine` | Tạo merchant/quán khi chưa có; xem kiểm tra role trong router |
| PUT/PATCH | `stores/mine` | Cập nhật quán sở hữu, ảnh, liên hệ, giờ, tạm nghỉ và tọa độ |
| GET/PUT | `stores/mine/hours` | Xem và cập nhật lịch mở cửa 7 ngày trong tuần (`store_opening_hours`), giờ nghỉ trưa và tạm đóng cửa |
| GET/POST/DELETE | `stores/mine/staff` | Chủ quán/admin xem, thêm/sửa quyền (`owner`/`manager`/`staff`) và gỡ nhân sự quán (`store_staff`) |
| GET | `dishes` | Danh sách món đang bán kèm `hasRequiredOptions`, `restaurantName`, `restaurantOpen`; hỗ trợ lọc tùy chọn `restaurantId`, `category`, `q`, `minPrice`, `maxPrice`, `onlyOpen`, `minRating`, `sort` (`recommended`/`price_asc`/`price_desc`/`rating`) |
| GET | `dishes/{id}` | Chi tiết món kèm đầy đủ nhóm tùy chọn (`optionGroups`) |
| GET | `dishes?restaurantId={id}&includeUnavailable=1` | Chủ quán/nhân viên/admin xem cả món không bán |
| POST | `dishes` | Chủ quán/nhân viên có quyền/admin thêm món vào quán được phép |
| PUT/PATCH | `dishes/{id}` | Chủ quán/nhân viên có quyền/admin sửa món, tồn kho (`stockQuantity`) |
| DELETE | `dishes/{id}` | Xóa mềm món của quán được phép |
| GET/POST/PUT/DELETE | `dishes/{id}/option-groups` | Quản lý nhóm tùy chọn món (size/topping, bắt buộc/tùy chọn, `minSelect`/`maxSelect`, phụ thu, còn/hết bán) |
| GET | `promotions` hoặc `vouchers` | Admin xem toàn bộ; người khác xem voucher đang hiệu lực |
| POST | `promotions` hoặc `vouchers` | Admin tạo voucher |
| PATCH | `promotions/{id}` hoặc `vouchers/{id}` | Hiện xử lý bật/tắt bằng `status` |
| DELETE | `promotions/{id}` hoặc `vouchers/{id}` | Admin xóa voucher; chịu ràng buộc FK |
| GET | `orders` | Lọc theo tài khoản: khách sở hữu, quán sở hữu/nhân sự, driver nhận; admin xem toàn bộ (trả kèm snapshot tùy chọn, `scheduledFor`, `refundStatus`, `requiresDeliveryOtp`) |
| GET | `orders/{id}` | Một đơn trong phạm vi quyền |
| GET | `orders/available` | Driver xem danh sách đơn `accepted` chưa có người nhận để tự chọn giao: trả kèm `driverEarning` (tiền shipper thực nhận), `distanceKm` (km quán → khách), `estimatedMinutes`, `paymentMethod`/`isPaid` (COD vs chuyển khoản), `restaurantAddress` và tọa độ quán/khách để vẽ bản đồ ① → ② |
| POST | `orders` | Customer tạo đơn đồng nhất quy tắc với AI (`idempotencyKey` chống trùng đơn, kiểm chứng giờ mở cửa/hẹn giờ `scheduledFor`, tùy chọn món, giá món `expectedTotal`/`expectedUnitPrice`, tồn kho, phí giao theo km và voucher `FOR UPDATE`) |
| PATCH | `orders/{id}` | Máy trạng thái đơn dùng chung (`OrderLifecycleService`): khóa hàng `FOR UPDATE`, chặn nhảy bước/chặn đơn PayOS chưa trả tiền, idempotent khi gửi lặp, yêu cầu `reason` + ghi log khi Admin can thiệp |
| GET/PATCH | `drivers/me` | Hồ sơ hoạt động, phương tiện và điểm đánh giá riêng của shipper (`ratingAvg`, `ratingCount`) |
| GET | `drivers/me/ledger` | Sổ cái thu nhập ròng của shipper, tách riêng phí giao khách trả, tiền mặt thu hộ COD phải nộp, điều chỉnh và kỳ đối soát (`settlement_periods`) |
| POST | `drivers/reconcile` | Admin tạo kỳ đối soát / tất toán công nợ COD & thu nhập shipper hoặc ghi nhận bút toán điều chỉnh có lý do |
| POST | `deliveries/{orderId}/accept` | Driver `available` nhận đơn trong transaction có khóa hàng (chặn nhận trùng & chặn đơn hẹn giờ chưa tới khung điều phối) |
| POST/PATCH | `deliveries/{orderId}/otp` | Cấp mã OTP giao hàng 6 số (cho khách xem), xác thực mã OTP khi shipper giao xong (tối đa 5 lần, hết hạn 6h) hoặc override có lý do kiểm toán |
| POST | `payments/create-link` | Checkout PayOS cho đơn online của khách hiện tại (tái sử dụng link còn hiệu lực `< 25 phút` khi khách rời màn hình QR rồi quay lại) |
| GET | `payments` | Khách xem lịch sử thanh toán của mình; Admin xem toàn sàn kèm bộ lọc `status`, `method`, `dateFrom`, `dateTo`, `q` và thống kê đối soát |
| POST | `payments` | Nhánh lưu payment cũ; đọc kỹ implementation trước khi dùng cho một luồng mới |
| POST | `payos/webhook` | Callback gateway: xác minh HMAC, khóa hàng `orders -> payments`, chống xử lý lặp, kiểm chứng số tiền, **không tự mở lại đơn đã hủy** mà tạo `refund_requests` cần đối soát |
| GET/POST | `refund-requests` | Khách tạo/xem yêu cầu hoàn tiền cho đơn đã trả tiền của mình; Admin lọc và tra cứu toàn bộ yêu cầu hoàn tiền + lịch sử `logs` |
| PATCH | `refund-requests/{id}` | Admin duyệt/từ chối/đánh dấu hoàn tiền thành công (bắt buộc nhập mã tham chiếu `refundReference` và `note` khi đánh dấu `refunded`) |
| GET/POST | `complaints` | Khách gửi khiếu nại từ đơn của mình (chống gửi trùng `idempotencyKey`, tối đa 5 ảnh HTTPS/Cloudinary) và theo dõi tiến độ; Admin tìm kiếm/lọc toàn bộ khiếu nại |
| GET/PATCH | `complaints/{id}` | Chi tiết khiếu nại kèm lịch sử xử lý (`logs`); Admin phân công, phản hồi (đồng bộ sang chat hỗ trợ), giải quyết/đóng; Khách hoặc Admin mở lại theo quy tắc (7 ngày, tối đa 2 lần) |
| GET/POST/PATCH | `reviews` | Khách đánh giá đơn `completed` với **2 ô nhận xét tách biệt** (`storeRating` + `storeComment`/`comment` gửi Nhà hàng, `driverRating` + `driverComment` gửi Tài xế, kèm `dishRatings` từng món); hỗ trợ lọc tách biệt `GET /reviews?scope=driver` (chỉ số sao & nhận xét tài xế) vs `GET /reviews?restaurantId=...` / `?scope=restaurant` (chỉ số sao & nhận xét quán/món); tự động tính lại trung bình cộng `stores.rating_avg` và `drivers.rating_avg`; chủ quán phản hồi; Admin ẩn/hiện kiểm duyệt |
| GET/POST/PATCH | `dishes/{id}/reviews` | Kiểm tra điều kiện đánh giá món ăn (`canReview`, `eligibleOrders`) và gửi đánh giá từng món chỉ khi khách đã đặt & nhận món thành công (`orders.status='completed'`, `UNIQUE(order_id, dish_id)`), cập nhật `dishes.rating_avg` và trung bình cộng `stores.rating_avg` |
| POST | `orders/quote` | Báo giá chính thức từ server trước khi đặt đơn: trả về `itemsGrossVnd`, `shippingFeeVnd`, `serviceFeeVnd`, `discountVnd`, `voucherFundingSource`, `totalVnd` và `feePolicyCode` |
| GET/POST | `orders/{id}/reorder-preview` | Kiểm tra lại giá món, tùy chọn còn/hết, nhóm tùy chọn bắt buộc và trạng thái mở cửa hiện tại của quán từ đơn cũ trước khi đưa món hợp lệ vào Giỏ hàng để khách xác nhận |
| GET/POST/DELETE | `search/history`, `search/history/{id}` | Lưu, liệt kê, xóa 1 mục lịch sử hoặc xóa toàn bộ lịch sử tìm kiếm theo từng tài khoản (`user_search_history`) |
| GET | `notifications` | Danh sách thông báo của tài khoản kèm `orderId` (`related_order_id`) để mở thẳng chi tiết đơn khi chạm; hỗ trợ `PATCH notifications/{id}` và `PATCH notifications/read-all` |
| GET | `orders/{id}/finance` | Bảng phân bổ tài chính của đơn hàng theo phạm vi quyền (`customer`/`seller`/`driver`/`admin`; tự ẩn lãi đóng góp và chênh lệch phí giao nội bộ đối với đối tác) |
| POST | `stores/mine/pause` | Nhà hàng tạm ngừng nhận đơn (`preset`: `15m`, `30m`, `60m`, `end_of_day`, `resume`) kèm lý do tùy chọn; không hủy đơn đã nhận, chặn đơn giao ngay mới (cả Đặt thường & AI), tôn trọng lịch bán và trạng thái khóa của Admin |
| POST | `orders/{id}/handover` | Nhà hàng xác nhận bàn giao đơn cho tài xế đã phân công (`bagCount`, `handoverCode` phân biệt hoàn toàn với OTP khách, `checklist`); ghi nhận mốc thời gian/người thực hiện, idempotent và **không đánh dấu đơn đã giao tới khách** |
| PATCH | `orders/{id}/prep-time` | Nhà hàng điều chỉnh thời gian chuẩn bị (`prepMinutes` 5–120 phút) khi đơn đang ở `processing`, tính lại `estimatedReadyAt`, ghi nhật ký `order_status_logs` + `activity_logs` và không đổi phí/tổng tiền đơn |
| POST | `dishes/bulk`, `dishes/{id}/duplicate` | Cập nhật hàng loạt thực đơn (`available`, `pausePreset` `30m`/`end_of_day`/`clear`, `isHidden`, `category`, `sortOrders`) và nhân bản món kèm toàn bộ nhóm Size/Topping (bắt buộc quyền `canManageMenu`) |
| GET / GET / POST | `stores/mine/finance`, `stores/mine/settlements`, `stores/mine/settlement-inquiries` | Trang minh bạch tài chính của Nhà hàng (bắt buộc quyền `canViewFinance`; hỗ trợ lọc `?from=YYYY-MM-DD&to=YYYY-MM-DD` trả `todaySummary` và `periodSummary` dùng chung định nghĩa giữa Tổng quan và tab Tài chính): chính sách hoa hồng, tiền bán món gộp vs giảm giá quán chịu vs hoa hồng FoodHub vs thực nhận dự kiến, lịch sử chi trả và gửi yêu cầu kiểm tra chênh lệch |
| GET/POST | `admin/fee-policies`, `admin/fee-policies/{id}/activate` | Quản trị phiên bản chính sách phí toàn sàn (`BASELINE_NO_FEE`, `FH_STD_2026_V1`, ...) kèm ngày hiệu lực, khóa bất biến lịch sử và nhật ký kiểm toán |
| GET/POST | `admin/stores/{id}/commission-agreements`, `admin/commission-agreements/{id}/confirm` | Thỏa thuận hoa hồng riêng theo cửa hàng (chỉ khấu trừ khi đã xác nhận `status='active'`) |
| GET / PATCH | `admin/finance/summary`, `admin/finance/daily`, `admin/finance/orders/{id}`, `admin/finance/orders/{id}/payment-cost`, `admin/finance/export-csv` | Tổng hợp tài chính nền tảng phía server (tách rõ Tổng giá trị đơn hoàn tất vs Thu phí ròng FoodHub vs Chi phí biến đổi vs Lãi đóng góp tạm tính/chốt vs Công nợ & Dòng tiền), cập nhật phí cổng thanh toán thực tế và xuất CSV UTF-8 BOM |
| GET/POST | `admin/merchant-settlements`, `admin/merchant-settlements/{id}/payouts` | Lập/chốt kỳ đối soát nhà hàng (`closed_pending_payout`) và ghi nhận lệnh chi một phần/toàn phần/đảo giao dịch có `idempotencyKey` + `referenceCode` + khóa hàng `FOR UPDATE` |
| POST | `drivers/reconcile` | Ghi nhận nộp tiền mặt COD, chi trả thù lao, thưởng hỗ trợ hoặc đảo bút toán công nợ shipper chống ghi trùng (`UNIQUE(idempotency_key)` + `FOR UPDATE` + chặn nộp/chi vượt số dư) |
| GET/POST/DELETE | `favorites` | Khách xem danh sách quán yêu thích, thả tim hoặc bỏ yêu thích (`favorites/{storeId}`), trả kèm trạng thái hoạt động hiện tại của quán |
| GET/POST | `conversations` | Hội thoại và tạo hội thoại; admin có nhánh xem hội thoại hỗ trợ |
| GET | `conversations/{id}/messages` | Tin trong hội thoại, hiện giới hạn 50 bản ghi gần nhất |
| POST | `conversations/{id}/messages` | Gửi tin; payload `action=read` dùng đánh dấu đã đọc |
| GET | `notifications` | Hộp thư thông báo của người dùng |
| PATCH | `notifications/{id}` | Đọc một thông báo thuộc người dùng |
| PATCH | `notifications/read-all` | Đọc tất cả thông báo của người dùng |
| POST | `device-tokens` | Ghi/cập nhật token FCM của tài khoản |
| GET/POST | `activity_logs` | Nhật ký; phạm vi truy vấn tùy role/quán/actor |
| POST | `ai/meal-advisor` | Trợ lý FoodHub AI đa vai trò (tư vấn món, đặt món hội thoại, tra đơn, 45 chủ đề FAQ và phản hồi thân thiện `kind="out_of_scope"` khi câu hỏi ngoài phạm vi cho phép) |
| GET/POST/PATCH/DELETE | `ai/order-drafts*` | Quản lý giỏ nháp AI, đặt lại đơn cũ, gợi ý món kèm voucher, hẹn giờ giao và xác nhận báo giá an toàn |
| GET/PUT/DELETE | `ai/preferences*` | Hồ sơ cá nhân hóa khẩu vị/xưng hô và quản lý đồng ý (consent) |
| POST / GET | `ai/feedback`, `ai/metrics` | Gửi đánh giá câu trả lời AI và xem thống kê chất lượng (yêu cầu admin) |
| GET/POST/PATCH/DELETE | `search/history`, `recommendations/*` | Lưu lịch sử tìm kiếm và lấy danh sách món gợi ý cá nhân hóa |

Không có endpoint CRUD cho giỏ hàng server (`carts/cart_items/cart_item_options`) do ứng dụng đã chuẩn hóa phương án lưu giỏ cục bộ bền vững theo tài khoản (`SqliteCartPersistenceStore`).

## 4. Các payload cần nhớ

### Địa chỉ

```json
{
  "name": "Tên người nhận",
  "phone": "Số điện thoại",
  "address": "Số nhà, tên đường, khu vực đã chọn",
  "latitude": 16.0264674,
  "longitude": 108.24489,
  "isDefault": true
}
```

API còn nhận một số alias `receiverName/receiverPhone`. Địa chỉ và ghi chú trong các form hiện được ghép vào `address_line`; không giả định `addressDetail` có cột lưu riêng.

### Tạo đơn

Các trường chính: `restaurantId`, `items[{dishId,quantity}]`, `customerName`, `customerPhone`, `customerAddress`, `customerLat`, `customerLng`, `paymentMethod`, `appliedPromotionId` nếu có.

Server dùng DB/cấu hình để tính lại đơn giá, tổng món, phí giao và mức giảm. Client không có quyền xác nhận đã trả tiền chỉ bằng một trường boolean.

### Trạng thái

```json
{"status": "SHIPPING"}
```

Server chuẩn hóa về chữ thường. Khách chỉ có nhánh hủy; quán, driver và admin có kiểm tra quyền tương ứng, nhưng chưa có state machine chặt cho tất cả trạng thái.

## 5. Endpoint bổ sung Giai đoạn 1 (01/12/2026)

| Endpoint | Phương thức | Quyền | Mô tả |
| --- | --- | --- | --- |
| `platform-categories` | `GET` | Đã đăng nhập | Danh mục nền tảng (`admin` thấy cả mục đang ẩn, vai trò khác chỉ thấy `is_active = 1`) kèm `dishCount`. |
| `platform-categories` / `platform-categories/{id}` | `POST`, `PATCH`, `DELETE` | `admin` | Tạo (tự sinh slug tiếng Việt), sửa tên/thứ tự/ảnh/ẩn-hiện và xóa danh mục nền tảng (gỡ liên kết `dishes.platform_category_id = NULL` an toàn). |
| `stores/mine/vouchers` / `stores/mine/vouchers/{id}` | `GET`, `POST`, `PATCH`, `DELETE` | `seller` (`canManageStore` hoặc `canManageMenu`) | Quản lý mã khuyến mãi riêng của cửa hàng; server luôn ép `store_id = ownStoreId` và `funding_source = 'merchant'` để hạch toán đúng bên chịu chi phí giảm giá. |
| `orders/{id}` (`status=COMPLETED`) | `PATCH` | `driver` được gán / `admin` | Hỗ trợ trường tùy chọn `proofImageUrl` (Cloudinary HTTPS URL) lưu vào `deliveries.proof_image_url` và `proof_uploaded_at`. `GET /orders` trả thêm `proofImageUrl`, `proofUploadedAt`. |
| `deliveries/{orderId}/proof` | `POST` | `driver` được gán / `admin` | Đính kèm/cập nhật ảnh bằng chứng giao hàng (POD) cho đơn đang `SHIPPING` hoặc `COMPLETED`. |

## 6. Endpoint & Hành vi bổ sung Giai đoạn 2 (01/12/2026)

| Endpoint | Phương thức | Quyền | Mô tả |
| --- | --- | --- | --- |
| `stores/mine/copilot` | `GET` | `seller` (`canManageStore`/`canViewFinance`/`canManageMenu`) | **AI Trợ lý Vận hành Nhà hàng (Merchant Copilot)**: phân tích 30 ngày gần nhất (KPI doanh thu, tỷ lệ hủy, đánh giá trung bình), khung giờ cao điểm (`peakHours`), lý do hủy hàng đầu, món đánh giá thấp (`<= 3.8★`), món tạm hết hàng, đánh giá chưa trả lời kèm 3 mẫu phản hồi tiếng Việt (`warm`, `apologetic`, `concise`) và danh sách gợi ý hành động (`insights`). Hỗ trợ `?days=7..90`. |
| `stores/mine/copilot/reply-draft` | `POST` | `seller` (chủ quán / nhân viên quán) | Sinh 3 mẫu trả lời tiếng Việt (`warm`, `apologetic`, `concise`) cho một đánh giá cụ thể (`reviewId` hoặc `rating`/`comment`/`customerName`). |
| `deliveries/{orderId}/accept` | `POST` | `driver` | Hỗ trợ **Ghép đơn (Batch Delivery tối đa 2 đơn gần tuyến)**: khi tài xế đang giao 1 đơn, cho phép nhận thêm đơn thứ 2 nếu cùng cửa hàng hoặc điểm lấy món cách nhau `<= 2.5 km` và điểm giao cách nhau `<= 4.0 km` (Haversine). Từ chối `409 DRIVER_BATCH_LIMIT_REACHED` ở đơn thứ 3 và `409 BATCH_ROUTE_TOO_FAR` nếu lệch tuyến. Chỉ chuyển `drivers.work_status` về `available` khi hoàn tất hết các đơn đang ghép. |
| `device-tokens/unregister` & `DELETE device-tokens` | `POST`, `DELETE` | Đã đăng nhập | Gỡ mã FCM của thiết bị khỏi tài khoản hiện tại khi đăng xuất để tránh nhận nhầm thông báo của tài khoản trước đó. |
| `notifications/test` | `POST` | Đã đăng nhập | Gửi một thông báo đẩy FCM HTTP v1 ưu tiên cao (`priority=HIGH`, kênh `foodhub_alerts_v2`) trực tiếp về thiết bị thật của tài khoản gọi API và trả chẩn đoán số thiết bị nhận (`tokensFound`, `sent`, `failed`, `pruned`). |
| `ai/meal-advisor` (`imageUrl`) | `POST` | Đã đăng nhập | Hỗ trợ tìm món đa phương thức bằng hình ảnh món ăn (`imageUrl` HTTPS Cloudinary + ghi chú tùy chọn): dùng **Qwen 3.8 27B Vision** (`qwen/qwen3.8-27b`, dẫn hướng bằng prompt ẩm thực Việt/FoodHub) nhận diện món, lọc ảnh không phải đồ ăn và chấm điểm tương đồng 6 trục trên thực đơn TiDB. `visionAnalysis` tách rõ độ tin cậy nhận diện (`detectionConfidence`, `confidenceLevel`), chất lượng ảnh (`imageQuality`: `clear`/`blurry`/`partial`), số món (`dishCount`, `detectedDishes`) và cảnh báo dị ứng (`safetyDisclaimer`); từng gợi ý có `similarityIndex` (chỉ số tương đồng heuristic, song song `matchScore` để tương thích ngược). |
| `ai/metrics` | `GET` | `admin` | Báo cáo telemetry AI không chứa PII (`AiQualityMonitor`): bổ sung `model`, `visionModel`, `dynamicFewShotEnabled`, `providerCallsTotal`, `toolCallsTotal`, `retrievalHitRate`, `fewShotUsageRate`, `byBranch`, `byFallbackReason`, `byTaskOutcome` bên cạnh P50/P95 latency, token trung bình và tổng hợp phản hồi. |

## 7. Chẩn đoán mã lỗi

| HTTP | Thường cần kiểm tra |
| --- | --- |
| 401 | Bearer header, Firebase ID token, hết hạn, chữ ký, đồng hồ máy, sai Firebase project |
| 403 | Role MySQL và quyền sở hữu |
| 404 | Route/ID hoặc chưa có hồ sơ MySQL/quán; phân biệt với lỗi kết nối |
| 409 | Xung đột nhận đơn, trạng thái/phiên thanh toán |
| 422 | Dữ liệu đầu vào, quán/món/voucher không hợp lệ |
| 503 | MySQL không kết nối hoặc PHP không tải được chứng chỉ Firebase/cấu hình dịch vụ thiếu |
| 500 | Xem PHP/Apache error log; không chỉ dựa vào log WindowManager của Android |

## 6. Phạm vi kiểm tra đã xác nhận

Ngày 12/11/2026, dùng Firebase ID token đăng nhập thật của tài khoản thử để gọi `users/me`: trả `role=admin`; gọi endpoint admin `GET users`: thành công. Token không được lưu trong các tài liệu này.

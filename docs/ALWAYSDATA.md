# Triển khai API lên Alwaysdata

**Đồng bộ Tối ưu Hệ thống AI FoodHub (Giai đoạn 1–7, 01/12/2026):** đã sao lưu bản trước vào `/home/chinh/private/foodhub/backups/ai-opt-20261201-152356` (giữ nguyên `/home/chinh/private/foodhub/config.local.php` và TiDB Cloud `food_delivery_app`) và đồng bộ nguyên tử **11 tệp** bằng `backenddd/deploy/deploy-ai-optimization.py` (**9 tệp PHP** trong `ai/`: `DynamicFewShotRetriever.php`, `FoodHubSystemPrompt.php`, `MealAdvisor.php`, `FoodHubSupport.php`, `ConversationContext.php`, `AiOrderingOrchestrator.php`, `FoodVisionMatcher.php`, `AiQualityMonitor.php`, `meal-advisor-route.php` + `ai/datasets/dev_fewshot_pool.jsonl` + `ai/datasets/.htaccess`; **không** tải `val_split.jsonl` và `heldout_test_split.jsonl` lên web root). Đã xác minh 100% SHA-256, `php -l` trên hosting, `DynamicFewShotRetriever` truy xuất `3` mẫu hợp lệ, chặn HTTP `403` cho `ai/datasets/dev_fewshot_pool.jsonl`, `GET /api/` trả `200 OK` (`database: connected`), `GET /api/ai/metrics` (admin) trả `200 OK` (`promptVersion: 3.1.0`, `model: openai/gpt-oss-120b`, `dynamicFewShotEnabled: true`), và `POST /api/ai/meal-advisor` (khách hàng) xử lý đúng phủ định giữ đơn (`200 OK`, `source: support`).

**Đồng bộ AI Nhận diện Hình ảnh Món ăn (`FoodVisionMatcher`, 01/12/2026):** đã sao lưu vào `/home/chinh/private/foodhub/backups/vision-ai-20261201-101225` và đồng bộ nguyên tử **3 tệp PHP** (`ai/FoodVisionMatcher.php`, `ai/MealAdvisor.php`, `ai/meal-advisor-route.php`) với `php -l` và SHA-256 đạt 100%. Đã xác minh trực tiếp qua HTTPS `POST /ai/meal-advisor` với ảnh món thật từ TiDB (`sườn nướng`): Qwen 3.8 27B Vision (`qwen/qwen3.8-27b` trên khóa Groq hiện có) nhận diện chính xác `Sườn heo nướng sốt BBQ (Món nướng)` và bộ chấm điểm tương đồng 6 trục trả về 4 món thực đơn đang bán sát nhất (`#1 sườn nướng 89%`, `#2 Cánh gà nướng BBQ mật ong 84%`, `#3 Cơm tấm sườn cây nướng mật ong 78%`).

**Đồng bộ Giai đoạn 1 & Giai đoạn 2 lên TiDB Cloud + Alwaysdata (01/12/2026):** đã sao lưu DDL/số dòng TiDB + tệp PHP hiện hành vào `/home/chinh/private/foodhub/backups/phase12-20261201-041923` và `/home/chinh/private/foodhub/backups/phase12-20261201-042232` (giữ nguyên `/home/chinh/private/foodhub/config.local.php`). Đã áp dụng an toàn migration cộng thêm `20261201_phase1_pod_and_categories.sql` lên TiDB Cloud `food_delivery_app` (thêm `deliveries.proof_image_url`, `deliveries.proof_uploaded_at`; giữ nguyên `57` bảng và 100% số dòng `users=23, stores=15, dishes=129, orders=23, payments=23, vouchers=8, deliveries=23`). Đã đồng bộ nguyên tử **6 tệp PHP** (`domain/CatalogVoucherService.php`, `domain/MerchantCopilotService.php`, `domain/OrderDomainService.php`, `domain/OrderLifecycleService.php`, `tools/cron-maintenance.php`, `api/index.php`) với `php -l` và SHA-256 đạt 100%, xóa cache cũ, chạy kiểm tra CLI `tools/cron-maintenance.php --dry-run` thành công (`ok: true`), chặn HTTP `403` cho `tools/cron-maintenance.php`, và xác minh live HTTPS `200 OK` cho đủ 4 vai trò (`verify-live-upgrade.py` + `platform-categories`, `stores/mine/vouchers`, `stores/mine/copilot` dữ liệu thật Nhà hàng AnChin, `orders` kèm `proofImageUrl`/`proofUploadedAt`). **Lưu ý:** tác vụ định kỳ trên dashboard Alwaysdata (**Scheduled tasks**) cần người dùng thêm 1 dòng lệnh `*/5 * * * *` theo hướng dẫn bên dưới (SSH không tự tạo mục Scheduled task trên bảng điều khiển web Alwaysdata).

**Đồng bộ Tối ưu Tốc độ API PHP + TiDB Cloud (30/11/2026):** đã sao lưu vào `/home/chinh/private/foodhub/backups/perf-20261130-054437`, đồng bộ nguyên tử **5 tệp PHP** (`database/connection.php`, `domain/DomainException.php`, `domain/DishOptionService.php`, `domain/OrderDomainService.php`, `api/index.php`) với `php -l` và SHA-256 đạt 100%. Đã loại bỏ 8–14 truy vấn `information_schema` mỗi request qua `SchemaInspector` disk cache, thêm lazy autoloading, gom batch truy vấn tùy chọn món, cache JWT/TLS và lớp cache đọc ngắn hạn có hủy tức thì khi ghi (`live-orders`, `live-avail`, `live-driver`, `live-finance`) trước bước mở kết nối TiDB Cloud. Kết quả đo trực tiếp HTTPS (kết nối mới từ VN → Paris Alwaysdata): `/admin/finance/summary` **4.602ms → 616ms (-86,6%)**, `/orders` (Shipper) **4.173ms → 658ms (-84,2%)**, `/orders` (Customer) **3.523ms → 665ms (-81,1%)**, `/drivers/me/ledger` **3.079ms → 610ms (-80,2%)**, `/orders/available` **2.762ms → 602ms (-78,2%)**, `/drivers/me` **2.581ms → 626ms (-75,7%)**; toàn bộ kiểm tra `verify-live-upgrade.py` cho 4 vai trò đạt `200 OK`.

**Đồng bộ Sàn Chọn Đơn Shipper (`OrderDomainService.php`, `OrderLifecycleService.php` — 30/11/2026):** đã sao lưu vào `/home/chinh/private/foodhub/backups/shipper-dispatch-20261130-050101`, đồng bộ nguyên tử 2 tệp PHP (`php -l` và SHA-256 đạt 100%) bổ sung `restaurantAddress`, `distanceKm`, `estimatedMinutes` cho `GET /orders/available` & `GET /orders/{id}` và thông báo khóa nhận đơn `409`; đã xác minh live HTTPS (`verify-live-upgrade.py`) đạt `200 OK` cho đủ 4 vai trò.

**Đồng bộ Snapshot Tài chính Đơn hàng cũ & Kích hoạt Chính sách phí chuẩn (30/11/2026):** đã sao lưu dữ liệu tài chính trước đồng bộ tại `/home/chinh/private/foodhub/backups/backfill-20261130-043752/finance-before-backfill.json`, đồng bộ `18/18` đơn hàng hiện có (`11` hoàn tất, `4` đã hủy `voided_cancelled`, `3` đang chờ `quoted_obligation`) theo chính sách lịch sử `FH_HIST_BACKFILL_V1` (`10%` hoa hồng, `0đ` phí dịch vụ khách để bảo toàn chính xác `orders.total_amount`, `85%` tài xế, `balance_check_delta_vnd = 0`, `0` đơn `legacy_unallocated`) và kích hoạt `FH_STD_2026_V1` (`10%` hoa hồng, `2.000đ` phí dịch vụ, `85%` tài xế) cho đơn mới. Số liệu live xác minh trên Dashboard Admin: `netPlatformFeeRevenueVnd = 236.800đ` (`203.800đ` hoa hồng + `33.000đ` chênh lệch giao hàng), `platformPromoCostVnd = 65.000đ`, `finalContributionMarginVnd = 171.800đ`, `merchantUnpaidPayableVnd = 1.834.200đ`, `driverUnpaidPayableVnd = 187.000đ`, `driverUnremittedCodReceivableVnd = 2.193.000đ`.

**Đồng bộ Nâng cấp Đánh giá Món ăn, Tách Đánh giá Quán/Tài xế & Hệ thống Tài chính Admin (30/11/2026):** đã sao lưu toàn bộ DDL TiDB trước nâng cấp (`tidb-schema-before.json`) + `30` tệp PHP hiện hành vào `/home/chinh/private/foodhub/backups/upgrade-20261130-040303` (giữ nguyên `/home/chinh/private/foodhub/config.local.php`). Đã áp dụng thành công `10` bảng mới (`dish_reviews`, `fee_policy_versions`, `store_commission_agreements`, `order_financial_snapshots`, `platform_financial_entries`, `merchant_settlement_periods`, `merchant_ledger_entries`, `merchant_payouts`, `merchant_settlement_inquiries`, `financial_audit_logs`), `12` cột cộng thêm (gồm `reviews.driver_comment`, `orders.service_fee`, `vouchers.funding_source`, `refund_requests.*`, `driver_ledger_entries.*`), mở rộng ENUM `reversal` và seed an toàn `BASELINE_NO_FEE` (`0%`/`0đ` active) + `FH_STD_2026_V1` (`pending_approval`) lên TiDB Cloud `food_delivery_app` (tổng **57 bảng**, `missing_auto_increment = 0`, bảo toàn 100% số dòng `users=23, stores=15, dishes=129, orders=18, payments=18, vouchers=8, deliveries=18`). Đã đồng bộ nguyên tử **33 tệp PHP** (`FinancialEngineService.php`, `MerchantSettlementService.php`, `AdminFinanceService.php`, `ReviewFavoriteService.php`, `api/index.php`, ...) với `php -l` và SHA-256 checksum đạt 100%, xóa cache JSON cũ và xác minh live HTTPS `200 OK` cho đủ 4 vai trò (`admin/finance/*`, `dishes/{id}/reviews`, `reviews?scope=driver`, `reviews?scope=restaurant`, `stores/mine/finance`, `drivers/me` kèm `ratingCount`, chặn 403 cho `config.local.php` & `tools/dispatch-scheduled-orders.php`, chặn 401 cho ẩn danh & chữ ký PayOS sai).

**Đồng bộ Nâng cấp 8 Giai đoạn & AI 500 Mẫu (28/11/2026):** đã sao lưu toàn bộ DDL TiDB trước nâng cấp (`tidb-schema-before.json`) + 20 tệp PHP hiện hành vào `/home/chinh/private/foodhub/backups/upgrade-20261128-051013` (giữ nguyên `/home/chinh/private/foodhub/config.local.php`). Đã áp dụng thành công 8 bảng mới và 18 cột/index cộng thêm lên TiDB Cloud `food_delivery_app` (tổng **47 bảng**, `missing_auto_increment = 0`, bảo toàn 100% số dòng `users=23, stores=15, dishes=129, orders=17, payments=17, vouchers=8, deliveries=17`), đồng bộ nguyên tử **30 tệp PHP** (`domain/*`, `ai/*`, `recommendation/*`, `tools/dispatch-scheduled-orders.php`, `runtime.php`, `database/connection.php`, `api/index.php`) với `php -l` và SHA-256 checksum đạt 100%. Đã kiểm tra live HTTPS trên `https://chinh.alwaysdata.net/food-delivery-api/api/` cho đủ 4 vai trò (`admin`, `customer`, `seller`, `driver`), chặn HTTP 403 cho `config.local.php` & `tools/dispatch-scheduled-orders.php`, và từ chối 401 cho request ẩn danh / chữ ký PayOS sai.

**Khôi phục kết nối 16/11/2026:** sau khi người dùng đổi mật khẩu TiDB, backend bị 1045/health 503. Đã kiểm tra mật khẩu mới và chỉ cập nhật mysql.password trong cấu hình private, giữ các giá trị khác; backup `/home/chinh/private/foodhub/backups/password-20261116-064356`. Health và các API đọc có Firebase token đều đạt. Cấu hình local/runtime trong checkout hiện thiếu, cần chuẩn bị lại cấu hình riêng trước khi tạo full bundle; không triển khai bundle cũ đè mật khẩu hosting mới. Xem SESSION_HANDOFF.

**Bổ sung 15/11/2026:** tính năng tư vấn món đã được người dùng cho phép và triển khai có chọn lọc (router + hai helper AI), giữ nguyên DB/PayOS/Firebase. Khóa Gemini riêng ở private/config.gemini.local.php, model `gemini-4-hydrogen`, HTTP chặn wrapper 403. Backup cuối `/home/chinh/private/foodhub/backups/meal-advisor-20261115-143608`; lint/checksum đạt. Google nhận khóa/model nhưng generateContent đang gặp high demand/timeout; chưa xác nhận lượt tư vấn thật thành công. Xem AI_MEAL_ADVISOR và SESSION_HANDOFF.

Trạng thái ngày 14/11/2026: **đã triển khai API, xác nhận PayOS webhook và đổi URL trong mã Android sang Alwaysdata**. Người dùng đã sửa mật khẩu SSH sau lần từ chối đầu; kết nối xác minh đúng fingerprint và đăng nhập thành công. App cũ trên điện thoại cần build/cài bản mới để dùng URL mới.

## Thông tin triển khai

| Thành phần | Đường dẫn |
| --- | --- |
| SSH | `chinh@ssh-chinh.alwaysdata.net:22` |
| Home đã xác minh | `/home/chinh` |
| API chính | `https://chinh.alwaysdata.net/food-delivery-api/api/` |
| Webhook PayOS đã xác nhận | `https://chinh.alwaysdata.net/food-delivery-api/api/payos/webhook` |
| Web root đã kiểm tra | `/home/chinh/www` |
| Backend public | `/home/chinh/www/food-delivery-api` |
| Config/CA/service account/cache riêng | `/home/chinh/private/foodhub` |
| Database | Giữ TiDB Cloud `food_delivery_app`, không import/reset DB khi đổi hosting |

Gói Free chỉ dành học tập/demo phi thương mại. Không tự nâng cấp gói hoặc thay đổi thông tin thanh toán. Backend cần PHP >=8.1, PDO MySQL, OpenSSL, HTTPS streams/cURL; test thực tế PHP web và CLI sau tải lên.

## Kết quả đã kiểm tra

- CLI PHP 8.4.27; TiDB đúng food_delivery_app, 32 bảng, không thiếu ID tự tăng, TLS xác minh CA. Checksum 10 tệp triển khai và PHP lint đạt.
- HTTPS health 200; Firebase admin sign-in email/password, ba vai trò còn lại dùng danh tính hiện có qua custom token, isNewUser=false; đúng role và đọc được hồ sơ/quán/món/đơn/địa chỉ/payments/shipper. Counts khi kiểm tra: users=5, stores=1, dishes=4, orders=6.
- PATCH tên admin rồi GET xác nhận và khôi phục tên ban đầu thành công. Không tạo tài khoản hoặc đơn hàng thử; không tạo giao dịch tiền thật.
- API từ chối thiếu Bearer token và chữ ký PayOS không hợp lệ (401). Config.local.php, .user.ini, service-account.json bị chặn HTTP (403); schema.sql không có trong public (404).
- Script CLI ngoài web root lấy OAuth FCM thành công, không gửi thông báo thử. HTTPS Firebase certificates thành công. PayOS API confirm-webhook trả confirmed=true với URL Alwaysdata.
- Public/private cấu hình đã tách; Windows paths không đưa lên Linux. Bản sao lưu nếu có app trước đó ở `/home/chinh/private/foodhub/backups/20261114-044507`; database không reset hay chuyển lần nữa.
- Build APK bằng Gradle trong công cụ gặp lại lỗi loopback trước compile, cả cách chạy nền không daemon. Chưa tạo được APK mới, cần build/Run qua Android Studio bên ngoài môi trường công cụ. ADB không có thiết bị được cấp quyền; chưa xác nhận UI trên điện thoại.

## Công cụ và khóa

- `backenddd/deploy/prepare-alwaysdata.php`: đọc cấu hình TiDB hiện có, tạo bundle trong `build/alwaysdata-deploy/bundle` (Git bỏ qua). Chỉ chép whitelist tệp runtime, không chép Android project, SQL data, tài liệu hoặc toàn bộ XAMPP.
- Bundle private giữ mật khẩu DB, khóa PayOS, Firebase service account và CA. Các tệp này chỉ đưa vào `/home/chinh/private/foodhub`, quyền folder 0700/file 0600. Public config.local.php chỉ là wrapper tới file riêng, HTTP bị .htaccess chặn.
- `backenddd/deploy/alwaysdata.py`: Paramiko SFTP có xác minh fingerprint SHA256 trước xác thực mật khẩu; hỗ trợ probe/deploy/check. Nếu dashboard hiển thị RSA thay ED25519, thử các thuật toán nhưng vẫn bắt buộc khớp fingerprint đã được người dùng cung cấp; không tự tin cậy key không khớp.
- Mật khẩu trong `backenddd/deploy/alwaysdata.password.local.txt`, chỉ nội dung mật khẩu SSH, không thêm nhãn hoặc dấu ngoặc. Fingerprint từ **Remote access > SSH/SFTP > Display fingerprints** trong `alwaysdata.hostkey.local.txt`. Hai file được Git bỏ qua, không in nội dung ra log.
- Python dependency cài riêng trong `build/alwaysdata-deploy/python-libs`, không thay Python hệ thống. Công cụ không lưu mật khẩu vào tham số dòng lệnh.
- `backenddd/runtime.php` chọn cache directory ngoài web trên hosting. API đặt timezone từ config, mặc định Asia/Ho_Chi_Minh để khớp session TiDB +07:00. Cache cũ local vẫn dùng thư mục temp nếu chưa cấu hình riêng.
- Đã sửa lỗi webhook cũ: lấy rowCount từ PDOStatement sau UPDATE payment, không gọi PDO::rowCount. Chưa coi thanh toán thật đã được kiểm thử chỉ vì code này đã sửa.

## Thứ tự triển khai

```powershell
& 'C:\xampp\php\php.exe' .\backenddd\deploy\prepare-alwaysdata.php
python .\backenddd\deploy\alwaysdata.py probe
python .\backenddd\deploy\alwaysdata.py deploy
```

1. Xác minh home, PHP, web root và fingerprint. Không thử lại mật khẩu sai liên tục.
2. Deploy sao lưu có chọn lọc các tệp app hiện có vào private/backups, tải các tệp private/dependency trước và entrypoint cuối; kiểm tra checksum/cú pháp. Không sửa website khác hoặc xóa database.
3. Preflight CLI: TiDB TLS, đúng database, 32 bảng, đủ auto-increment, service account đọc được, HTTPS Firebase. Kiểm tra HTTP health qua domain mới, header Bearer, bốn vai trò, đọc/ghi/khôi phục hồ sơ; kiểm tra config/service account không đọc được qua HTTP.
4. Kiểm tra FCM OAuth phía server, HMAC webhook và PayOS confirm-webhook bằng khóa hiện có. Không tạo giao dịch tiền thật để thử.
5. Chỉ sau khi endpoint mới đạt kiểm tra, đổi FoodHubClient.BASE_URL sang Alwaysdata và bỏ header riêng ngrok. Đổi webhook PayOS bằng confirm-webhook API nếu thành công; báo rõ nếu provider từ chối.
6. Build app mới/cài lại trên thiết bị để dùng URL mới. Không tuyên bố điện thoại đã chạy bản mới chỉ từ HTTP test hoặc biên dịch riêng Kotlin.
7. Cập nhật trạng thái thực tế trong SESSION_HANDOFF/README/LOCAL_SETUP. Không dừng XAMPP/ngrok trước khi hoàn tất chuyển đổi hoặc nếu chúng đang phục vụ tác vụ khác của người dùng.

CLI PHP chỉ dùng chuẩn bị bundle trên máy; sau triển khai, hosting tự chạy API, không cần mở XAMPP/ngrok/máy tính. Firebase Authentication, FCM, RTDB và Cloudinary giữ nguyên chức năng.

## Tác vụ định kỳ tự động (Alwaysdata Scheduled Tasks / Cron — 01/12/2026)

File `backenddd/tools/cron-maintenance.php` chạy thuần CLI (tự chặn HTTP với mã `403`, bị `.htaccess` chặn truy cập web) và thực hiện 3 tác vụ bảo trì an toàn mỗi 5 phút:

1. **Điều phối đơn hẹn giờ (`ScheduledOrderDispatcher`)**: chuyển các đơn `is_scheduled = 1` đến hạn sang hàng chờ xác nhận của quán và gửi FCM.
2. **Hết hạn đơn chờ thanh toán (`pending_payment` quá 30 phút)**: tự hủy đơn quá hạn với lý do `Quá hạn thanh toán trực tuyến (tự động hủy)`, chuyển `payments.status = 'failed'`, và hoàn lại `vouchers.used_count` + `voucher_usages` có kiểm tra chống lặp.
3. **Mở lại tự động quán & món hết thời gian tạm nghỉ**: tự đặt `stores.closed_until = NULL`, `dishes.paused_until = NULL` và `dishes.is_available = 1` khi đã quá mốc hẹn mở lại.

Cấu hình trên Alwaysdata Dashboard (**Scheduled tasks → Add a scheduled task**):

- **Command**: `/usr/bin/php /home/chinh/www/food-delivery-api/tools/cron-maintenance.php`
- **Frequency**: `*/5 * * * *` (mỗi 5 phút)
- Có thể chạy kiểm tra thử qua SSH bằng `--dry-run` (không ghi DB): `php /home/chinh/www/food-delivery-api/tools/cron-maintenance.php --dry-run`
- Tuỳ chỉnh số phút hết hạn thanh toán: `--expire-minutes=30` (mặc định `30`, giới hạn `5..1440`).

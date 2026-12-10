# Bàn giao phiên làm việc — FoodHub

Cập nhật **01/12/2026**, múi giờ làm việc Asia/Bangkok (`+07:00`). Đọc trước khi tiếp tục dự án.

## Tối ưu Hệ thống AI FoodHub (Giai đoạn 1–7: Audit • Baseline • Dynamic Few-Shot • Đa lượt • Vision Honesty • Telemetry) — 01/12/2026

- **Trạng thái triển khai**: ✅ **Đã đồng bộ live lên Alwaysdata ngày 01/12/2026** bằng `backenddd/deploy/deploy-ai-optimization.py` (sao lưu tại `/home/chinh/private/foodhub/backups/ai-opt-20261201-152356`, giữ nguyên `config.local.php` và TiDB Cloud `food_delivery_app`; SHA-256 & `php -l` đạt 100% trên cả 11 tệp gồm 9 tệp `ai/*.php` + `ai/datasets/dev_fewshot_pool.jsonl` + `ai/datasets/.htaccess`; chặn HTTP `403` cho `dev_fewshot_pool.jsonl`; `GET /api/` `200 OK`, `GET /api/ai/metrics` `200 OK` với `promptVersion: 3.1.0`, `dynamicFewShotEnabled: true`; `POST /api/ai/meal-advisor` live xác nhận `200 OK` đúng nhánh `keepOrder`). Chưa push Git, chưa chạy live evaluation tốn quota Groq, và chưa cài APK Debug mới lên điện thoại vật lý.
- **Kiểm toán dữ liệu & Tách tập chống rò rỉ (`backenddd/tools/ai-dataset-audit.php`, `backenddd/ai/datasets/`)**:
  - Đếm thực tế `docs/AI_TRAINING_DATASET.jsonl`: **500** mẫu (`461` đơn lượt, `39` đa lượt; `0` lỗi JSON/role order/trùng lặp; loại `1` mẫu thiếu ngữ cảnh ở dòng 160 -> `499` mẫu hợp lệ).
  - Tách theo nhóm tình huống (`groupKey`) chống rò rỉ: `dev_fewshot_pool.jsonl` (**338** mẫu — nguồn runtime duy nhất), `val_split.jsonl` (**77** mẫu), `heldout_test_split.jsonl` (**84** mẫu giữ kín).
- **Dynamic Few-Shot & Rollback (`backenddd/ai/DynamicFewShotRetriever.php`, `FoodHubSystemPrompt.php` v3.1.0, `MealAdvisor.php`)**:
  - Truy xuất `2–3` ví dụ phù hợp nhất từ `dev_fewshot_pool.jsonl` theo vai trò & chủ đề với disk cache theo phiên bản tệp, giới hạn `1350` ký tự, ngưỡng điểm liên quan `4.0` và cảnh báo không dùng dữ liệu mẫu làm giá/đơn thật.
  - Rollback tức thì bằng `FOODHUB_AI_DYNAMIC_FEWSHOT=0` hoặc `$config['ai_features']['dynamic_fewshot'] = false`.
- **Hiểu tiếng Việt đa lượt, đính chính, phủ định & ngân sách (`AiOrderingOrchestrator.php`, `FoodHubSupport.php`, `MealAdvisor.php`, `ConversationContext.php`)**:
  - Xử lý trọn vẹn câu tiêu biểu *"Cho tui 2 phần như hồi nãy, đừng cay, tổng cả ship dưới 70k nha."* (giải tham chiếu món cũ, số lượng, ghi chú không cay, đối chiếu báo giá thật gồm phí ship với ngân sách).
  - Bổ sung đính chính số lượng (*"không phải hai phần, một phần thôi"*), phủ định giữ đơn (*"đừng hủy đơn #501"*), phủ định bỏ món (*"thôi không lấy món đó nữa"*), đa thao tác trong 1 câu, tham chiếu *"quán hồi nãy"*, `workingMemory` có cấu trúc trong `ConversationContext` (tự xóa ràng buộc cũ khi `topic_shift`), và giữ bộ lọc ngân sách `canFilter` khi có cụm *"tính cả phí ship"*.
- **Trung thực Vision AI & Android UI (`FoodVisionMatcher.php`, `MealAdvisorRepository.kt`, `MealAdvisorScreen.kt`)**:
  - Tách rõ `detectionConfidence`/`confidenceLevel` khỏi chỉ số tương đồng heuristic `similarityIndex` (`matchScore` giữ để tương thích ngược); xử lý trung thực ảnh mờ (`imageQuality=blurry`), bàn ăn nhiều món (`dishCount > 1`), bắt buộc nhắc giới hạn dị ứng/thành phần ẩn (`safetyDisclaimer`), và đổi nhãn UI Android sang *"Tương đồng cao (X/100)"* / *"Gợi ý tương đồng (X/100)"*.
- **Telemetry mở rộng & Công cụ Đánh giá (`AiQualityMonitor.php`, `meal-advisor-route.php`, `backenddd/tools/ai-eval-runner.php`)**:
  - Ghi nhận telemetry không PII theo nhánh (`byBranch`), lý do fallback (`byFallbackReason`), kết quả tác vụ (`byTaskOutcome`), `providerCallsTotal`, `toolCallsTotal`, `retrievalHitRate`, `fewShotUsageRate`.
  - Kết quả đánh giá 20 kịch bản đa lượt khó (`eval_multiturn_hard_cases.json`, `--mode=mock`, SQLite cô lập): **BEFORE `9/20 (45.0%)` -> AFTER `20/20 (100%)`** (cả `fewshot=on` và `fewshot=off`). Đã kiểm chứng `--mode=live-dry-run --max-cases=5 --max-tokens=4000` (0 lời gọi API).
- **Kiểm thử tự động đã chạy (local)**:
  - PHP 8.2: `php -l` sạch `11/11` tệp; bộ mới `foodhub_ai_optimization_test.php` đạt **67/67 PASS** (đã thêm vào `.github/workflows/ci.yml`); toàn bộ **14 bộ test AI PHP hiện có đạt 100% PASS** (0 lỗi).
  - Android: `.\gradlew.bat testAlwaysdataDebugUnitTest assembleAlwaysdataDebug --no-daemon "-Djavax.net.ssl.trustStoreType=Windows-ROOT"` → **`BUILD SUCCESSFUL`**.

## AI Chatbot nhận diện hình ảnh món ăn & gợi ý món tương đồng (Multimodal Vision AI) — 01/12/2026

- **Backend PHP (`backenddd/ai/FoodVisionMatcher.php`, `MealAdvisor.php`, `meal-advisor-route.php`)** — ✅ **Đã đồng bộ live lên Alwaysdata** (`/home/chinh/private/foodhub/backups/vision-ai-20261201-101225`, SHA-256 & `php -l` đạt 100%):
  - Huấn luyện ngữ cảnh thị giác ẩm thực Việt/Châu Á cho mô hình đa phương thức **`qwen/qwen3.8-27b`** trên Groq: nhận diện tên món, nhóm ẩm thực (`22` họ món từ Phở/Bún/Cơm/Đồ nướng/Đồ uống...), nguyên liệu chính, cách chế biến, hương vị, từ khóa tìm kiếm và chặn ảnh không phải đồ ăn (`visual_non_food`) + chặn URL nội bộ (SSRF).
  - Bộ chấm điểm tương đồng **6 trục ẩm thực** (`rankSimilarDishes`) đối chiếu trực tiếp toàn bộ thực đơn đang mở bán trên TiDB (`menu_categories` + `dishes` + `stores`), áp ràng buộc từ ghi chú của khách (ngân sách, không cay, chay), phân biệt rạch ròi đồ ăn vs đồ uống và trả `matchScore` (`58–99%`), `matchTier` (`exact`/`similar`) cùng lý do tiếng Việt.
  - Xác minh trực tiếp qua HTTPS `POST /ai/meal-advisor`: ảnh thật món `sườn nướng` → AI nhận diện `Sườn heo nướng sốt BBQ`, trả `#1 sườn nướng (89%)`, `#2 Cánh gà nướng BBQ mật ong (84%)`, `#3 Cơm tấm sườn cây nướng mật ong (78%)`.
  - Kiểm thử tự động: thêm `backenddd/tests/foodhub_vision_ai_test.php` (**21/21 PASS**; tổng 7 bộ test PHP đạt **347 / 347 assertions PASS**), đã thêm vào `.github/workflows/ci.yml`.
- **Android Chatbot (`MealAdvisorRepository.kt`, `MealAdvisorViewModel.kt`, `MealAdvisorScreen.kt`)**:
  - Thêm nút **Gửi ảnh (`48dp`)** cạnh nút Micro trên thanh nhập chat AI và chip nhanh **`Tìm món bằng ảnh`**: cho phép **Chọn từ thư viện** hoặc **Chụp ảnh món ăn ngay**, tải lên Cloudinary (`ai_food_queries`), hiển thị thanh xem trước ảnh (có thể gửi ngay không cần nhập chữ hoặc thêm ghi chú như *"dưới 50k"*, *"không cay"*).
  - Hiển thị ảnh món ăn trong bong bóng tin nhắn của khách (bấm phóng to toàn màn hình), thẻ **`AI nhận diện: ...`** kèm danh mục & thẻ nguyên liệu, huy hiệu **`Rất khớp XX%` / `Tương đồng XX%`** trên từng thẻ món gợi ý cùng nút 1 chạm **`Chọn đặt`** nối thẳng vào giỏ nháp AI.

## Đổi tên ứng dụng thành `FoodHub` & Thiết kế bộ Logo 3D chuẩn Adaptive Icon — 01/12/2026

- **Tên ứng dụng**: đổi `app/src/main/res/values/strings.xml` từ `DACS_3_Composer` → **`FoodHub`**.
- **Logo ứng dụng chuẩn thương hiệu (Nắp lồng bàn Cloche nối nét chữ `f` + chiếc lá tươi + chữ `foodhub`, tông xanh navy → xanh biển trên nền trắng ngọc trai có chiều sâu ánh sáng & bóng mềm)**:
  - Xuất đủ **5 mật độ Android** (`mdpi`, `hdpi`, `xhdpi`, `xxhdpi`, `xxxhdpi`) cho `ic_launcher.png`, `ic_launcher_round.png` và `ic_launcher_foreground.png` (có vùng đệm mở rộng viền liền mạch giữ trọn chữ `foodhub`, đỉnh nắp và đầu lá không bị cắt trên mọi mặt nạ Circle / Squircle / Rounded Square); xóa các tệp `.webp` và robot Android mặc định cũ.
  - Cập nhật nền gradient trắng ngọc trai `drawable/ic_launcher_background.xml`, vector đơn sắc `drawable/ic_launcher_monochrome.xml` (Material You Themed Icons) và vector thanh trạng thái `drawable/ic_stat_foodhub.xml` (`AndroidManifest.xml` đổi `roundIcon` sang `@mipmap/ic_launcher_round` và `default_notification_icon` sang `@drawable/ic_stat_foodhub`).
- **Kiểm thử**: `.\gradlew.bat assembleAlwaysdataDebug assembleAlwaysdataRelease testAlwaysdataDebugUnitTest --no-daemon "-Djavax.net.ssl.trustStoreType=Windows-ROOT"` → **`BUILD SUCCESSFUL`** (cả Debug APK, R8 Release APK và Unit Tests). Thay đổi logo/tên app hiện ở máy local (chưa commit/push Git).

## Nâng cấp Thông báo đẩy FCM về điện thoại thật (Android + PHP Alwaysdata) — 01/12/2026

- **Backend PHP (`backenddd/api/index.php`, `backenddd/domain/OrderLifecycleService.php`)** — ✅ **Đã đồng bộ live lên Alwaysdata** (`/home/chinh/private/foodhub/backups/phase12-20261201-084043`, SHA-256 & `php -l` đạt 100%):
  - Nâng cấp `notifyUsers()` gửi chuẩn FCM HTTP v1 cho Android thật: bổ sung khối `android` với `priority = HIGH`, `ttl = 3600s`, `channel_id` khớp kênh ưu tiên cao (`foodhub_new_orders_v2` cho đơn mới nhà hàng/tài xế, `foodhub_alerts_v2` cho cập nhật đơn/chat/hệ thống), `sound = default`, `default_vibrate_timings = true`, `visibility = PUBLIC`, `notification_priority = PRIORITY_HIGH`; tự động xóa các `fcm_token` chết (`404 UNREGISTERED` / `INVALID_ARGUMENT`) khỏi `user_device_tokens`.
  - Bổ sung `POST /device-tokens/unregister` & `DELETE /device-tokens` để gỡ mã thiết bị khỏi tài khoản cũ khi đăng xuất.
  - Bổ sung `POST /notifications/test` gửi thông báo đẩy thật qua Google FCM v1 về chính điện thoại của tài khoản đang đăng nhập kèm báo cáo chẩn đoán (`tokensFound`, `sent`, `failed`, `pruned`, `oauthReady`).
  - Bổ sung bắn thông báo `driver_available_order` tới các tài xế đang trực tuyến (`work_status = 'available'`) ngay khi Nhà hàng chuẩn bị xong đơn (`accepted`).
- **Android (`AndroidManifest.xml`, `MainApplication.kt`, `FirebasePushService.kt`, `MainActivity.kt`, `AuthViewModel.kt`, `NotificationScreen.kt`, `NotificationSettingsScreen.kt`)**:
  - Khai báo `<meta-data>` mặc định FCM (`default_notification_channel_id = foodhub_alerts_v2`, icon và màu xanh `#2159BC`) trong `AndroidManifest.xml` và tạo sẵn 2 kênh `IMPORTANCE_HIGH` (có chuông + rung + heads-up banner) ngay trong `MainApplication.onCreate()` để nhận thông báo đẩy cả khi app ở nền hoặc đã tắt hẳn.
  - Sửa `MainActivity.handleNotificationIntent()` đọc cả khóa `foodhub_order_id` lẫn `orderId`/`type` thô từ khay thông báo FCM nền; tự đồng bộ token ngay khi người dùng vừa cấp quyền `POST_NOTIFICATIONS`; gọi `unregisterCurrentToken()` trước khi `auth.signOut()` để tránh lẫn thông báo giữa các tài khoản trên cùng một máy.
  - Thêm thẻ trạng thái & nút **`Gửi thông báo thử về máy`** trong `NotificationScreen.kt` (Khách hàng) và `NotificationSettingsScreen.kt` (Nhà hàng).

## Hoàn thành Lộ trình Giai đoạn 2 (3.1 Đặt món AI giọng nói • 3.2 Merchant Copilot • 2.2 Shipper Batch Delivery • 2.3 Cron tự động Alwaysdata • 4.1 Release R8 & GitHub CI) — 01/12/2026

- **Backend PHP & Công cụ Cron (`backenddd/`)** — ✅ **Đã đồng bộ live lên TiDB Cloud + Alwaysdata ngày 01/12/2026** (`deploy-phase12-upgrade.py` + `verify-live-upgrade.py`; chưa push lên Git theo yêu cầu người dùng):
  - **Sao lưu & TiDB Migration**: sao lưu tại `/home/chinh/private/foodhub/backups/phase12-20261201-041923` và `phase12-20261201-042232`; áp dụng thành công `deliveries.proof_image_url` và `deliveries.proof_uploaded_at` lên TiDB Cloud `food_delivery_app` (`57` bảng, bảo toàn 100% số dòng `users=23, stores=15, dishes=129, orders=23, payments=23, vouchers=8, deliveries=23`).
  - **Đồng bộ nguyên tử 6 tệp PHP** (`CatalogVoucherService.php`, `MerchantCopilotService.php`, `OrderDomainService.php`, `OrderLifecycleService.php`, `tools/cron-maintenance.php`, `api/index.php`) với SHA-256 & `php -l` đạt 100%; sửa hàm kết nối DB của `cron-maintenance.php` sang `foodhubConnectDatabase($config['mysql'], true)` và thêm `--dry-run` / `--expire-minutes=N`; chạy CLI `--dry-run` trên Alwaysdata trả `ok: true`, chặn HTTP `403`.
  - **Xác minh HTTPS live**: `verify-live-upgrade.py` đạt `live_https_verified: true` cho đủ 4 vai trò + xác minh trực tiếp `GET /platform-categories`, `GET /stores/mine/vouchers`, `GET /stores/mine/copilot` (`200 OK` dữ liệu thật Nhà hàng AnChin), `GET /orders` có `proofImageUrl`/`proofUploadedAt`.
  - **3.2 AI Trợ lý Vận hành Nhà hàng (`backenddd/domain/MerchantCopilotService.php`, `backenddd/api/index.php`)**:
    - `GET /stores/mine/copilot` (`?days=7..90`, mặc định `30`): phân tích KPI doanh thu/tỷ lệ hủy/điểm đánh giá, khung giờ cao điểm (`peakHours`), lý do hủy nhiều nhất, món đánh giá thấp (`<= 3.8★`), món đang tạm hết, danh sách đánh giá chưa trả lời kèm 3 mẫu phản hồi tiếng Việt (`warm`, `apologetic`, `concise`) và gợi ý hành động (`insights`).
    - `POST /stores/mine/copilot/reply-draft`: sinh 3 mẫu phản hồi tiếng Việt theo giọng điệu cho đánh giá bất kỳ.
  - **2.2 Ghép đơn cho Shipper (`backenddd/domain/OrderLifecycleService.php`)**:
    - `acceptDelivery()` hỗ trợ **Batch Delivery tối đa 2 đơn gần tuyến**: nếu tài xế đang giao 1 đơn, cho phép nhận thêm đơn thứ 2 khi cùng cửa hàng hoặc khoảng cách lấy món `<= 2,5 km` và giao hàng `<= 4,0 km` (Haversine). Từ chối `409 DRIVER_BATCH_LIMIT_REACHED` ở đơn thứ 3 và `409 BATCH_ROUTE_TOO_FAR` nếu lệch tuyến.
    - Khi hoàn tất 1 đơn (`COMPLETED`), kiểm tra số đơn đang giao còn lại trước khi đưa `drivers.work_status` về `available`.
  - **2.3 Cron tự động trên Alwaysdata (`backenddd/tools/cron-maintenance.php`)**:
    - Script thuần CLI (chặn HTTP với `403`, hỗ trợ `--dry-run`, `--expire-minutes=30`), chạy mỗi 5 phút 3 tác vụ: điều phối đơn hẹn giờ (`ScheduledOrderDispatcher`), tự hủy `pending_payment` quá hạn 30 phút kèm hoàn lượt voucher chống lặp, và tự mở lại quán/món hết hạn tạm nghỉ (`closed_until` / `unavailable_until`). Đã ghi rõ hướng dẫn cấu hình vào `docs/ALWAYSDATA.md`.
- **Android Kotlin / Jetpack Compose & CI/CD**:
  - **3.1 Đặt món AI bằng giọng nói (`MealAdvisorScreen.kt`)**: tích hợp `RecognizerIntent.ACTION_RECOGNIZE_SPEECH` (`vi-VN`), nút Micro `48dp` cạnh ô nhập và chip nhanh `"Đặt bằng giọng nói"`, tự gửi lời nói tiếng Việt vào AI Ordering Agent.
  - **3.2 Giao diện AI Trợ lý Vận hành Nhà hàng (`PlatformUpgradeModels.kt`, `RestaurantCopilotScreen.kt`, `RestaurantManageHubScreen.kt`, `MainRouteContainerRestaurant.kt`)**: bảng KPI 30 ngày, thẻ gợi ý hành động mở thẳng Thực đơn/Đơn hàng/Voucher/Lịch bán/Đánh giá, biểu đồ cột giờ cao điểm, và danh sách đánh giá chưa trả lời có chọn 3 giọng điệu + sửa nhanh + gửi 1 chạm `POST /reviews/{id}/reply`.
  - **2.2 Giao diện Ghép đơn Shipper (`ShipperViewModel.kt`, `ShipperDashboardScreen.kt`, `ShipperOrdersScreen.kt`, `ShipperDispatchStateTest.kt`)**: quản lý `activeDeliveryOrders` (tối đa 2 chuyến), phát GPS đồng thời tới cả 2 đơn trong RTDB, thêm bộ chuyển nhanh `Đơn 1` / `Đơn 2` trên Dashboard, dải gợi ý `"Ghép thêm đơn gần tuyến (1/2)"` và cập nhật tab `Đang giao (N/2)` + `Đơn chờ` (`canAccept = activeDeliveryOrders.size < 2`).
  - **4.1 Build Release R8 mượt & GitHub Actions CI (`app/build.gradle.kts`, `app/proguard-rules.pro`, `.github/workflows/ci.yml`)**:
    - Bật `isMinifyEnabled = true` và `isShrinkResources = true` cho `release` kèm bộ rule ProGuard/R8 bảo vệ đầy đủ Gson DTOs, Retrofit/OkHttp, Firebase, Cloudinary và MapLibre.
    - Phát hiện và sửa lỗi ảnh `app/src/main/res/drawable/banner1.png` (dữ liệu thật là JPEG `FF D8 FF E0` khiến AAPT2 Release PNG crunching báo lỗi) bằng cách đổi đúng đuôi sang `banner1.jpg` (giữ nguyên `R.drawable.banner1`).
    - Thêm pipeline `.github/workflows/ci.yml` tự động chạy PHP 8.2 lint + 6 bộ test backend và Android JUnit tests + Debug & Release R8 APK trên mỗi `push`/`pull_request` vào `main`.
- **Kiểm thử tự động đã chạy (local)**:
  - PHP 8.2: `php -l` sạch toàn bộ tệp sửa; cả **6 bộ test backend đạt 326 / 326 assertions PASS** (`customer`: 27/27, `restaurant`: 33/33, `lifecycle`: 59/59, `finance`: 165/165, `phase1`: 20/20, `phase2`: 22/22).
  - Android: `.\gradlew.bat testAlwaysdataDebugUnitTest testLocalDebugUnitTest assembleAlwaysdataDebug assembleAlwaysdataRelease --no-daemon "-Djavax.net.ssl.trustStoreType=Windows-ROOT"` → **`BUILD SUCCESSFUL`** (cả JUnit tests, Debug APK và R8 Release APK đều đạt).
  - **Lưu ý trạng thái hiện tại**: TiDB Cloud & Alwaysdata (cả Giai đoạn 1 + Giai đoạn 2) đã đồng bộ live và xác minh HTTPS 4 vai trò; **chưa push Git** (giữ nguyên local để người dùng kiểm tra trước), chưa thêm mục lịch chạy tự động trên giao diện web Alwaysdata Scheduled Tasks, và chưa kiểm thử trực tiếp trên điện thoại vật lý (cần cài APK Debug/Release mới lên máy).

## Hoàn thành Lộ trình Giai đoạn 1 (1.1 UI Admin + Danh mục nền tảng • 1.2 Voucher riêng của Nhà hàng • 1.3 Ảnh giao hàng POD & Nâng cấp Chat ảnh) — 01/12/2026

- **Backend PHP & Migration (`backenddd/`)** — *Chưa chạy migration trên TiDB Cloud / chưa đồng bộ live lên Alwaysdata (chờ xác nhận triển khai)*:
  - Migration cộng thêm `backenddd/database/migrations/20261201_phase1_pod_and_categories.sql` + cập nhật `schema.sql`: thêm `deliveries.proof_image_url` (`VARCHAR(1024)`) và `deliveries.proof_uploaded_at` (`DATETIME`).
  - Dịch vụ mới `backenddd/domain/CatalogVoucherService.php` + đấu nối trong `backenddd/api/index.php`:
    - **1.1 CRUD Danh mục nền tảng** (`GET/POST/PATCH/DELETE /platform-categories`): tự tạo slug tiếng Việt không dấu, kiểm tra quyền `admin`, ẩn danh mục `is_active = 0` với vai trò không phải admin, khi xóa tự gỡ liên kết `dishes.platform_category_id = NULL`.
    - **1.2 CRUD Voucher riêng của Nhà hàng** (`GET/POST/PATCH/DELETE /stores/mine/vouchers`): chỉ dành cho `seller` có quyền `canManageStore` hoặc `canManageMenu`, luôn ép `store_id = ownStoreId` và `funding_source = 'merchant'` (chặn tuyệt đối tạo mã sàn hoặc sửa mã quán khác), tự xóa cache `catalog-vouchers.json`.
  - **1.3 Ảnh bằng chứng giao hàng (POD)** (`OrderLifecycleService.php`, `OrderDomainService.php`, `api/index.php`):
    - `PATCH /orders/{id}` (`status = COMPLETED`) nhận thêm `proofImageUrl` (xác thực URL HTTPS hợp lệ) và lưu vào `deliveries.proof_image_url` / `proof_uploaded_at`.
    - Bổ sung `POST /deliveries/{orderId}/proof` cho tài xế phụ trách / admin đính kèm ảnh khi `SHIPPING`/`COMPLETED`.
    - `GET /orders` trả thêm `proofImageUrl` và `proofUploadedAt`.
- **Android Kotlin / Jetpack Compose**:
  - **1.1 Nâng cấp UI Admin (`ui-ux-pro-max`) & Danh mục nền tảng**:
    - `AdminUi.kt`, `MainRouteContainerAdmin.kt`: chuẩn hóa bảng màu FoodHub Trắng/Xanh (`AdminBlue`, `AdminBlueDark`, `AdminBorder`, `AdminMuted` đạt WCAG AA), tạo `AdminTopHeader`, `AdminHeaderIconButton` (`48dp`), `AdminPanel` viền `1.dp` và thanh điều hướng đáy đồng bộ với 3 vai trò còn lại.
    - Đồng bộ header xanh FoodHub trên cả 5 tab (`AdminDashboardContent.kt`, `AdminComplaintScreen.kt`, `AdminPaymentScreen.kt`, `CustomerTopBar.kt` — xóa `"Gourmet Admin"` & chuông rỗng, `AdminProfileContent.kt`).
    - Màn hình mới `AdminPlatformCategoriesScreen.kt` (đấu nối qua `AdminProfileScreen` → `admin_categories`): thêm/sửa/ẩn-hiện/xóa `platform_categories` kèm tải ảnh icon Cloudinary.
  - **1.2 Voucher riêng của Nhà hàng (`RestaurantVouchersScreen.kt`, `RestaurantManageHubScreen.kt`, `MainRouteContainerRestaurant.kt`)**:
    - Màn hình quản lý mã khuyến mãi của quán trong tab **Quản lý → Khuyến mãi & Voucher của quán**: xem danh sách mã của riêng quán, bật/tắt nhanh, tạo/sửa/xóa mã (`%`, `VNĐ`, `Freeship`, đơn tối thiểu, giới hạn lượt, hạn dùng) với validation tại trường.
  - **1.3 Proof of Delivery (POD) & Nâng cấp Chat gửi ảnh**:
    - `ImageUploadService.kt`: bổ sung `folder` tùy chọn và `uploadBitmap()` nén JPEG tải ảnh chụp trực tiếp từ Camera lên Cloudinary.
    - `ShipperViewModel.kt`, `ShipperOrderDetailScreen.kt`: bấm **Giao xong** mở hộp thoại chụp ảnh (`TakePicturePreview`) hoặc chọn từ thư viện (`delivery_proofs`), tải ảnh preview và gửi kèm `proofImageUrl` khi hoàn tất đơn; hiển thị thẻ ảnh POD đã lưu kèm phóng to toàn màn hình.
    - `OrderDetailScreen.kt`: hiển thị thẻ **Ảnh xác nhận giao hàng từ tài xế** kèm thời điểm chụp và hộp thoại phóng to toàn màn hình cho Khách hàng.
    - `ChatViewModel.kt`, `ChatDetailScreen.kt`: nâng cấp header xanh FoodHub, cố định bàn phím (`contentWindowInsets = WindowInsets(0)`), bổ sung nút **Thư viện + Camera**, thanh xem trước ảnh trước khi gửi kèm chú thích tùy chọn và bấm vào ảnh trong tin nhắn để phóng to toàn màn hình.
- **Kiểm thử tự động đã chạy (local)**:
  - PHP 8.2: `php -l` sạch toàn bộ tệp sửa; 5 bộ test đạt **304 / 304 assertions PASS** (`foodhub_phase1_features_test.php`: 20/20, `customer`: 27/27, `restaurant`: 33/33 — đã sửa lỗi cố định ngày `2026-11-30` sang ngày động, `lifecycle`: 59/59, `finance`: 165/165).
  - Android: `.\gradlew.bat assembleAlwaysdataDebug testAlwaysdataDebugUnitTest testLocalDebugUnitTest --no-daemon "-Djavax.net.ssl.trustStoreType=Windows-ROOT"` → **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`).
  - `git diff --check`: sạch. Chưa kiểm thử trực tiếp trên điện thoại thật; chưa chạy migration `20261201_phase1_pod_and_categories.sql` lên TiDB Cloud và chưa đẩy PHP mới lên Alwaysdata (cần đồng bộ hosting & TiDB trước khi test live trên điện thoại).

## Nâng cấp Giao diện Tài khoản Nhà hàng theo chuẩn `ui-ux-pro-max` (5 Tab • FoodHub Trắng/Xanh) — 01/12/2026

- **Chuẩn hóa Design System & Điều hướng (`RestaurantThemeTokens.kt`, `MainRouteContainerRestaurant.kt`)**:
  - Bổ sung bảng màu chuẩn FoodHub Trắng/Xanh (`RestColors.Blue` `#2159BC`, `BlueDark` `#163D85`, `Bg` `#F4F7FB`, `Border` `#DCE5F2`, `Muted` `#526075` đạt tương phản WCAG AA `>= 4.5:1`), bỏ `Locale("vi", "VN")` deprecated sang `Locale.forLanguageTag("vi-VN")`.
  - Tạo bộ component tái sử dụng `RestTopHeader` (header gradient xanh FoodHub tôn trọng safe area `statusBarsPadding()`), `RestHeaderIconButton` (vùng chạm chuẩn Android `>= 48dp`) và `RestEmptyStateCard`.
  - Đồng bộ thanh điều hướng đáy 5 tab (`MainRouteContainerRestaurant.kt`) nền trắng viền mảnh `1.dp` với pill chỉ báo xanh nhạt (`RestColors.BlueSoft`) và chữ/icon xanh FoodHub nhất quán cùng Khách hàng & Shipper.
- **Tổng quan (`RestaurantScreen.kt`)**:
  - Nâng cấp `OverviewTopHeader` sang header xanh FoodHub có avatar quán viền trắng, 3 nút nhanh `48dp` (Tin nhắn, Trợ giúp, Làm mới) và thanh **trạng thái nhận đơn live** nổi bật bên dưới kèm chấm trạng thái màu + nút `Tạm nghỉ ▾` / `Mở lại ▾`.
  - Nâng cấp 3 ô công việc (`Đơn mới · Đang làm · Chờ bàn giao`) với thanh nhấn màu `3.dp` trên đỉnh, icon ngữ nghĩa và số đếm đậm dễ quét khi quán đông khách.
  - Nâng cấp khối `TodayFinanceSummaryBlock` thành **thẻ Hero xanh FoodHub** hiển thị ngay **Thực nhận dự kiến hôm nay** + nhãn tỷ lệ hoa hồng, bên dưới là Tiền bán món, Chờ đối soát, Đơn hoàn tất và Đã chi trả.
  - Nâng cấp danh sách `Món bán chạy` với huy hiệu thứ hạng `#1/#2/#3` và ảnh món có viền gọn.
- **Đơn hàng (`RestaurantOrderScreen.kt`)**:
  - Đồng bộ header xanh FoodHub (`48dp` nút Tin nhắn & Làm mới), thanh tìm kiếm + chip lọc `Hẹn giờ` viền rõ nét, `ScrollableTabRow` có thanh gạch chân xanh `3.dp`, dùng `itemsIndexed` khóa duy nhất (`ord-${o.id}-$idx`) và `RestEmptyStateCard` có nút xóa bộ lọc nhanh.
- **Thực đơn (`RestaurantMenuScreen.kt`)**:
  - Đồng bộ header xanh FoodHub kèm nút `Chọn nhiều` và nút trắng nổi bật `Thêm món`, thanh lọc trạng thái & danh mục sắc nét.
  - **Tối ưu hiệu năng cuộn (`virtualize-lists`)**: tách danh sách món từ 1 `item` bao chung sang từng thẻ `itemsIndexed(filteredDishes, key = { idx, d -> "dish-${d.id}-$idx" })` ảo hóa thật trong `LazyColumn` giúp cuộn thực đơn nhiều món mượt hơn, kèm `RestEmptyStateCard` có nút thêm món/bỏ lọc.
- **Tài chính & Quản lý (`RestaurantFinanceScreen.kt`, `RestaurantManageHubScreen.kt`, `StoreReviewsScreen.kt`)**:
  - `RestaurantFinanceScreen`: đồng bộ header xanh FoodHub + thẻ Hero xanh nổi bật **Thực nhận dự kiến trong kỳ** tách rõ bảng bóc tách đối soát và công nợ.
  - `RestaurantManageHubScreen` & `StoreReviewsScreen`: đồng bộ header xanh FoodHub, thay ký tự sao text (`★`) bằng icon vector Material `Icons.Default.Star` và bảo vệ `itemsIndexed` chống trùng key đánh giá (`srev-${rev.reviewType}-${rev.id}-$idx`).
- **Kiểm thử tự động đã chạy (local)**:
  - `.\gradlew.bat assembleAlwaysdataDebug testAlwaysdataDebugUnitTest testLocalDebugUnitTest --no-daemon "-Djavax.net.ssl.trustStoreType=Windows-ROOT"` → **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`).
  - `git diff --check`: thoát `0` sạch. Chưa kiểm thử thao tác trực tiếp trên điện thoại thật trong phiên này; chỉ thay đổi UI phía Android (không đổi PHP/TiDB).

## Sửa Lỗi Bàn Phím Đẩy Chat AI, Tối Ưu Tốc Độ Tải/Giảm Lag & Nâng Cấp Giao Diện Shipper (`ui-ux-pro-max`) — 30/11/2026

- **Sửa lỗi bấm vào khung chat AI bị đẩy màn hình lên trên (`AndroidManifest.xml`, `MealAdvisorScreen.kt`)**:
  - Bổ sung `android:windowSoftInputMode="adjustResize"` cho `MainActivity` (trước đây bị thiếu nên Android mặc định `adjustPan` kết hợp `.imePadding()` của Compose gây đẩy kép làm trôi mất `TopAppBar` và tạo khoảng trống xấu dưới ô nhập).
  - Đưa thanh nhập tin nhắn vào `Scaffold(bottomBar = ...)` với `navigationBarsPadding().imePadding()` và đặt `contentWindowInsets = WindowInsets(0, 0, 0, 0)` để `TopAppBar` cố định trên đỉnh, danh sách tin nhắn co gọn mượt và thanh nhập bám sát mép trên bàn phím. Thay icon mặc định trên tiêu đề AI bằng linh vật `FoodHubAiRobotLogo`.
- **Tối ưu tốc độ truyền dữ liệu & loại bỏ giật lag toàn app (chỉ phía Android; backend Alwaysdata đã bật sẵn `ob_gzhandler` gzip + `ETag` + `304 Not Modified`)**:
  - `NetworkModule.kt`: thêm **OkHttp HTTP Disk Cache 16 MB** (`foodhub_http_cache`) để Android tận dụng thực sự `ETag` / `304 Not Modified` / `Cache-Control` từ PHP server; nâng `Dispatcher(maxRequests=40, maxRequestsPerHost=16)` và `ConnectionPool(16, 5m)`.
  - `StaleListRepository.kt` & `FoodHubApi.kt`: chuyển toàn bộ bước `Gson` giải mã JSON khỏi main thread sang `Dispatchers.Default` (khắc phục đứng khung hình khi mở Trang chủ/Quán), thêm **L1 RAM cache** phục vụ ngay `<0.1 ms`, tôn trọng `ttlMs` (không gọi mạng trùng khi dữ liệu còn mới, chỉ gọi khi quá hạn hoặc `forceRefresh = true`), dùng chung cơ chế gộp request đồng thời của `FoodHubClient`, bỏ ghi SQLite thừa khi hash dữ liệu không đổi, và tự động `invalidate()` ngay khi có thao tác ghi.
  - `MainApplication.kt`: cấu hình Coil `ImageLoader` với `.allowRgb565(true)` (giảm 50% RAM bitmap & tải GPU), disk cache 96 MB, `crossfade(120)` và pool 12 kết nối/host.
  - `HomeViewModel.kt` & `ShopeeHomeComponents.kt`: ghi nhớ (`remember`) ánh xạ ảnh món ăn của carousel voucher trước khi render `HorizontalPager` và bỏ `force = true` thừa mỗi lần quay lại tab Trang chủ (giữ `force = true` khi kéo làm mới `refreshAll()`).
- **Nâng cấp giao diện Tài khoản Shipper theo chuẩn `ui-ux-pro-max` (Swiss Operational Cockpit, tông Trắng/Xanh FoodHub `#2159BC`, WCAG AA `>= 4.5:1`, bỏ emoji làm icon cấu trúc)**:
  - `ShipperThemeTokens.kt`: chuẩn hóa bảng màu semantic `ShipperColors`, `ShipperStatusPill`, `ShipperPanel` viền `1.dp` sắc nét và `formatShipperVnd`.
  - `ShipperDashboardTopBar.kt` & `ShipperDashboardScreen.kt`: nâng cấp thanh đầu xanh FoodHub tích hợp trạng thái trực tuyến/ngoại tuyến + nút bật/tắt Sẵn sàng ngay góc trên và nút Chat `48dp`; gộp khối KPI phía trên thành **1 thanh 3 chỉ số gọn (`Thu nhập hôm nay · Hoàn tất · Đơn chờ/Đang giao`)** giúp đưa **Bản đồ nhận đơn lớn (`ShipperDispatchMapView`)** lên ngay khung nhìn đầu tiên (giữ nguyên 100% logic chọn từng đơn ①→② và không tự nhận đơn).
  - `ShipperOrdersScreen.kt`, `AvailableOrderCard.kt`, `HistoryOrderCard.kt`: bỏ `topBar` trắng rỗng, thay bằng header xanh FoodHub kèm công tắc trực tuyến nhanh, thanh tab sắc nét, chip lọc viền rõ, bỏ emoji (`📍`/`🕒`/`⏰`) sang icon Material vector và trạng thái rỗng rõ ràng.
  - `ShipperEarningsScreen.kt`: nâng cấp thẻ tổng kết **Thu nhập thực nhận (85%)** nổi bật nền xanh FoodHub, tách rõ bảng đối soát COD với tương phản cao và biểu đồ cột sắc nét.
  - `ShipperProfileScreen.kt`, `ProfileMenuItem.kt`, `MainRouteContainerShipper.kt`: làm mới header & thẻ hồ sơ viền gọn, sửa `itemsIndexed` khóa duy nhất (`drv-rev-${rev.id}-$idx`) chống trùng key crash, bỏ các API deprecated và đồng bộ thanh điều hướng đáy trắng/xanh.
- **Kiểm thử tự động đã chạy (local)**:
  - `.\gradlew.bat assembleAlwaysdataDebug testAlwaysdataDebugUnitTest testLocalDebugUnitTest --no-daemon "-Djavax.net.ssl.trustStoreType=Windows-ROOT"` → **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`).
  - `git diff --check`: thoát `0` sạch. Chưa kiểm thử trực tiếp trên điện thoại vật lý trong phiên này; không thay đổi backend PHP/TiDB (chỉ cần cài lại APK mới lên máy).

## Nâng cấp Toàn diện Trải nghiệm Tài khoản Khách hàng (P1 + P2 • Backend PHP • Android 4 Tab) — 30/11/2026

- **Backend PHP (`backenddd/api/index.php`, `OrderDomainService.php`, `ReviewFavoriteService.php`, `SearchHistoryService.php`, `recommendation-route.php`)** — ✅ **Đã sao lưu & đồng bộ live lên Alwaysdata (`deploy-customer-upgrade.py` + `verify-live-upgrade.py`) ngày 30/11/2026**:
  - Backup 5 tệp PHP cũ tại `/home/chinh/private/foodhub/backups/customer-upgrade-20261130-142612` (giữ nguyên `/home/chinh/private/foodhub/config.local.php`, không đổi schema TiDB).
  - Đã đồng bộ nguyên tử 5 tệp PHP, xác minh `checksums_verified = true`, `php_lint_verified = true`, `caches_cleared = true` và `live_https_verified = true` trên đủ 4 vai trò (`health: 200`, `config_blocked_403`, `cron_http_blocked_403`, `unauth_rejected_401`, `invalid_payos_webhook_401`, `customer_routes`, `seller_routes`, `driver_routes`, `admin_routes`).
  - `GET /stores` và `GET /stores/{id}`: trả thêm trạng thái vận hành thực tế (`operationalStatus`, `operationalStatusLabel`, `isAcceptingImmediate`, `closedUntil`) từ `StoreHoursService::computeOperationalStatus()`; hỗ trợ lọc/sắp xếp tùy chọn phía server (`q`, `onlyOpen`, `minRating`, `maxDistanceKm`, `sort`).
  - `GET /dishes`: trả thêm `hasRequiredOptions` (truy vấn gom `dish_option_groups JOIN option_groups WHERE min_select > 0`, chống bỏ qua nhóm tùy chọn bắt buộc khi bấm `+`), `restaurantName`, `restaurantOpen`; hỗ trợ lọc/sắp xếp tùy chọn (`q`, `minPrice`, `maxPrice`, `onlyOpen`, `minRating`, `sort`).
  - `GET|POST /orders/{id}/reorder-preview` (`OrderDomainService::previewReorder`): kiểm tra quyền sở hữu đơn cũ, trạng thái mở/tạm nghỉ hiện tại của quán, giá món mới nhất, món tạm hết/ngừng bán và tùy chọn bắt buộc trước khi đưa món hợp lệ vào Giỏ hàng để khách rà soát.
  - `DELETE /search/history/{id}` (`SearchHistoryService::deleteItem`): xóa lẻ từng mục lịch sử tìm kiếm theo đúng chủ tài khoản (song song `DELETE /search/history` xóa tất cả).
  - `GET /favorites`: bổ sung `operationalStatus`, `operationalStatusLabel`, `isAcceptingImmediate`, `closedUntil`.
  - `GET /notifications`: trả thêm `orderId` (`related_order_id`) để chạm thông báo mở thẳng chi tiết đơn hàng.
- **Android Kotlin / Jetpack Compose (`feature/customer/*`, `core/model/*`)**:
  - **Bỏ hoàn toàn dữ liệu mẫu & cấu trúc lại 4 tab chính** (`MainRouteContainerUser.kt`, `NavigationUser.kt`, `ProfileScreen.kt`):
    - Xóa `"Gold Member"` và `"1.250.000đ"` ở `ProfileScreen` (không thay bằng ví giả `0đ`), thay bằng 4 lối tắt chức năng thật (**Địa chỉ · Ưu đãi · Đã lưu · Hỗ trợ**) và các mục cài đặt/hỗ trợ hoạt động đầy đủ.
    - Điều hướng đáy 4 tab: **Trang chủ (`home`) · Đơn hàng (`order`) · Đã lưu (`saved`) · Tài khoản (`profile`)**. Chuyển **Thông báo** lên chuông thanh đầu kèm badge số chưa đọc thật (`NotificationScreen` có nút quay lại, đánh dấu đã đọc từng mục/tất cả và mở thẳng chi tiết đơn).
    - Giữ nguyên nút robot AI nổi trên Trang chủ Khách hàng (`MainRouteContainerUser.kt`) nhưng thiết kế lại toàn bộ logo chatbot trong `FoodHubAiFab.kt` (`FoodHubAiRobotLogo`): hình bong bóng chat xanh FoodHub viền trắng sắc nét, vẽ linh vật robot vector thân thiện (đầu bo tròn trắng, màn hình kính xanh navy, mắt sáng có điểm phản sáng, nụ cười thân thiện, ăng-ten xanh dương nhạt) kèm nhãn nhỏ `AI` rõ ràng, bỏ hiệu ứng phát sáng nhấp nháy gây rối mắt.
    - Tách riêng **`all_restaurants`** (`AllRestaurantsScreen.kt`) khỏi **`all_dishes`**, sửa lỗi `"Xem tất cả quán"` trước đây mở nhầm danh sách món ăn; gỡ bỏ `sampleRestaurant` cứng ở `MainRouteContainerUser`.
  - **Ngữ cảnh địa chỉ nhận hàng dùng chung (`CustomerSessionViewModel.kt`, `DeliveryAddressPickerSheet.kt`, `CustomerThemeTokens.kt`)**:
    - Tách biệt rõ theo từng Firebase UID (xóa sạch khi đăng xuất/đổi tài khoản): **địa chỉ phiên đang chọn**, **địa chỉ mặc định tài khoản** và **GPS thiết bị** (GPS nền không tự ghi đè địa chỉ phiên đã chọn; chọn địa chỉ một lần không đổi mặc định tài khoản).
    - Dùng chung xuyên suốt Trang chủ, Tất cả quán, Tìm kiếm, Chi tiết quán, Giỏ hàng/Checkout (cảnh báo phạm vi giao `> 25 km` và hỏi trước khi xóa giỏ) và Đã lưu.
  - **Trang chủ phong cách ShopeeFood theo chuẩn `ui-ux-pro-max` (`HomeScreen.kt`, `ShopeeHomeComponents.kt`, `HomeViewModel.kt`, `RestaurantItem.kt`)**:
    - Thiết kế lại trọn bộ giao diện Trang chủ Khách hàng theo bố cục ShopeeFood nhưng giữ nguyên nhận diện **trắng/xanh FoodHub (`#2159BC`)**, tương phản đạt chuẩn WCAG AA (`>= 4.5:1`), toàn bộ icon vector Material (không dùng emoji làm icon cấu trúc), vùng chạm tối thiểu `48dp` và dữ liệu thật 100%:
      1. **Header bo cong xanh dương** (`ShopeeStyleHomeHeader`): chọn địa chỉ nhận hàng (`Giao đến…`), nút Tin nhắn, chuông Thông báo kèm badge chưa đọc thật và **thanh tìm kiếm nổi dạng viên thuốc** đè nhẹ mép bo header tích hợp nút **`Chọn món`** (nhẹ nhàng, không hiệu ứng nhấp nháy).
      2. **Dải đơn hàng đang xử lý**: hiển thị **tất cả** đơn đang hoạt động (không ẩn về 1 đơn).
      3. **Carousel ưu đãi gọn (`ShopeeStyleVoucherBanner`)**: hiển thị hoàn toàn từ voucher thật (`/promotions`, tự ẩn khi rỗng).
      4. **Lưới danh mục 2 hàng (`ShopeeStyleCategoryGrid`)**: ảnh tròn thực tế từng nhóm món + bộ lọc chạm nhanh, giữ nhịp cuộn ngang đặc trưng ShopeeFood.
      5. **Đặt lại món quen** (`ReorderQuickCard`) & **Dải món ngon hôm nay** (`ShopeeStyleDishCard`, tối đa 8 thẻ vuông gọn).
      6. **4 tab lọc nhanh quán (`Gần tôi · Đang mở · Đánh giá cao · Phí giao thấp`)** + **thẻ quán dạng hàng ngang đậm chất ShopeeFood (`ShopeeStyleRestaurantRowCard`)**: ảnh vuông `94dp` bên trái, tên quán + tim lưu đồng bộ + sao/km/phút + trạng thái mở/tạm nghỉ thực tế + phí giao ước tính + nhãn voucher tài trợ thật của quán bên phải.
  - **Tìm kiếm & Bộ lọc thật (`SearchScreen.kt`, `SearchViewModel.kt`)**:
    - Tách tab **Tất cả · Món ăn · Nhà hàng**, lịch sử tìm kiếm thật (`GET/DELETE /search/history` xóa 1 hoặc xóa tất cả), gợi ý từ khóa, bộ lọc hoạt động thật (**Đang nhận đơn**, **Giá món**, **Khoảng cách**, **Từ 4.0★**), sắp xếp (**Phù hợp**, **Gần nhất**, **Giá tăng dần**), debounce + chống kết quả cũ ghi đè (`searchSeq`), giữ bộ lọc khi quay lại, phân biệt rõ nhãn `"Giá món"` vs `"Phí giao dự kiến"`.
  - **Trang quán, Chi tiết món, Giỏ hàng & Thanh toán (`RestaurantDetailScreen.kt`, `DishRowUserItem.kt`, `UserStoreViewModel.kt`, `DishDetailScreen.kt`, `CartScreen.kt`)**:
    - Tìm món trong quán, lọc danh mục, nút lưu quán đồng bộ, hiển thị rõ món tạm hết; bấm `+` trên món có `hasRequiredOptions` tự mở `DishDetailScreen` (không bỏ qua nhóm tùy chọn bắt buộc); thanh giỏ dính ghi rõ `"Xem giỏ · N món · Xđ (tiền món tạm tính)"`.
    - Checkout đồng bộ địa chỉ phiên, chọn khung hẹn giờ theo `+07:00`, hỗ trợ **Đặt hộ người khác (P2)** (tên & SĐT người nhận chỉ gắn vào snapshot đơn này), sheet ưu đãi tách riêng **Có thể áp dụng** (gợi ý mã tiết kiệm nhất, không tự thêm món) vs **Chưa đủ điều kiện** (nêu rõ lý do), nút `"Đặt hàng — Xđ"` / `"Đặt và thanh toán — Xđ"`, hộp thoại đối chiếu **Tổng cũ / Tổng mới** khi server trả `409 PRICE_CHANGED`. Deep link `order_tracking` chỉ làm mới dữ liệu từ server, không tự đánh dấu đã thanh toán phía client.
  - **Đơn hàng, Theo dõi, Đã lưu, Ưu đãi, Hỗ trợ/Hoàn tiền & Sở thích (P1 + P2)**:
    - `OrderScreen.kt`: 2 tab **Đang xử lý** & **Lịch sử** kèm chip lọc (**Cần thanh toán**, **Hoàn tất**, **Đã hủy**), bỏ tab `"Đánh giá"` rỗng & nút tìm kiếm không chạy, nối nút **Đặt lại** thật qua `ReorderPreviewDialog`.
    - `OrderDetailScreen.kt`: tiến trình 5 bước khớp backend, giờ quán dự kiến chuẩn bị xong (`estimatedReadyAt`), thẻ lấy mã OTP giao hàng (`POST /deliveries/{id}/otp`) khi đang giao, cảnh báo vị trí tài xế cũ (`> 90s`), nhãn tiếng Việt chuẩn cho khiếu nại & hoàn tiền (`Đã tiếp nhận`, `Đang xử lý`, `Đã chấp thuận`, `Đã hoàn tiền`), nút **Đặt lại**.
    - Màn hình mới: `CustomerSavedScreen.kt` (Tab Đã lưu), `CustomerVouchersScreen.kt` (Ưu đãi & sao chép mã), `CustomerSupportScreen.kt` (Khiếu nại & Hoàn tiền kèm mã tham chiếu), `CustomerPersonalizationScreen.kt` (P2: quản lý `ai/preferences`, tắt/bật cá nhân hóa, xóa lịch sử tìm kiếm & thông báo minh bạch về dị ứng).
- **Chưa triển khai đợt này (theo phạm vi)**: ví nội bộ/nạp rút, hạng thành viên/tích điểm, gói hội viên trả phí, đặt nhóm/chia tiền, cổng thanh toán mới, thông báo món bán lại (chưa có bảng/API).
- **Kiểm thử tự động đã chạy (local)**:
  - PHP 8.2: `php -l` sạch toàn bộ tệp sửa; `foodhub_customer_experience_test.php` **27/27 PASS**; `foodhub_restaurant_operations_test.php` **33/33 PASS**; `foodhub_lifecycle_acceptance_test.php` **59/59 PASS**; `foodhub_finance_and_dish_review_test.php` **165/165 PASS** (tổng **284/284 assertions PASS**).
  - Android: `CustomerExperienceLogicTest.kt` + toàn bộ `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest` và `assembleAlwaysdataDebug` → **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`).
  - **Lưu ý triển khai**: Hosting Alwaysdata đã đồng bộ xong 5 tệp PHP mới và xác minh HTTPS live; chỉ cần cài lại file APK mới (`app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`) lên điện thoại thật để kiểm tra trực tiếp trải nghiệm Khách hàng mới (chưa kiểm thử thao tác tay trên điện thoại vật lý trong phiên này).

## Nâng cấp Toàn diện Trải nghiệm Vận hành Tài khoản Nhà hàng (Database • Backend PHP • Android 5 Tab) — 30/11/2026

- **Database & Migration cộng thêm (`20261130_restaurant_operations_upgrade.sql`, `schema.sql`)**:
  - `orders`: thêm `prep_minutes`, `estimated_ready_at`, `handover_code`, `handover_bag_count`, `handover_confirmed_at`, `handover_confirmed_by_user_id`, `handover_checklist_json` (tách biệt hoàn toàn mã bàn giao quán–tài xế với OTP khách `delivery_otps`).
  - `dishes`: thêm `paused_until` (hỗ trợ ngừng 30 phút / hết hôm nay), `is_hidden` (ẩn mềm), `sort_order`.
  - `store_staff`: thêm quyền chi tiết theo năng lực (`can_manage_orders`, `can_manage_menu`, `can_view_finance`, `can_manage_staff`).
  - ✅ **Đã sao lưu & đồng bộ live lên TiDB Cloud (`food_delivery_app`) + Alwaysdata (`chinh.alwaysdata.net`) ngày 30/11/2026 (`deploy-restaurant-upgrade.py` + `verify-live-upgrade.py`)**:
    - Backup đầy đủ DDL + số dòng TiDB và 6 tệp PHP cũ tại `/home/chinh/private/foodhub/backups/restaurant-ops-20261130-111647`.
    - Đã thêm đủ **14 cột cộng thêm** (`orders`: 7 cột, `dishes`: 3 cột, `store_staff`: 4 cột); tổng **57 bảng**, `missing_auto_increment = 0`, bảo toàn 100% dữ liệu (`users=23, stores=15, store_staff=15, dishes=129, orders=23, payments=23, vouchers=8, deliveries=23`).
    - Đã đồng bộ nguyên tử **6 tệp PHP** (`StoreHoursService.php`, `MerchantSettlementService.php`, `OrderDomainService.php`, `OrderLifecycleService.php`, `AiOrderDraftService.php`, `api/index.php`), xác minh SHA-256 + `php -l`, xóa sạch cache JSON cũ (`schema-map-v1.json`, `catalog-*`, `live-*`) và xác minh `live_https_verified = true` trên đủ 4 vai trò (`stores_mine: 200`, `weekly_days: 7`, `staff_count: 1`, `store_finance_ok: true`, `store_reviews_ok: true`, `driver_routes`, `customer_routes`, `admin_routes`).
- **Backend PHP (`StoreHoursService.php`, `OrderLifecycleService.php`, `OrderDomainService.php`, `MerchantSettlementService.php`, `AiOrderDraftService.php`, `api/index.php`)**:
  - `POST /stores/mine/pause`: tạm ngừng nhận đơn (`15m`, `30m`, `60m`, `end_of_day`, `resume`), trả trạng thái vận hành thực tế (`OPEN`/`PAUSED`/`CLOSED_MANUAL`/`OUTSIDE_HOURS`/`BREAK`/`ADMIN_LOCKED`), không hủy đơn đã nhận, chặn đơn giao ngay ở cả đặt thường & AI, không vượt khóa Admin hay lịch bán.
  - `PATCH /orders/{id}` (`prepMinutes`) & `PATCH /orders/{id}/prep-time`: lưu `prep_minutes`/`estimated_ready_at`, ghi nhật ký khi đổi giờ chuẩn bị, không thay đổi phí/tổng tiền đơn.
  - `POST /orders/{id}/handover`: xác nhận bàn giao cho tài xế đã phân công kèm số túi, checklist & mã bàn giao (`handoverCode`), idempotent và **không bao giờ tự đánh dấu đơn đã giao tới khách**.
  - `POST /dishes/bulk` & `POST /dishes/{id}/duplicate` + `idempotencyKey` khi thêm món + kiểm tra `canManageMenu`.
  - `GET /stores/mine/finance?from=&to=`: bắt buộc `canViewFinance`, trả đồng nhất `todaySummary` và `periodSummary` (dùng chung định nghĩa giữa Tổng quan và tab Tài chính; không gộp phí giao/phí dịch vụ khách; không lộ biên lợi nhuận nội bộ FoodHub).
  - Phân quyền chi tiết theo năng lực trong `StoreHoursService::getActorCapabilities()` / `hasCapability()`, chặn nhân viên tự nâng quyền (`403 SELF_ESCALATION_FORBIDDEN`).
- **Android Kotlin / Jetpack Compose (`feature/restaurant/*`, `FirebasePushService.kt`, `MainActivity.kt`)**:
  - **5 tab chuẩn vận hành** (`NavigationRestaurant.kt`, `MainRouteContainerRestaurant.kt`): **Tổng quan · Đơn hàng (có badge Đơn mới) · Thực đơn · Tài chính · Quản lý**. Thay nút robot AI nổi chuyển sắc/quầng sáng **riêng trong Nhà hàng** bằng lối vào **Trợ giúp** gọn ở thanh đầu và mục Quản lý (giữ nguyên `FoodHubAiFab` cho Khách & Shipper). Một vòng đồng bộ duy nhất theo vòng đời (`RestaurantWorkspaceViewModel`, giữ dữ liệu cũ + hiện banner cảnh báo khi mất mạng).
  - **Tổng quan** (`RestaurantScreen.kt`): bỏ hoàn toàn `"Chào buổi sáng, Restaurant!"`, `"Hôm nay hệ thống đang vận hành ổn định."`, `"+100%"` và tổng `Order.totalPrice`. Hiển thị trạng thái quán thật + sheet tạm nghỉ nhanh, 3 ô đếm công việc nhảy đúng bộ lọc tab Đơn hàng, danh sách đơn cần xử lý ngay (không tạo cảnh báo giả), tóm tắt hôm nay từ `todaySummary` backend, cảnh báo vận hành thật và món bán chạy.
  - **Đơn hàng** (`RestaurantOrderScreen.kt`): 4 nhóm hiển thị (`Đơn mới`, `Đang làm`, `Chờ bàn giao`, `Lịch sử`), tìm mã đơn, lọc hẹn giờ, lọc lịch sử ngày/trạng thái; chọn thời gian chuẩn bị `15/20/30p`, đổi giờ chuẩn bị, xác nhận bàn giao có số túi & checklist, xem/nhắn tài xế, khóa nút theo từng đơn chống bấm lặp, nhãn tiền chính xác (`Khách đã thanh toán` / `Tiền mặt do tài xế thu` / `Tiền món` / `Quán thực nhận dự kiến`), dialog hủy có lý do chọn nhanh & giải thích hoàn tiền dễ hiểu.
  - **Thực đơn** (`RestaurantMenuScreen.kt`, `RestaurantViewModel.kt`): dòng món gọn, lọc `Tất cả / Đang bán / Hết món / Đã ẩn`, menu nhanh `Ngừng 30 phút` / `Hết hôm nay` / `Nhân bản` / `Ẩn` / `Đưa lên đầu` / `Xóa` (ưu tiên ẩn mềm), chọn nhiều món cập nhật hàng loạt, form thêm/sửa tích hợp Size/Topping có validation tại trường, cảnh báo đổi giá chỉ áp dụng đơn mới, giữ dữ liệu khi lỗi, cảnh báo thay đổi chưa lưu và chống lưu trùng `idempotencyKey`.
  - **Tài chính** (`RestaurantFinanceScreen.kt`): lọc `Hôm nay / 7 ngày / Tháng này / Tùy chọn`, hiện ngay thực nhận dự kiến, đã chi trả, chờ chi trả, bóc tách tiền bán món/giảm giá quán/hoa hồng/điều chỉnh, kỳ đối soát, lịch sử chi trả có mã tham chiếu, chi tiết đơn và gửi yêu cầu kiểm tra chênh lệch; kiểm soát quyền `canViewFinance`.
  - **Quản lý** (`RestaurantManageHubScreen.kt`, `StoreScheduleScreen.kt`, `StoreStaffScreen.kt`, `StoreReviewsScreen.kt`, `NotificationSettingsScreen.kt`, `ActivityHistoryScreen.kt`): hợp nhất đường sửa hồ sơ/địa chỉ quán (bỏ trùng lặp giữa Cửa hàng và Tài khoản), quản lý giờ mở cửa/giờ nghỉ/ngày nghỉ, phân quyền nhân viên chi tiết, xem & phản hồi đánh giá thật (lọc chưa phản hồi), cảnh báo quyền thông báo Android 13+, bộ lọc lịch sử hoạt động, Trợ giúp & Đăng xuất.
  - **Thông báo đơn mới (`FirebasePushService.kt`, `MainActivity.kt`)**: kênh riêng `foodhub_new_orders` (ưu tiên cao + âm thanh + badge), chống chuông lặp 60s theo `eventId`, không phát chuông đơn `pending_payment`, chạm thông báo mở đúng đơn ở tab Đơn hàng.
- **Hướng phát triển sau (ngoài đợt này)**: in phiếu bếp, giao diện bảng điều phối máy tính bảng, quản lý nguyên liệu & trừ/hoàn tồn kho số suất bán trong ngày theo giao dịch đồng thời.
- **Kiểm thử tự động đã chạy**:
  - PHP 8.2: `php -l` sạch 6/6 tệp; `foodhub_lifecycle_acceptance_test.php` **59/59 PASS**; `foodhub_finance_and_dish_review_test.php` **165/165 PASS**; `foodhub_restaurant_operations_test.php` **33/33 PASS** (tổng **257/257 assertions PASS**).
  - Android: `RestaurantOperationalLogicTest.kt` + toàn bộ `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest` và `assembleAlwaysdataDebug` → **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`).
  - `git diff --check`: thoát `0` sạch. Chưa test trực tiếp trên điện thoại/emulator trong phiên này.

## Sửa Lỗi Tự Nhận Đơn & Chỉ Hiện 1 Đơn, Bản đồ Điều phối Lớn kiểu ShopeeFood Driver, Sửa Thanh Điều hướng Che Nút Chi tiết Đơn Shipper — 30/11/2026

- **Sửa triệt để lỗi tự động đẩy đơn chờ vào mục "Đang giao" & chỉ hiển thị 1 đơn khi có nhiều đơn chờ (`ShipperViewModel.kt`, `OrderDomainService.php`, `ShipperDispatchStateTest.kt`)**:
  - **Nguyên nhân gốc**: `GET /orders` cho vai trò `driver` trước đây trả kèm cả các đơn `ACCEPTED` chưa có tài xế (`shipperId == ""`), trong khi `ShipperViewModel.loadMyOrders()` và `acceptOrder()` lọc `allOrders.firstOrNull { it.status in setOf("ACCEPTED", "SHIPPING") }` mà **thiếu điều kiện `o.shipperId == currentShipperId`**. Hậu quả là mọi đơn chờ chưa nhận bị gán nhầm thành `activeDeliveryOrder` (ẩn toàn bộ danh sách đơn chờ trên Tổng quan và tự đẩy đơn kế tiếp vào tab "Đang giao" ngay sau khi vừa giao xong 1 đơn).
  - **Khắc phục**:
    - Tách hàm thuần `resolveActiveDeliveryOrder(orders, currentShipperId)` và `resolveHistoryOrders(orders, currentShipperId)` trong `ShipperViewModel.kt`, bắt buộc `o.shipperId == currentShipperId`.
    - Bổ sung `ShipperViewModel.updateActiveOrderStatus()` để đồng bộ trạng thái (`SHIPPING` / `COMPLETED`), xóa cache `orders`/`drivers`, xóa ngay `_activeDeliveryOrder` khi hoàn tất và đồng bộ lại danh sách đơn chờ mà **không bao giờ tự nhận đơn tiếp theo**.
    - Siết `OrderDomainService::fetchOrders()` phía PHP sao cho `GET /orders` (danh sách) chỉ trả đơn thuộc `dr.user_id = ?`, còn `GET /orders/{id}` (xem chi tiết đơn chờ) vẫn giữ quyền xem đơn `accepted` chưa có tài xế.
    - ✅ **Đã sao lưu & đồng bộ live lên Alwaysdata (`sync-shipper-dispatch.py` + `verify-live-upgrade.py`)**: backup tại `/home/chinh/private/foodhub/backups/shipper-dispatch-20261130-094857`, đã xác minh `checksums_verified = true`, `php_lint_verified = true`, và `live_https_verified = true` trên toàn bộ 4 vai trò (`health: 200`, `driver_routes.available_orders_ok = true`, ...).
- **Bản đồ điều phối lớn kiểu ShopeeFood Driver trên trang Tổng quan Shipper (`ShipperDispatchMap.kt`, `ShipperDashboardScreen.kt`, `DashboardAvailableOrderCard.kt`, `ActiveDeliveryCard.kt`, `ShipperMapView.kt`)**:
  - Thay thế khu vực `HeatMapBanner` + khối đơn chờ cũ bằng **Bản đồ nhận đơn lớn (`430.dp`)** dùng MapLibre Native + OpenFreeMap:
    - Hiển thị đồng thời **toàn bộ các đơn chờ** dưới dạng pin gọn (`+17k`, tự tách nhẹ vòng tròn ~18m nếu nhiều đơn cùng 1 quán để vẫn chạm chọn từng đơn).
    - Khi tài xế chọn 1 đơn (bằng cách chạm pin trên bản đồ hoặc vuốt/chọn thẻ đơn ở hàng ngang `LazyRow` bên dưới), bản đồ **CHỈ vẽ pin `① Quán` (xanh dương), pin `② Khách` (đỏ) và tuyến đường OSRM `① → ②` của đơn đang chọn**, tự động căn khung nhìn (`LatLngBounds`) và hủy request OSRM cũ ngay lập tức.
    - Khi chuyển sang đơn khác, `readyMap.removeAnnotations()` xóa hoàn toàn điểm `② Khách` và tuyến đường của đơn trước, thay thế bằng quán & khách của đơn hiện tại.
    - Khi có chuyến giao thực sự đã nhận (`activeDeliveryOrder != null` với `shipperId == currentShipperId`), hiển thị bản đồ lớn `400.dp` kèm nút `Chi tiết`, `Đã lấy hàng tại quán` / `Đã giao xong cho khách` gọi qua `ShipperViewModel.updateActiveOrderStatus()`.
- **Sửa lỗi thanh điều hướng điện thoại che nút bấm trên `ShipperOrderDetailScreen.kt`**:
  - Bọc `bottomBar` bằng `Surface(color = Color.White, shadowElevation = 10.dp)` kèm `.navigationBarsPadding().imePadding()` (và bổ sung `Spacer(Modifier.navigationBarsPadding())` cho đơn đã hoàn tất/đã hủy) để các nút `"Nhận giao đơn này"`, `"Đã lấy hàng"`, `"Giao xong"` luôn nằm trọn phía trên thanh điều hướng hệ thống Android.
- **Kiểm thử tự động đã chạy**:
  - PHP 8.2: `php -l backenddd/domain/OrderDomainService.php` sạch; `foodhub_lifecycle_acceptance_test.php` **59/59 PASS**; `foodhub_finance_and_dish_review_test.php` **165/165 PASS**.
  - Android: `ShipperDispatchStateTest.kt` (5 test case xác minh chống tự nhận đơn, lọc đúng chủ đơn và chuyển đổi đơn xem trước trên bản đồ) + toàn bộ `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest` và `assembleAlwaysdataDebug`: **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`).
  - **Lưu ý triển khai**: Hosting Alwaysdata đã đồng bộ xong; chỉ cần cài lại file APK mới (`app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`) lên điện thoại để kiểm tra trực tiếp giao diện mới (chưa test trực tiếp trên điện thoại vật lý trong phiên này).

## Sửa Thu nhập Thực nhận Shipper (85%) & Nâng cấp Tốc độ Truyền dữ liệu Toàn hệ thống (PHP + TiDB + Android) — 30/11/2026

- **Đồng bộ 100% số tiền Thu nhập thực nhận của Shipper (`85%` phí giao / `effectiveDriverEarning()`, khớp sổ cái `driver_ledger_entries`)**:
  - `EarningsSummary.kt` & `ShipperEarningsScreen.kt`: đổi toàn bộ biểu đồ tuần/tháng, tổng kỳ, kỳ trước và từng dòng đơn từ cộng `shippingFee` (`100%` khách trả) sang `effectiveDriverEarning()` (`85%` thực nhận của tài xế — khớp đúng bảng đối soát thu nhập ròng; vẫn giữ `grossShippingFeeTotal` ở chú thích minh bạch).
  - `ShipperViewModel.kt` (`todayIncomeStr`), `ShipperProfileViewModel.kt` (`_totalEarnings`, ưu tiên lấy trực tiếp `ledger.summary.driverEarning` từ sổ cái chính thức), `ShipperProfileScreen.kt` (nhãn `"Thu nhập thực nhận"`) và `HistoryOrderCard.kt` (hiển thị `+effectiveDriverEarning()` + sửa badge `PAYOS` thành `"ĐÃ CK"`): đồng bộ hoàn toàn.
  - Cập nhật unit test `EarningsSummaryTest.kt` (kiểm chứng cả công thức `85%` và giá trị `driverEarning` đã khóa từ backend).
- **Nâng cấp tốc độ truyền dữ liệu phía Backend PHP + TiDB Cloud (`DomainException.php`, `connection.php`, `DishOptionService.php`, `OrderDomainService.php`, `api/index.php`)**:
  - **Loại bỏ 8–14 truy vấn `information_schema` mỗi request**: `SchemaInspector` tải bản đồ `(table -> columns)` đúng 1 lần và cache đĩa 10 phút (`schema-map-v1.json`) → giảm trực tiếp `0` truy vấn schema lặp lại trên TiDB Cloud qua WAN.
  - **Cache kết quả xác minh TLS (`connection.php`) & JWT Firebase đã xác thực (`api/index.php`)**: vẫn giữ bắt buộc `MYSQL_ATTR_SSL_CA` + `VERIFY_SERVER_CERT = true` nhưng bỏ qua lệnh kiểm `SHOW SESSION STATUS` thừa trên mỗi request; cache claim JWT theo `SHA-256(token)` tới `exp` + nâng TTL cache `account`/`catalog-stores`/`catalog-dishes` lên 300s (vẫn hủy cache tức thì khi có ghi).
  - **Lazy autoloading `spl_autoload_register` trong `api/index.php`**: route nhẹ (`stores`, `dishes`, `drivers/me`, `orders/available`) không phải parse 5.000+ dòng dịch vụ tài chính/khiếu nại không dùng tới.
  - **Loại bỏ lỗi N+1 query ở thực đơn Nhà hàng & bỏ truy vấn thừa cho Shipper**: thêm `DishOptionService::getOptionGroupsForDishes()` gom `2×N` truy vấn thành 2 truy vấn; bỏ truy vấn `dish_reviews` và subquery `refund_requests`/`reviews` khi `role = driver` gọi `GET /orders`.
  - ✅ **Đã sao lưu (`/home/chinh/private/foodhub/backups/perf-20261130-054437`), đồng bộ nguyên tử 5 tệp PHP tối ưu lên Alwaysdata và đo tốc độ live HTTPS (`deploy-and-benchmark-perf.py` + `verify-live-upgrade.py`)**: bổ sung lớp cache đọc có hủy tức thì khi ghi trước bước mở kết nối TiDB Cloud (`foodhubDb()`), giúp cắt giảm **75%–87%** độ trễ trên kết nối HTTPS mới (`/admin/finance/summary`: **4.602ms → 616ms**, `/orders` Shipper: **4.173ms → 658ms**, `/orders` Khách: **3.523ms → 665ms**, `/drivers/me/ledger`: **3.079ms → 610ms**, `/orders/available`: **2.762ms → 602ms**, `/drivers/me`: **2.581ms → 626ms**; trên Android dùng HTTP/2 Keep-Alive thực tế chỉ còn ~250–300ms); xác minh `verify-live-upgrade.py` đạt 100% cho đủ 4 vai trò.
- **Nâng cấp tốc độ & độ mượt phía Android (`NetworkModule.kt`, `FoodHubApi.kt`, `ShipperViewModel.kt`, `ShipperProfileViewModel.kt`)**:
  - `NetworkModule.kt`: nâng OkHttp `Dispatcher(maxRequests=32, maxRequestsPerHost=12)` (từ mặc định 5 gây nghẽn hàng đợi), `ConnectionPool(12, 5m)`, bỏ ép header `Cache-Control: no-cache` để tận dụng ETag/`304 Not Modified`.
  - `FoodHubApi.kt`: thêm **chống gọi trùng đang bay (`inFlightRequests` deduplication)** để nhiều màn hình gọi cùng 1 GET dùng chung 1 request mạng; mở rộng memory cache TTL (`stores`/`dishes` 3 phút, `users` 2 phút, `reviews`/`ledger` 15s, `orders`/`drivers` 2,5s) kèm `invalidateCache()` tức thì khi có thay đổi.
  - `ShipperViewModel.kt` & `ShipperProfileViewModel.kt`: **cắt giảm ~66% lượng request polling** bằng cách gộp `listenToActiveDelivery` + `listenToHistoryOrders` thành 1 vòng lặp thích ứng (`5s` khi đang giao / `15s` khi rảnh), bỏ vòng lặp 5s `/drivers/me`, giãn fallback `/orders/available` lên `8s` (nhờ RTDB đẩy tức thì), và bỏ vòng lặp nền 15s ở `ShipperProfileViewModel` thay bằng tải song song `coroutineScope { async ... }` khi mở tab Cá nhân.
- **Kiểm thử local**: `php -l` sạch 5/5 tệp; `foodhub_lifecycle_acceptance_test.php` **59/59 PASS**; `foodhub_finance_and_dish_review_test.php` **165/165 PASS**; Gradle `assembleAlwaysdataDebug testAlwaysdataDebugUnitTest testLocalDebugUnitTest`: **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`). Chưa test trực tiếp trên điện thoại vật lý.

## Nâng cấp Sàn Chọn Đơn Shipper Thời gian thực & Bản đồ Tuyến ① (Quán) → ② (Khách) — 30/11/2026

- **Backend PHP (`OrderDomainService.php`, `OrderLifecycleService.php`)**:
  - `GET /orders/available` và `GET /orders/{id}` bổ sung trả đầy đủ `restaurantAddress`, `distanceKm` (ưu tiên `route_distance_km` / `estimated_distance_km`, fallback Haversine × 1,25), `estimatedMinutes`, `driverEarning` (85% phí giao) và trạng thái `paymentMethod`/`isPaid` (`CASH` vs `PAYOS`).
  - `POST /deliveries/{orderId}/accept` tiếp tục khóa hàng nguyên tử `SELECT ... FOR UPDATE` trên `drivers` + `orders`/`deliveries` (ai nhận trước được giao; tài xế nhận sau nhận `409 ORDER_ALREADY_TAKEN_OR_UNAVAILABLE` kèm thông báo tiếng Việt rõ ràng).
  - ✅ Đã sao lưu vào `/home/chinh/private/foodhub/backups/shipper-dispatch-20261130-050101` và đồng bộ nguyên tử `OrderDomainService.php` + `OrderLifecycleService.php` lên Alwaysdata (`php_lint_verified = true`, `checksums_verified = true`); đã xác minh live HTTPS `200 OK` cho toàn bộ 4 vai trò (`GET /orders/available`, `GET /drivers/me`, `GET /admin/finance/*`, ...).
- **Android — Sàn chọn đơn tự do & đồng bộ thời gian thực (`Order.kt`, `ShipperViewModel.kt`, `ShipperOrdersScreen.kt`, `AvailableOrderCard.kt`, `DashboardAvailableOrderCard.kt`, `ShipperDashboardScreen.kt`)**:
  - `ShipperOrdersScreen.kt`: nâng cấp thành 3 tab **`Đơn chờ (N)`**, **`Đang giao`**, **`Lịch sử`** kèm bộ lọc/sắp xếp (`Tất cả`, `Gần nhất (km)`, `Thu nhập cao`, `Đã chuyển khoản`, `Thu hộ COD`) và nút bật sẵn sàng trực tiếp.
  - `AvailableOrderCard.kt` & `DashboardAvailableOrderCard.kt`: hiển thị rõ **Tiền bạn nhận (85%)**, **Quãng đường quán → khách (km & phút dự kiến)**, phân biệt rõ **`Thu hộ COD • ...đ`** vs **`Đã chuyển khoản • 0đ thu hộ`** (sửa luôn lỗi cũ gán đơn `PAYOS` thành `COD`), lộ trình đánh số **`① Quán`** → **`② Khách`** và 2 nút **`Bản đồ ①→②`** + **`Nhận đơn`**.
  - Đồng bộ thời gian thực khi nhiều shipper cùng xem 1 đơn: `ShipperViewModel.kt` lắng nghe `dispatch_events/available_orders` trên Firebase RTDB + chu kỳ làm mới 3s; khi một shipper nhận đơn thành công sẽ phát tín hiệu RTDB loại ngay đơn đó khỏi màn hình các shipper khác, đồng thời nếu có va chạm cùng lúc thì phản hồi `409` từ server sẽ khóa nút, loại đơn đã mất và hiện Toast thông báo ngay.
- **Android — Bản đồ MapLibre hiển thị Vị trí số `1` (Quán) và số `2` (Khách) (`ShipperMapView.kt`, `ShipperOrderDetailScreen.kt`, `CustomerInfoCard.kt`, `ItemsBillCard.kt`, `MainRouteContainerShipper.kt`)**:
  - Tạo marker ghim đánh số rõ ràng: **`①` (xanh dương `#2159BC` — Quán)** và **`②` (đỏ `#DC2626` — Khách hàng)** cùng chấm xanh vị trí tài xế (nếu có GPS), không chặn hiển thị bản đồ xem trước đơn khi chưa khóa GPS.
  - Khi nhấn vào bất kỳ đơn chờ nào sẽ mở `ShipperOrderDetailScreen` kèm bản đồ MapLibre tự căn khung hiển thị trọn vẹn **① Quán**, **② Khách** và đường tuyến OSRM thực tế, bảng chú thích ①→②, chi tiết tiền nhận/km/COD-CK và nút **`Nhận giao đơn này (+...đ)`** (tự cảnh báo nếu tài xế khác vừa nhận đơn trong lúc đang xem).
- **Kiểm thử local**: `php -l` sạch; `foodhub_lifecycle_acceptance_test.php` **59/59 PASS**; `foodhub_finance_and_dish_review_test.php` **165/165 PASS**; Gradle `assembleAlwaysdataDebug testAlwaysdataDebugUnitTest testLocalDebugUnitTest`: **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`). Chưa test trực tiếp trên điện thoại vật lý.

## Hoàn thiện Tách biệt Đánh giá Nhà hàng vs Tài xế, Tối ưu Badge Phí Ship & Mở Hồ sơ Món ăn từ Trang Quán — 30/11/2026

- **Chẩn đoán chính xác 2 lỗi gặp trên máy thật (`alwaysdataDebug`)**:
  - Lỗi `"Chỉ tài khoản cửa hàng được quản lý món"` khi bấm `"Đánh giá món này"` và lỗi `"API route chưa được hỗ trợ"` ở Dashboard Admin đều do bản `alwaysdataDebug` gọi API live trên Alwaysdata (`https://chinh.alwaysdata.net/food-delivery-api/api/`), nơi **chưa được đồng bộ** file migration `20261129_dish_reviews_and_platform_finance.sql` cùng các route mới (`POST /dishes/{id}/reviews`, `GET /admin/finance/*`). Trong mã nguồn local `backenddd/api/index.php`, cả 2 nhóm route đều đã hợp lệ và vượt qua test tự động.
- **Tách hoàn toàn Đánh giá Nhà hàng và Đánh giá Tài xế (2 ô nhận xét riêng & hiển thị riêng biệt 2 phía)**:
  - Database: bổ sung cột cộng thêm `reviews.driver_comment TEXT NULL AFTER comment` trong `backenddd/database/migrations/20261129_dish_reviews_and_platform_finance.sql` và `backenddd/database/schema.sql`.
  - Backend PHP (`ReviewFavoriteService.php`, `api/index.php`): `POST /reviews` lưu riêng `storeComment`/`comment` (cho Nhà hàng & `dish_reviews`) và `driverComment` (cho Tài xế, không bao giờ trộn vào đánh giá quán/món); bổ sung `GET /reviews?scope=driver` (chỉ trả số sao + `driverComment` của tài xế), `GET /reviews?scope=restaurant` (cho chủ quán xem riêng đánh giá của quán) và trả `ratingAvg` + `ratingCount` riêng của tài xế trong `GET /drivers/me`.
  - Android:
    - `OrderDetailScreen.kt` (`CustomerReviewDialog`): chia thành **2 thẻ nhập liệu tách biệt** — (1) Đánh giá Nhà hàng + chấm sao từng món + ô `"Nhận xét gửi Nhà hàng"`, và (2) Đánh giá Tài xế + ô `"Nhận xét gửi Tài xế"`.
    - `ShipperProfileViewModel.kt` & `ShipperProfileScreen.kt`: hiển thị số sao trung bình + số lượt đánh giá tài xế và danh sách `"Đánh giá khách hàng dành cho tài xế"` riêng biệt (`GET reviews?scope=driver`).
    - `RestaurantProfileViewModel.kt`, `ProfileStatsSection.kt`, `RestauranProfileScreen.kt`, `RestaurantInfoManageCard.kt`, `RestaurantManageScreen.kt`: hiển thị số sao thực tế của quán (thay giá trị cố định `4.8/5.0`) và danh sách đánh giá khách gửi riêng cho nhà hàng & món ăn.
- **Tối ưu layout hiển thị Phí Ship trên trang Nhà hàng và thẻ Trang chủ (`RestaurantInfoUserCard.kt`, `RestaurantItem.kt`)**:
  - Sửa lỗi badge `"Ship 15.000đ"` bị ép dọc thành từng ký tự khi chuỗi `★ 4.8 (163 đánh giá)` dài: tách thành 2 hàng gọn gàng (Hàng 1: số sao `weight(1f)` bên trái + badge `"Ship ..."` cố định 1 dòng `maxLines = 1, softWrap = false` bên phải; Hàng 2: thời gian giao & khoảng cách).
- **Nhấn vào món ăn trong hồ sơ Nhà hàng → mở trang Chi tiết/Hồ sơ món (`DishRowUserItem.kt`, `RestaurantDetailScreen.kt`, `MainRouteContainerUser.kt`)**:
  - Bấm vào thẻ món ăn chuyển thẳng sang `dish_detail/{dishId}` (có xem mô tả, chọn tùy chọn món và xem/gửi đánh giá món), trong khi nút `+` vẫn giữ chức năng thêm nhanh vào giỏ; bổ sung hiển thị số sao món (`ratingAvg`/`ratingCount`) trên từng dòng món.
- **Kiểm thử local & Trạng thái đồng bộ live TiDB Cloud + Alwaysdata (30/11/2026)**:
  - **Đã kiểm thử tự động trên máy local**: `php -l` (PHP 8.2.29) 0 lỗi; `foodhub_finance_and_dish_review_test.php` **165/165 PASS** (gồm Scenario 18 xác minh tách biệt `storeComment` vs `driverComment`, `GET /reviews?scope=driver` và `GET /reviews?scope=restaurant`); `foodhub_lifecycle_acceptance_test.php` **59/59 PASS**; Gradle `assembleAlwaysdataDebug testAlwaysdataDebugUnitTest testLocalDebugUnitTest`: **`BUILD SUCCESSFUL`** (APK: `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`).
  - ✅ **Đã sao lưu & đồng bộ live lên TiDB Cloud (`food_delivery_app`) + Alwaysdata (`chinh.alwaysdata.net`)**:
    - Backup đầy đủ DDL TiDB (`tidb-schema-before.json`) + `30` tệp PHP cũ tại `/home/chinh/private/foodhub/backups/upgrade-20261130-040303` (giữ nguyên `/home/chinh/private/foodhub/config.local.php`).
    - Đã chạy thành công migration `20261129` trên TiDB Cloud: tổng **57 bảng**, `missing_auto_increment = 0`, bảo toàn 100% số dòng (`users=23, stores=15, dishes=129, orders=18, payments=18, vouchers=8, deliveries=18`), bổ sung `reviews.driver_comment` và seed an toàn `BASELINE_NO_FEE` (`0%`/`0đ`, `active`) + `FH_STD_2026_V1` (`10%`/`2.000đ`, `pending_approval`).
    - Đã đồng bộ nguyên tử **33 tệp PHP** (`php_lint_verified = true`, `checksums_verified = true`, đã xóa cache JSON cũ và chạy thử `ScheduledOrderDispatcher::runOnce()`).
    - ✅ **Đã sao lưu & đồng bộ snapshot phí cho toàn bộ 18 đơn hàng cũ (`sync-historical-snapshots.py`) + kích hoạt `FH_STD_2026_V1` cho đơn mới** (backup tại `/home/chinh/private/foodhub/backups/backfill-20261130-043752/finance-before-backfill.json`):
      - Chính sách lịch sử `FH_HIST_BACKFILL_V1` (`10%` hoa hồng quán, `0đ` phí dịch vụ khách khớp đúng số tiền khách đã trả trên đơn cũ, `85%` tài xế, `is_locked = 1`) áp dụng cho 18 đơn cũ (`balance_check_delta_vnd = 0` trên toàn bộ 18/18 đơn, `0` đơn lệch, `0` đơn `legacy_unallocated`).
      - Chính sách chuẩn `FH_STD_2026_V1` (`10%` hoa hồng, `2.000đ` phí dịch vụ, `85%` tài xế) đã được phê duyệt kích hoạt (`active`) cho tất cả đơn hàng mới phát sinh từ 30/11/2026.
      - Kết quả đối chiếu toàn thời gian live trên Dashboard Admin (`11` đơn hoàn tất; `4` đơn hủy bị `voided_cancelled = 0đ`; `3` đơn chờ giữ `quoted_obligation = 0đ`): Tổng giá trị món gộp `2.038.000đ`, Tổng giá trị đơn hoàn tất `2.193.000đ`, **Thu nhập phí ròng FoodHub `236.800đ`** (`203.800đ` hoa hồng 10% + `33.000đ` chênh lệch phí giao 15%), Khuyến mãi sàn tài trợ `65.000đ`, **Lãi đóng góp chốt `171.800đ`** (take rate `11.62%`), Phải trả nhà hàng `1.834.200đ`, Phải trả shipper `187.000đ`, COD tài xế giữ hộ `2.193.000đ`.
    - Đã xác minh live HTTPS (`backenddd/deploy/verify-live-upgrade.py`): `GET /api/` 200 (`database: connected`), chặn 403 trên `config.local.php` & `tools/dispatch-scheduled-orders.php`, chặn 401 cho ẩn danh & chữ ký PayOS sai, và trả `200 OK` cho toàn bộ route mới của 4 vai trò (`GET /admin/finance/summary`, `/admin/finance/daily`, `/admin/fee-policies` (`3` phiên bản), `/admin/merchant-settlements`, `GET /dishes/{id}/reviews`, `GET /reviews?scope=driver`, `GET /reviews?scope=restaurant`, `GET /stores/mine/finance`, `GET /drivers/me` kèm `ratingCount`).
  - **Bước tiếp theo cho người dùng**: Cài lại file APK mới (`app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk` hoặc bấm **Run ▶** trong Android Studio) lên điện thoại thật để kiểm tra trực tiếp giao diện mới (chưa test thao tác tay trên điện thoại vật lý trong phiên tự động này).

## Nâng cấp Hệ thống Tài chính & Đối soát Quản trị Admin FoodHub + Đánh giá Món ăn sau khi Nhận hàng & Điểm sao Trung bình Cửa hàng — 28/11/2026

- **Đánh giá món ăn có điều kiện đơn hoàn tất & trung bình cộng điểm sao cửa hàng (`dish_reviews`, `ReviewFavoriteService.php`, `DishDetailScreen.kt`, `OrderDetailScreen.kt`, `RestaurantItem.kt`, `RestaurantInfoUserCard.kt`)**:
  - Bảng mới `dish_reviews` (`UNIQUE(order_id, dish_id)`) và các route `GET/POST/PATCH /api/dishes/{id}/reviews` + mở rộng `POST /api/reviews` (`dishRatings`): chỉ cho phép khách hàng gửi đánh giá món ăn (`1–5` sao, nhận xét, ảnh tùy chọn) khi chính khách đó đã đặt món đó và đơn đã hoàn tất nhận hàng (`orders.status = 'completed'`, `orders.customer_id = viewer.id`, món có trong `order_items`); chặn rõ ràng khi đơn đang chờ thanh toán/chế biến/giao/đã hủy (`409 ORDER_NOT_COMPLETED`), khác chủ đơn (`403`) hoặc món không thuộc đơn (`422 DISH_NOT_IN_ORDER`).
  - `ReviewFavoriteService::recomputeStoreAndDriverRatings()` tính `stores.rating_avg` và `stores.rating_count` bằng **trung bình cộng số học chính xác (`AVG`)** của toàn bộ đánh giá hiển thị (`moderation_status = 'visible'`) thuộc cửa hàng đó (gồm `dish_reviews` và các `reviews` đơn không trùng món), đồng thời tự tính lại ngay khi chủ quán phản hồi hoặc Admin ẩn/khôi phục đánh giá.
  - Trên Android: `DishDetailScreen.kt` kiểm tra điều kiện đánh giá trực tiếp từ server (`DishReviewEligibilityDto`), cho chấm sao/nhận xét ngay trên trang món khi đủ điều kiện (hoặc hiển thị thông báo tiếng Việt thân thiện khi chưa nhận món / đã đánh giá), đồng thời cập nhật tức thì điểm sao món & điểm sao trung bình quán; `OrderDetailScreen.kt` cho đánh giá từng món đã nhận ngay trên dòng món và trong hộp thoại đánh giá đơn; `RestaurantItem.kt`, `RestaurantInfoUserCard.kt` và `RestaurantDetailScreen.kt` hiển thị điểm trung bình và số lượt đánh giá thực tế.
- **Hệ thống Tài chính Nền tảng, Chính sách phí có phiên bản, Đối soát Nhà hàng & Sổ công nợ Shipper (`20261129_dish_reviews_and_platform_finance.sql`, `FinancialEngineService.php`, `MerchantSettlementService.php`, `AdminFinanceService.php`, `ShipperLedgerService.php`)**:
  - **Không gọi `Order.totalPrice` là doanh thu FoodHub; không gọi lãi đóng góp là lợi nhuận ròng**: tách bạch hoàn toàn (1) Quy mô giao dịch (`itemsGrossVnd`, `completedOrderValueVnd` — đổi nhãn thành *"Tổng giá trị đơn hoàn tất"*), (2) Thu nhập phí ròng FoodHub (`merchantCommissionVnd + customerServiceFeeVnd + deliverySpreadVnd - feeReversalsVnd`, hiển thị tách riêng `shippingFeeGross` và `driverPayable` không cộng trùng), (3) Chi phí biến đổi (`platformPromoCostVnd` chỉ tính voucher sàn tài trợ, `knownPaymentProcessingCostVnd` tách bạch `'known'` vs `'unknown'` không tự gán `0đ`, thưởng shipper, bồi hoàn sàn chịu), (4) Lãi đóng góp tạm tính vs Lãi đóng góp chốt (`null` khi còn đơn online chưa đối soát phí cổng) + tách riêng đơn cũ `legacy_unallocated`, và (5) Công nợ phải trả nhà hàng, phải trả shipper, COD phải thu từ shipper (tiền giữ hộ, không coi là tiền mặt trong ngân hàng) và dòng tiền thực thu/thực chi.
  - **Chính sách phí có phiên bản (`fee_policy_versions`) & Thỏa thuận riêng theo quán (`store_commission_agreements`)**: seed an toàn `BASELINE_NO_FEE` (`0%` hoa hồng, `0đ` phí dịch vụ, `85%` tài xế) ở trạng thái `active` và `FH_STD_2026_V1` (`10%` hoa hồng, `2.000đ` phí dịch vụ, `85%` tài xế) ở trạng thái `pending_approval` để **không tự động thu phí trên production khi chưa có phê duyệt của Admin**; khóa bất biến `is_locked = 1` không sửa ngược đơn cũ; thỏa thuận quán `pending_confirmation` không khấu trừ tiền quán trước khi xác nhận.
  - **Đồng bộ báo giá Checkout thường & AI (`POST /api/orders/quote`, `CartScreen.kt`, `CartViewModel.kt`, `MealAdvisorScreen.kt`)**: hiển thị rõ `Phí dịch vụ nền tảng` và nguồn tài trợ voucher trước khi khách bấm đặt; kiểm chứng `expectedTotal` + `expectedPolicyCode` (`409 PRICE_CHANGED` / `quote_superseded`) nếu chính sách hoặc giá món thay đổi trước lúc chốt đơn.
  - **Đối soát Nhà hàng (`MerchantSettlementService`) & Chống ghi trùng Shipper (`ShipperLedgerService`)**: chốt kỳ nhà hàng sang `closed_pending_payout` (không bao giờ tự đánh dấu `paid`), ghi nhận chi trả một phần/toàn phần/đảo lệnh chi với `UNIQUE(idempotency_key)` + `payload_hash` + `SELECT ... FOR UPDATE` (có kiểm tra lại `idempotency_key` sau khi giữ khóa dòng để chống race condition ở khoản thanh toán cuối) + `referenceCode`; trang `RestaurantRevenueDetailScreen.kt` hiển thị minh bạch tiền bán món gộp vs hoa hồng vs thực nhận ròng và cho phép gửi yêu cầu kiểm tra chênh lệch (`POST /stores/mine/settlement-inquiries`).
  - Tài liệu mô hình tài chính đầy đủ: `docs/FINANCIAL_MODEL.md`.
- **Trạng thái kiểm thử & ranh giới môi trường (QUAN TRỌNG)**:
  - **Đã kiểm thử tự động trên máy local**:
    - `php -l` sạch 100% toàn bộ 62 tệp PHP trong `backenddd/`.
    - Bộ kiểm thử mới `backenddd/tests/foodhub_finance_and_dish_review_test.php`: **153/153 assertions PASS** (kiểm chứng ví dụ toán học `100k/10k/90k/9k/81k/20k/17k/2k/5k/107k/9k/8k`, đồng nhất AI == Đặt thường, bất biến chính sách cũ, đơn `pending_payment` không ghi nhận doanh thu, COD tạo khoản phải thu shipper, chống lặp hoàn tất & webhook, hủy đơn trước hoàn tất, hoàn tiền toàn phần/một phần/chặn vượt trần, tách `unknown` vs `known` phí cổng, đối soát/đảo giao dịch quán & shipper, đơn lịch sử `legacy_unallocated`, RBAC `403`/ẩn biên lợi nhuận nội bộ, tổng biểu đồ ngày == tổng kỳ trên 7 bộ lọc, xuất 4 loại CSV UTF-8 BOM, ca biên và đơn xuyên nửa đêm).
    - Bộ kiểm thử đồng thời 2 tiến trình thật trên MySQL/MariaDB InnoDB (`backenddd/tests/foodhub_mysql_concurrency_test.php` trên `10.4.32-MariaDB`, schema tạm tự dọn sạch): **9/9 assertions PASS** (kiểm chứng khóa hàng `FOR UPDATE` + chống vượt số dư + chống ghi trùng `idempotencyKey` đồng thời + chống ghi nhận hoàn tất đơn 2 lần).
    - Toàn bộ các bộ kiểm thử hồi quy PHP trước đó và Gradle build APK + JUnit (`AdminFinanceLogicTest`, `AdminRevenueSummaryTest`, `CartLifecycleAndIsolationTest`, ...).
  - ⚠️ **CHƯA chạy migration `20261129_dish_reviews_and_platform_finance.sql` lên TiDB Cloud (`food_delivery_app`) và CHƯA đẩy đợt tệp tài chính/đánh giá món mới này lên Alwaysdata** (tuân thủ nghiêm ngặt quy định không tự chạy migration mới hay tự bật thu phí trên production khi chưa được người dùng xác nhận triển khai). Chưa kiểm thử thao tác chạm trực tiếp trên điện thoại vật lý.

## Nâng cấp Chuẩn hóa 8 Giai đoạn Nghiệp vụ & Kiến trúc FoodHub (Đơn hàng • Thanh toán/Hoàn tiền • Giỏ hàng/Tùy chọn • Khiếu nại • Hẹn giờ/Nhà hàng • Đối soát Shipper/COD • Đánh giá/Yêu thích) — 28/11/2026

- **Giai đoạn 1 — Chuẩn hóa vòng đời đơn hàng, chống trùng đơn & đồng nhất Đặt thường / AI (`backenddd/domain/OrderDomainService.php`, `OrderLifecycleService.php`, `AiOrderDraftService.php`)**:
  - Máy trạng thái đơn dùng chung (`pending_payment -> pending -> processing -> accepted -> shipping -> completed | cancelled`) trong transaction có khóa hàng `SELECT ... FOR UPDATE`: chặn nhảy bước không hợp lệ (`INVALID_STATE_TRANSITION`), chặn khách hủy đơn đã chế biến/đang giao/hoàn tất, chặn quán sửa đơn quán khác, chặn shipper cập nhật đơn không thuộc mình, chặn đơn `payos` chưa `paid` đi vào xử lý/giao/hoàn tất (`ONLINE_PAYMENT_UNPAID`), xử lý lặp idempotent không cộng trùng `completed_trips` hay bút toán tiền, và bắt buộc Admin nhập lý do (`reason`) kèm ghi nhật ký khi can thiệp.
  - Chống tạo đơn trùng cho `POST /api/orders` qua bảng `order_idempotency` (`UNIQUE(user_id, idempotency_key)` + `payload_hash` SHA-256): gửi lại cùng khóa và cùng nội dung trả về đúng đơn đã tạo; cùng khóa nhưng khác nội dung trả `409 IDEMPOTENCY_PAYLOAD_MISMATCH`. Android (`CartViewModel.kt`) khóa nút khi đang gửi, giữ nguyên `idempotencyKey` qua lỗi mạng/timeout và chỉ xóa giỏ sau khi xác nhận server trả `orderId`.
  - Đồng nhất toàn bộ kiểm chứng trạng thái mở cửa quán, giờ hẹn giao, tồn kho món, tùy chọn món + phụ thu, phí ship theo km, kiểm tra `expectedTotal`/`expectedUnitPrice` (`409 PRICE_CHANGED`) và voucher giữa `POST /api/orders` thường và `AiOrderDraftService`. Đơn `payos` (`pending_payment`) chỉ gửi thông báo đơn mới cho quán sau khi thanh toán được xác nhận.
- **Giai đoạn 2 — Hủy đơn, Thanh toán PayOS, Hoàn tiền thủ công có kiểm toán & `AdminPaymentScreen` (`backenddd/domain/PaymentRefundService.php`, `AdminPaymentScreen.kt`)**:
  - Tách bạch trạng thái đơn (`orders.status`), trạng thái thanh toán (`payments.status`) và hồ sơ hoàn tiền (`refund_requests` + `refund_request_logs`). Không bao giờ tự đánh dấu `refunded` chỉ vì đơn bị hủy; chỉ chuyển sang `refunded` khi Admin cung cấp mã tham chiếu bằng chứng hoàn tiền (`refundReference`) + ghi chú kiểm toán.
  - Tái sử dụng link/QR PayOS còn hiệu lực (`< 25 phút`, `reused: true`) khi khách rời màn hình `PaymentScreen` rồi quay lại.
  - Siết chặt `/api/payos/webhook`: xác minh HMAC, khóa hàng theo thứ tự cố định `orders -> payments`, chống xử lý lặp qua `payment_webhook_events`, kiểm chứng khớp số tiền; **khi webhook đến muộn sau khi đơn đã hủy, tuyệt đối không tự mở lại đơn** mà ghi nhận tiền về và mở yêu cầu hoàn tiền đối soát (`late_webhook_after_cancel`).
  - Hoàn lượt voucher đúng 1 lần (`order_vouchers.voucher_state = 'restored'`) khi hủy đơn chưa hoàn tất; không hoàn lượt nếu đơn đã `completed`; khóa hàng `FOR UPDATE` chống vượt `usage_limit` ở lượt cuối.
  - Hoàn thiện `AdminPaymentScreen.kt` + khôi phục tab `NavigationAdmin.Payments`: dữ liệu giao dịch thật, lọc theo ngày/phương thức/trạng thái/từ khóa, xem chi tiết đơn, xử lý yêu cầu hoàn tiền có lịch sử kiểm toán, trạng thái loading/lỗi/rỗng/thử lại.
- **Giai đoạn 3 — Giỏ hàng bền vững cách ly tài khoản & Tùy chọn món End-to-End (`CartPersistenceStore.kt`, `CartViewModel.kt`, `DishOptionService.php`, `DishDetailScreen.kt`, `RestaurantMenuScreen.kt`)**:
  - Lưu giỏ cục bộ bền vững bằng SQLite (`SqliteCartPersistenceStore`) phân tách theo `SHA-256(uid)`: khôi phục sau khi process bị đóng, xóa sạch trên RAM khi đăng xuất và tuyệt đối không lộ giỏ sang tài khoản khác; giữ quy tắc 1 nhà hàng/đơn (hỏi xác nhận trước khi thay giỏ bằng món quán khác); kiểm tra lại giá/món ngừng bán/quán đóng cửa khi khôi phục kèm `revalidationSeq` chống kết quả cũ ghi đè.
  - Hoàn thiện quản lý nhóm tùy chọn món cho Nhà hàng (`GET/POST/PUT/DELETE dishes/{id}/option-groups`: size/topping, bắt buộc/tùy chọn, `minSelect`/`maxSelect`, phụ thu, còn/hết bán) và giao diện chọn tùy chọn của Khách trên `DishDetailScreen.kt`; cùng 1 món khác tùy chọn tách thành 2 dòng giỏ riêng (`lineKey`), server kiểm chứng và lưu snapshot vào `order_item_options`.
- **Giai đoạn 4 — Khiếu nại & Hỗ trợ dữ liệu thật (`ComplaintService.php`, `AdminComplaintScreen.kt`, `OrderDetailScreen.kt`)**:
  - Thay thế hoàn toàn dữ liệu mẫu cố định trên `AdminComplaintScreen.kt` bằng API thật (`GET/POST/PATCH /api/complaints` + `complaint_logs`). Khách tạo khiếu nại từ đơn của mình (chọn danh mục lý do, mô tả, đính kèm tối đa 5 ảnh HTTPS/Cloudinary, chống gửi trùng `idempotencyKey`), theo dõi trạng thái và mở lại theo quy tắc (7 ngày, tối đa 2 lần). Admin tìm kiếm/lọc, phân công người xử lý, phản hồi (đồng bộ sang hội thoại hỗ trợ `conversations`), ghi kết quả/đóng khiếu nại và can thiệp đơn hàng có lý do bắt buộc.
- **Giai đoạn 5 — Hẹn giờ giao có cấu trúc, Tác vụ nền Alwaysdata & Quản lý nhà hàng (`StoreHoursService.php`, `backenddd/tools/dispatch-scheduled-orders.php`)**:
  - Lưu giờ hẹn có cấu trúc tại `orders.scheduled_for` (thống nhất múi giờ `Asia/Ho_Chi_Minh` `+07:00`), kiểm tra lịch mở cửa tuần (`store_opening_hours`), giờ nghỉ giữa ca (`break_start`/`break_end`), tạm đóng cửa (`closed_until`), `avg_prep_minutes` và khoảng đặt trước 30 phút–72 giờ.
  - Hiển thị nhãn `⏰ Hẹn giao` trên UI Khách/Nhà hàng/Shipper; giữ đơn hẹn giờ tương lai ngoài `GET /orders/available` và chặn `acceptDelivery` quá sớm cho tới cửa sổ chuẩn bị/điều phối; bổ sung cron script idempotent `backenddd/tools/dispatch-scheduled-orders.php` (`prep_reminded_at`, `dispatch_opened_at`, cảnh báo khi quán đóng đột xuất) và phân quyền `store_staff`.
- **Giai đoạn 6, 7 & 8 — Giao hàng/OTP, Sổ cái Shipper vs COD, Đánh giá/Yêu thích & Kiến trúc (`ShipperLedgerService.php`, `ReviewFavoriteService.php`, `ShipperEarningsScreen.kt`)**:
  - Tiết lưu cập nhật GPS của Shipper (8 giây / 10m + `updatedAt`), tự ngắt khi kết thúc đơn; cache tuyến OSRM kèm timeout 3,5 giây + fallback không làm đổi `orders.delivery_fee`; hỗ trợ mã OTP giao hàng 6 số băm HMAC (`POST/PATCH deliveries/{orderId}/otp`, tối đa 5 lần thử, hết hạn 6h, không lộ OTP vào log).
  - Sổ cái tài xế (`driver_ledger_entries` `UNIQUE(order_id, entry_type)` + `settlement_periods`) và `ShipperEarningsScreen.kt` tách bạch rõ: Phí giao khách trả, Thu nhập ròng tài xế (85%), Tiền thu hộ COD phải nộp (`driver_payable`), Điều chỉnh và Kỳ đối soát.
  - Hoàn thiện API & UI Đánh giá đơn hoàn tất (`reviews` `UNIQUE(order_id)`, tự tính lại `stores.rating_avg`, chủ quán phản hồi, Admin kiểm duyệt) và Yêu thích quán (`favorites` + nút tim trên `RestaurantDetailScreen.kt` kèm cảnh báo quán ngừng nhận đơn); tạm dừng vòng lặp polling khi màn hình vào nền (`Lifecycle.State.STARTED`); tách biệt rõ tập mẫu JSONL, bộ kiểm thử đánh giá và fine-tuning trọng số trong `docs/AI_ASSISTANT_TRAINING.md`; quản lý nâng cấp DB bằng 2 file migration có phiên bản (`20261128_*.sql`), không chạy `ALTER TABLE` tự động trong HTTP request.
- **Trạng thái kiểm thử & triển khai thực tế (cập nhật sau đồng bộ live 28/11/2026)**:
  - **Đã kiểm thử tự động trên máy local**: `php -l` sạch 100% toàn bộ `backenddd/`; bộ test nghiệm thu `backenddd/tests/foodhub_lifecycle_acceptance_test.php` (**59/59 PASS**) cùng toàn bộ 14 bộ test PHP hồi quy (**tổng 15/15 suite PHP PASS 100%**); unit test Android mới `CartLifecycleAndIsolationTest.kt` + build Gradle `assembleAlwaysdataDebug`, `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest` (`BUILD SUCCESSFUL`).
  - ✅ **Đã sao lưu & đồng bộ live lên TiDB Cloud (`food_delivery_app`) + Alwaysdata (`chinh.alwaysdata.net`)**:
    - Backup đầy đủ DDL TiDB (`tidb-schema-before.json`) + 20 tệp PHP cũ tại `/home/chinh/private/foodhub/backups/upgrade-20261128-051013` (giữ nguyên `/home/chinh/private/foodhub/config.local.php`).
    - Đã chạy thành công 8 bảng mới (`order_idempotency`, `refund_requests`, `refund_request_logs`, `complaints`, `complaint_logs`, `settlement_periods`, `driver_ledger_entries`, `reviews`) + 18 cột/index cộng thêm trên TiDB Cloud (`total_tables = 47`, `missing_auto_increment = 0`, bảo toàn nguyên vẹn 100% dữ liệu hiện có: `users=23`, `stores=15`, `dishes=129`, `orders=17`, `payments=17`, `vouchers=8`, `deliveries=17`).
    - Đã đồng bộ nguyên tử **30 tệp PHP** (gồm cả bản nâng cấp AI 500 mẫu + 8 giai đoạn nghiệp vụ) lên `/home/chinh/www/food-delivery-api` (`php_lint_verified = true`, `checksums_verified = true`, đã xóa cache JSON cũ và chạy thử `ScheduledOrderDispatcher::runOnce()`).
    - Đã xác minh live HTTPS (`backenddd/deploy/verify-live-upgrade.py`): `GET /api/` 200 (`database: connected`), chặn 403 trên `config.local.php` & `tools/dispatch-scheduled-orders.php`, chặn 401 cho ẩn danh & chữ ký PayOS sai, và trả `200 OK` cho các route mới của cả 4 vai trò (`GET /payments`, `/refund-requests`, `/complaints`, `/dishes/{id}` kèm `optionGroups`, `/favorites`, `/reviews`, `/stores/mine/hours`, `/stores/mine/staff`, `/drivers/me/ledger`, `POST /ai/meal-advisor` ngoài phạm vi cho phép).
  - **Việc người dùng cần thao tác thêm ngoài môi trường CLI**:
    1. Nhấn **Run ▶** trong Android Studio (hoặc cài file APK `app/build/outputs/apk/alwaysdata/debug/app-alwaysdata-debug.apk`) lên điện thoại thật để trải nghiệm giao diện mới (chưa test thao tác tay trên điện thoại vật lý trong phiên tự động này).
    2. Trong trang quản trị Alwaysdata (**Advanced → Scheduled tasks**), có thể thêm 1 tác vụ định kỳ mỗi 5 phút (`*/5 * * * *`) loại **Command** với lệnh `php /home/chinh/www/food-delivery-api/tools/dispatch-scheduled-orders.php` để tự động nhắc bếp và mở điều phối đơn hẹn giờ.

## Nâng cấp Đọc hiểu AI Hỗ trợ 500 Mẫu Hội thoại, Phản hồi "Ngoài phạm vi cho phép" & Đồng bộ Nút Robot 3D Đa Vai trò — 28/11/2026

- **Nâng cấp bộ đọc hiểu tiếng Việt & tri thức vận hành FoodHub AI (`backenddd/ai/`)**:
  - `FoodHubKnowledgeBase.php`: Khử nhập nhằng ngữ cảnh cho từ viết tắt dễ đụng độ (`quen mk` → `quen mat khau` còn `cho mk hoi` → `cho minh hoi`; `tt online` → `thanh toan online`; `dang nhap tk` → `tai khoan`; phương ngữ `tới mô`/`ở mô`/`răng rứa`/`bữa ni`; viết tắt `vch`/`mgg`/`shiper`/`ktra`); mở rộng từ **24 lên 45 chủ đề tri thức** cho Khách hàng, Nhà hàng và Shipper (đặt lại đơn cũ 1 chạm, hẹn giờ giao trước, gợi ý món kèm mở voucher, hỏi MoMo/ZaloPay/Visa, lỗi quét QR PayOS, lịch sử thanh toán, quy định hủy đơn đang chế biến, giao chung cư/văn phòng, đặt hộ người thân, từ chối mua đồ ngoài đơn, minh bạch phí ship khi mưa, quyền riêng tư cá nhân hóa AI, kênh hỗ trợ chính thức trong app, quy trình đơn/bản đồ Nhà hàng, bật Online & quy tắc thu nhập phí giao vs COD/PayOS của Shipper).
  - `FoodHubSupport.php`: Mở rộng nhận diện ý định câu hỏi đời thường và tự động tính phí giao hàng chính xác ra VND khi khách nêu số km cụ thể (ví dụ `4.2 km` → `35.000đ`, `2.8 km` → `15.000đ`).
- **Nhận diện câu hỏi không đọc hiểu được / ngoài lĩnh vực và phản hồi thân thiện "ngoài phạm vi cho phép"**:
  - Bổ sung `FoodHubKnowledgeBase::detectOutOfScope()`, `friendlyOutOfScopeReply()`, phân loại `out_of_scope` trong `MealAdvisor::supportTopic()`, lọc tín hiệu thực đơn `MenuKnowledge::hasFoodOrMenuSignal()` trong `meal-advisor-route.php` và chốt chặn (guardrail) trong `MealAdvisor::humanizeSupport()` + `FoodHubSystemPrompt.php`.
  - Khi người dùng gửi câu hỏi ngoài lĩnh vực FoodHub (toán/lý/hóa, viết code, giá vàng/bitcoin/chứng khoán, bóng đá/xổ số, đặt vé máy bay/khách sạn/xe ôm chở người, tử vi/bói toán, kê đơn thuốc, quảng cáo ngoài...) hoặc chuỗi ký tự vô nghĩa (`asdfgh...`, `???`), AI trả lời lịch sự, ấm áp có nêu rõ **"ngoài phạm vi cho phép"** và gợi ý các việc hỗ trợ được theo đúng vai trò (`customer`, `seller`, `driver`, `admin`).
- **Mở rộng tập dữ liệu huấn luyện lên 500 mẫu hội thoại (`docs/AI_TRAINING_DATASET.jsonl`)**:
  - Bổ sung thêm 200 mẫu hội thoại mới (dòng `301–500`, nâng tổng lên đúng **500 mẫu JSONL độc lập**, 0 dòng trùng lặp, 0 câu mở đầu trùng lặp, gồm cả hội thoại đơn lượt và đa lượt) và cập nhật `docs/AI_ASSISTANT_TRAINING.md`, `docs/API.md`.
- **Xóa mục `"Hôm nay muốn ăn gì?"` & đồng bộ biểu tượng Robot AI chiều sâu 3D cho Khách hàng, Nhà hàng và Shipper**:
  - Tạo mới `app/src/main/java/com/example/dacs_3_composer/core/ui/FoodHubAiFab.kt` (`Icons.Filled.SmartToy`, khối cầu chuyển sắc xanh 3 lớp có chiều sâu, viền kính phản sáng, quầng hào quang chuyển động nhẹ, hiệu ứng nhấn đàn hồi và chấm xanh hoạt động).
  - `HomeScreen.kt` & `MainRouteContainerUser.kt`: Xóa thẻ `"Hôm nay muốn ăn gì?"` trên Trang chủ Khách hàng, gắn `FoodHubAiFab` nổi ở góc dưới phải khi đang ở Trang chủ (`home`).
  - `MainRouteContainerRestaurant.kt` & `MainRouteContainerShipper.kt`: Thay thế nút FAB phẳng cũ của Nhà hàng và nút chữ `"Trợ lý FoodHub"` của Shipper bằng cùng `FoodHubAiFab` đồng bộ 100%; đồng bộ biểu tượng `SmartToy` kèm chấm xanh lên thanh tiêu đề `MealAdvisorScreen.kt`.
- **Kiểm thử đã xác nhận (trên máy local — chưa đồng bộ bản PHP mới lên Alwaysdata và chưa chạy trực tiếp trên điện thoại thật)**:
  - PHP: `php -l` sạch trên toàn bộ `backenddd/ai/*.php`; chạy toàn bộ **14 bộ unit/integration test PHP** (`foodhub_vietnamese_context_test.php` **115/115 PASS**, `foodhub_conversation_120_test.php` **120/120 PASS**, `foodhub_phase4_personalization_120_test.php` **120/120 PASS**, `foodhub_phase5_quality_120_test.php` **120/120 PASS**, `foodhub_ordering_agent_150_test.php` **175/175 PASS**, `foodhub_meal_quality_test.php` **82/82 PASS**, `meal_advisor_fast_test.php` **61/61 PASS**, `meal_advisor_test.php` **28/28 PASS**, `meal_chat_test.php` **26/26 PASS**, `menu_knowledge_test.php` **27/27 PASS**, `recommendation_system_test.php` **31/31 PASS**, `foodhub_support_test.php`, `foodhub_human_ai_test.php`, `foodhub_conversation_style_test.php`): **100% PASS**.
  - Android Gradle: `.\gradlew.bat assembleAlwaysdataDebug compileAlwaysdataDebugAndroidTestKotlin testAlwaysdataDebugUnitTest testLocalDebugUnitTest`: **BUILD SUCCESSFUL**. Lưu ý: `alwaysdataDebug` gọi API online trên Alwaysdata nên cần đồng bộ các tệp PHP `backenddd/ai/` lên Alwaysdata khi muốn áp dụng bộ đọc hiểu mới trên server online, và cài APK mới lên thiết bị để thấy giao diện nút Robot mới.

## Spring Boot — địa chỉ và luồng đơn hàng — 26/11/2026

- Thêm API `/api/addresses` CRUD, `/api/orders` GET/POST, `/api/orders/{id}` GET/PATCH, `/api/orders/available`, `/api/drivers/me` GET/PATCH và `/api/deliveries/{orderId}/accept` POST trong Spring Boot (`backend/src/main/java/com/example/backend/{address,order}/`).
- Tạo đơn/đổi trạng thái/nhận đơn dùng service `@Transactional`; đơn lấy giá món và voucher từ DB, tính phí giao theo quy tắc PHP, lưu order/items/payment/delivery/status log và thông báo DB cho quán/khách. Nhận đơn khóa tài xế và delivery để tránh gán trùng.
- Thêm alias `POST /api/users` để tương thích client Android hiện tại; vẫn dùng đồng bộ hồ sơ Firebase đã có.
- `.\gradlew.bat --no-daemon --console=plain compileJava` tại `backend/` thành công sau các thay đổi. Chỉ compile Java; chưa chạy test H2, chưa kết nối TiDB/Firebase/PayOS, chưa kiểm thử trên app.
- Đây chưa phải bản thay thế đủ mọi PHP route: CRUD quán/món/voucher, admin/users, payment/PayOS webhook, chat/FCM, activity/search, AI và recommendation vẫn còn thiếu hoặc chưa đủ hợp đồng. Không thay cấu hình kết nối hiện hữu.

## Khắc phục route đồng bộ hồ sơ khi chạy localDebug — 26/11/2026

- Android gọi `GET /users/me`, sau đó `POST /users` để đồng bộ hồ sơ; PHP hiện hỗ trợ cả `POST /users/me`.
- Nguyên nhân 404 local: `api/index.php` trim dấu `/` đầu URI rồi mới tìm `/api/`. Với `/api/users`, phần route còn lại là `api/users`, nên dispatcher hiểu nhầm `api` là resource và trả `API route chưa được hỗ trợ`.
- `backenddd/router.php` nay chuẩn hóa URI local `/api/*` thành `/food-delivery-api/api/*` trước khi require API index. Request hosting giữ nguyên. File tĩnh vẫn được chuyển cho PHP built-in server xử lý như trước.
- `backend.local.properties.example`, fallback trong `app/build.gradle.kts` và `docs/LOCAL_SETUP.md` dùng base URL local dạng `https://<ngrok-domain>/api/`. File cấu hình thật của máy không bị sửa.
- Đã chạy mô phỏng bộ tách URI không kết nối DB: `/api/users`, `/api/users/me` sau chuẩn hóa lần lượt thành routes `users`, `users/me`; `php -l backenddd/router.php` thành công.
- OPTIONS 204 chỉ xác nhận preflight/router, không kiểm tra dispatcher endpoint. Chưa thực hiện đăng nhập hoặc test API có xác thực trên thiết bị.

## Refactor Android — customer home presentation — 26/11/2026

- `HomeScreen` và `HomeViewModel` nằm trong `feature/customer/home/presentation/`; `home/components/` vẫn giữ nguyên vì được tái sử dụng.
- Hilt tạo HomeViewModel và cấp RecommendationRepository/FirebaseAuth. `HomeUiState` gom feed món, quán, category, lọc, thông tin người dùng/địa chỉ và loading; HomeScreen, notification và route phụ cập nhật theo state lifecycle.
- Logic nghiệp vụ và backend không đổi. Hồ sơ/địa chỉ/quán/món vẫn lấy qua `FoodHubClient`, sẽ tách repository/use case trong giai đoạn tiếp.
- Cập nhật import test `HomeFeedCompositionTest`; build `assembleDebug` và unit tests cho hai flavor đều thành công. Chưa test trên thiết bị.

## Refactor Android — customer search presentation — 26/11/2026

- `SearchScreen` và `SearchViewModel` nằm trong `feature/customer/search/presentation/`; component dùng chung ở `search/components/` được giữ do HomeScreen cũng dùng.
- `SearchViewModel` phát `SearchUiState` gộp danh sách nhà hàng, món và loading; `SearchScreen` dùng `collectAsStateWithLifecycle`.
- Tải danh sách quán/món vẫn gọi `FoodHubClient` trực tiếp. Ghi lịch sử tìm kiếm đã qua use case, repository, DTO và mapper.
- `assembleDebug`, `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest` thành công; chưa chạy trên thiết bị.

## Refactor Android — Giai đoạn 5 auth presentation — 26/11/2026

- Chuyển auth presentation vào `feature/auth/presentation/` (`AuthViewModel`, `AuthNavHost`, `LoginScreen`, `RegisterScreen`); repo không có `ui/auth/` cũ.
- AuthViewModel dùng `StateFlow<AuthUiState>` cho loading và channel `AuthUiEvent` cho thông báo/điều hướng; Login/Register nhận trạng thái để khóa nút và hiện tiến trình. AuthViewModel được Hilt tạo.
- Giữ luồng Firebase login/register, API đồng bộ hồ sơ, cache role, vai trò và điều hướng hiện tại. `Context` được truyền cho hàm tương tác Credential Manager/SharedPreferences, không lưu thành thuộc tính ViewModel.
- `assembleDebug`, `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest` thành công. Chưa xác minh đăng nhập thật trên thiết bị.

## Refactor Android — Giai đoạn 4 Hilt — 26/11/2026

- Hilt 2.60.1 được thêm bằng Gradle version catalog; vì AGP 9 bật Kotlin tích hợp sẵn, module dùng `com.android.legacy-kapt` (plugin `org.jetbrains.kotlin.kapt` không tương thích).
- `MainApplication` dùng `@HiltAndroidApp`, `MainActivity` dùng `@AndroidEntryPoint`; `SearchScreen` lấy `@HiltViewModel SearchViewModel` qua `hiltViewModel()`.
- Thêm các module Hilt cho network, repository binding, FirebaseAuth và dispatcher IO/Default/Main. Luồng lịch sử tìm kiếm được cấp `SearchHistoryApi`, `FirebaseAuth`, interface repository và use case qua DI.
- `FoodHubClient` chưa bị xóa: phần lớn màn hình/repository cũ vẫn gọi singleton này. Constructor không tham số của `RecommendationRepository` cũng còn để tương thích với caller cũ.
- Đã chạy `assembleDebug`: thành công cả `alwaysdataDebug` và `localDebug`; `testAlwaysdataDebugUnitTest` + `testLocalDebugUnitTest`: thành công. Chưa cài/chạy trên điện thoại.

## Refactor Android — Giai đoạn 1 network/config — 26/11/2026

- Tạo `app/src/main/java/com/example/dacs_3_composer/data/remote/NetworkModule.kt` để tạo OkHttp/Retrofit thống nhất; logger debug chỉ ghi method/status/thời gian hoặc loại exception, không ghi URL/path, query, body hay token.
- Thêm `AuthApi`, `OrderApi`, `RestaurantApi`; giữ `FoodHubApi` generic để caller cũ chưa phải đổi ngay.
- Debug manifest/resource cho phép cleartext phục vụ backend HTTP local; release tiếp tục chặn cleartext. Ngrok vẫn nên dùng HTTPS.
- Giữ nguyên flavor `local`/`alwaysdata`, URL BuildConfig, Firebase auth header và API contract.
- `assembleDebug`: thành công cho cả hai flavor. `testAlwaysdataDebugUnitTest` + `testLocalDebugUnitTest`: thành công. Task `testDebugUnitTest` riêng mơ hồ do hai flavor.
- Chưa chạy trên điện thoại. Caller chưa được chuyển sang API nhóm; sẽ làm theo từng feature ở giai đoạn sau.

## Refactor Android — Giai đoạn 2 domain — 26/11/2026

- Thêm `SearchQuery`, `SearchHistoryRepository`, `RecordSearchQueryUseCase`, `core/common/Result.kt` và `AppError` cho luồng ghi lịch sử tìm kiếm.
- `RecommendationRepository` implement interface domain; giữ hàm cũ và kết quả Boolean để không đổi luồng. `SearchViewModel` gọi use case cho thao tác này; phần tìm/lọc quán và món chưa đổi.
- Thêm hai unit test cho thành công và map IOException. `assembleDebug`, `testAlwaysdataDebugUnitTest` và `testLocalDebugUnitTest` đều thành công; chưa thử trên điện thoại.

## Refactor Android — Giai đoạn 3 DTO/error — 26/11/2026

- Luồng ghi lịch sử tìm kiếm dùng DTO/mapper và `SearchHistoryApi` riêng; các API khác chưa chuyển khỏi Gson `JsonObject`.
- `ErrorMapper` map `IOException`, `HttpException`, lỗi PHP `{error: ...}` và chuẩn `{code, message, details}` sang `AppError`. Error/body không được ghi log.
- Unit tests gồm ErrorMapper (IO, 422 legacy, 503 HTTP) và mapper DTO/domain. `assembleDebug`, `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest`: thành công; chưa chạy trên điện thoại.

## Đồng bộ hồ sơ Firebase và ngrok local — 25/11/2026

- Theo yêu cầu chuyển về AnChinGo: `app/google-services.json` dùng project `dacs3-anchin-go` (948126651845); `backenddd/config.local.php` trên máy cũng xác minh token từ `dacs3-anchin-go`, vẫn dùng TiDB `food_delivery_app`. Cấu hình private này bị Git bỏ qua.
- Đã thay `app/google-services.json` bằng `Downloads/google-services (2).json`. File xác nhận project `dacs3-anchin-go`, package đúng và có Android OAuth fingerprints cả `b3...` lẫn `aa...`; cấu hình backend local cũng là `dacs3-anchin-go`.
- Alwaysdata chưa được cấu hình/xác minh chuyển sang AnChinGo. Đổi app JSON hoặc config local không tự cập nhật server hosting.
- Backend local nối UID Firebase mới với hồ sơ TiDB cũ khi email trong token đã được Firebase xác minh và trùng email hồ sơ. Mỗi hàng người dùng vẫn giữ ID, quyền và quan hệ nghiệp vụ.
- `localDebug` dùng URL trong `backend.local.properties`; `alwaysdataDebug` vẫn gọi Alwaysdata.
- Local URL cần path `/food-delivery-api/api/` để API parser nhận đúng route. Đã thêm lại `backenddd/router.php` vì PHP built-in server không đọc `.htaccess`.
- Kiểm tra localhost `/food-delivery-api/api/` trả HTTP 200 và `database=connected` trên TiDB Cloud. Chưa thử đăng nhập Google hoặc đồng bộ hồ sơ thật.
- Tunnel chưa online trong môi trường công cụ: ngrok báo không kết nối được `connect.ngrok-agent.com:443` vì kết nối proxy `127.0.0.1:9` bị từ chối; local ngrok API không có tunnel. Cần khởi động ngrok trong PowerShell có kết nối Internet.
## Sửa lỗi Crash `NoSuchMethodError: RevenueCard(...)` khi chuyển sang Tài khoản Restaurant — 25/11/2026

- **Nguyên nhân thực tế từ Crash Logcat (`11:11:34.913`)**:
  - `java.lang.NoSuchMethodError: No static method RevenueCard(Ljava/lang/String;Landroidx/compose/ui/Modifier;Lkotlin/jvm/functions/Function0;Landroidx/compose/runtime/Composer;II)V in class ...RevenueCardKt (...base.apk!classes15.dex)` tại `RestaurantScreen.kt:41`.
  - Do `versionCode` trong `app/build.gradle.kts` vẫn giữ `1`, trình triển khai nhanh của Android Studio trên thiết bị Samsung (`SM-A235F`, Android 12) giữ nguyên thư mục cài đặt cũ `/data/app/~~GVpCUFoqFY6Gia8pBfNuLw==/base.apk` và chỉ đẩy một phần `.overlay` DEX (`RestaurantScreenKt` được cập nhật chữ ký mới có `onClick`, trong khi `classes15.dex` vẫn giữ `RevenueCard` chữ ký cũ).
- **Khắc phục triệt để**:
  - `app/build.gradle.kts`: Tăng `versionCode = 2` (`versionName = "1.1"`) để ép Android `PackageManager` xóa sạch bộ đệm `code_cache/.overlay/` cũ và cài mới hoàn toàn toàn bộ `.dex` ngay khi nhấn **Run ▶**.
  - `RevenueCard.kt`, `WeeklyRevenueCard.kt`, `CategoryTabs.kt`, `RestaurantScreen.kt`, `RestaurantMenuScreen.kt`: Giữ nguyên các hàm chữ ký gốc (`RevenueCard`, `WeeklyRevenueCard`, `CategoryTabs`) tương thích nhị phân 100%, tách các hàm mở rộng thành `InteractiveRevenueCard`, `InteractiveWeeklyRevenueCard`, `DynamicCategoryTabs`, đồng thời lọc trùng khóa không phân biệt hoa/thường cho `LazyRow` danh mục thực đơn.
  - Đã chạy `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest`: **BUILD SUCCESSFUL**.

## Nâng cấp AI Ordering Agent v2 (Đặt lại đơn cũ 1 chạm • Upsell Mở Voucher • Hẹn giờ giao) & Đồng bộ Live Alwaysdata/TiDB — 25/11/2026

- **Khắc phục triệt để lỗi chưa đặt được món qua AI trên điện thoại**:
  - Nguyên nhân: Bản APK mới trên máy gửi `"Chọn đặt 1x Mâm khai vị"` lên `https://chinh.alwaysdata.net/food-delivery-api/api/ai/meal-advisor`, nhưng trước đó Alwaysdata chưa được đồng bộ bộ mã Ordering Agent & bảng nháp trên TiDB Cloud.
  - Đã chạy migration cộng thêm `backenddd/database/migrations/20261125_ai_order_drafts.sql` trên TiDB Cloud (`food_delivery_app`), bổ sung `INSERT IGNORE` 3 voucher sàn (`FHGIAM15K`, `FHDEAL30K`, `FHFREESHIP` — tổng 8 voucher active), và đồng bộ toàn bộ 20 tệp PHP lên Alwaysdata (`checksums_verified: true`, `php_lint: true`, backup `/home/chinh/private/foodhub/backups/meal-advisor-20261125-033019`).
  - Bổ sung nhận diện cả văn bản thuần `"Chọn đặt 1x ..."` lẫn `orderingAction` trong `AiOrderingOrchestrator.php`. Kiểm tra smoke live trên Alwaysdata với câu `"Chọn đặt 1x Mâm khai vị"` trả về `kind = ordering_quote`, tự tối ưu mã `FHDEAL30K (-30.000đ)` và dọn sạch bản nháp thử nghiệm ngay sau khi kiểm tra (`0` đơn hàng giả tạo trên production).
- **Bổ sung 3 chức năng nâng cao cho AI Ordering Agent (End-to-End Backend + DB + Android Compose)**:
  1. **Đặt lại đơn cũ 1 chạm (`One-Tap Reorder`)**:
     - `AiOrderDraftService::reorderPastOrder()` & `AiOrderingOrchestrator` (`reorder_last` + câu tự nhiên *"Đặt lại y hệt đơn hôm qua"*, *"Đặt lại đơn cũ"*): nạp món + tùy chọn từ đơn hoàn tất gần nhất (`reordered_from_order_id`), kiểm tra trạng thái mở cửa quán, tự lược món hết hàng và **đối chiếu giá niêm yết hiện hành** so với giá lịch sử (báo rõ chênh lệch `giá cũ → giá mới`).
     - Giao diện Android: Chip 1 chạm **`Đặt lại đơn cũ`** ngay đầu màn hình `MealAdvisorScreen.kt` + nhãn `Đặt lại đơn cũ · Giá hiện hành` trên `CheckoutSummaryCard`.
  2. **Gợi ý món kèm có sự đồng ý (`Consent-Based Smart Voucher Upselling`)**:
     - `AiOrderDraftService::findSmartUpsell()` & `acceptUpsell()`: khi tổng món đang thiếu `1.000đ–25.000đ` (đặc biệt `5.000đ–10.000đ`) để chạm `min_order_amount` của voucher giảm sâu cùng quán/toàn sàn, tự động tìm món phụ/nước giải khát cùng quán không vướng tùy chọn bắt buộc sao cho tổng thanh toán sau giảm **rẻ hơn cả khi chưa thêm** (`isStrictlyCheaper = true`). Tuyệt đối **không tự thêm vào giỏ** khi chưa có sự đồng ý; hiển thị thẻ `ai_upsell_suggestion_card` kèm nút 1 chạm **`+ Thêm <Món> & Áp mã <CODE>`** (hoặc nhắn *"Ừ thêm món kèm đó đi"*).
  3. **Hẹn giờ giao hàng trước (`Scheduled Delivery — scheduled_for`)**:
     - Thêm cột `scheduled_for DATETIME NULL` vào `ai_order_drafts` và `ai_order_quotes`; kiểm tra chặt chẽ giờ mở cửa thực tế của nhà hàng (`stores.open_time` .. `stores.close_time`) và thời gian chuẩn bị tối thiểu (`>= 20 phút`, `<= 48 giờ`).
     - Hỗ trợ cả ngôn ngữ tự nhiên (*"giao lúc 18h30 tối nay"*, *"hẹn giao 8h30 sáng mai"*, *"đổi lại giao ngay"*) lẫn dải `FilterChip` chọn khung giờ hợp lệ ngay trên `CheckoutSummaryCard`; khi xác nhận tạo đơn, lưu `[Hẹn giao: HH:MM DD/MM/YYYY]` vào `orders.customer_note` và `order_status_logs.note` để Nhà hàng & Shipper thấy ngay.
- **Kiểm thử đã xác nhận**:
  - `backenddd/tests/foodhub_ordering_agent_150_test.php`: mở rộng lên **175/175 PASS (100%)** (thêm Group H 25 kịch bản cho Reorder, Smart Upsell, Scheduled Delivery & `"Chọn đặt 1x ..."`).
  - Android Gradle `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest`: **BUILD SUCCESSFUL** (cần nhấn **Run ▶** cài lại bản `app-debug.apk` mới lên điện thoại để hiển thị 3 cụm UI mới trên app; phần đặt món AI phía server Alwaysdata đã hoạt động ngay).

## Nâng cấp FoodHub AI thành AI Food Ordering Agent (Đặt món qua Hội thoại) — 25/11/2026

- **Database Migration cộng thêm** (`backenddd/database/migrations/20261125_ai_order_drafts.sql`):
  - Khai báo 3 bảng `ai_order_drafts`, `ai_order_quotes`, `ai_order_idempotency` (chưa tự ý chạy trên TiDB Cloud production theo đúng quy tắc không sửa DB production khi chưa được phép).
- **Backend Ordering Engine & REST Endpoints**:
  - Tạo mới `backenddd/ai/AiOrderDraftService.php`: State machine đặt món đầy đủ (`IDLE` → `AWAITING_FINAL_CONFIRMATION` → `ORDER_CREATED` / `PAYMENT_PENDING` + nhánh ngoại lệ), kiểm tra quyền `customer`, ràng buộc 1 nhà hàng/đơn, kiểm chứng tùy chọn món (`option_groups`/`options`), tối ưu voucher theo mức giảm VND thực tế, tính phí ship theo km + ETA có cơ sở, sinh báo giá VND nguyên kèm `confirmationToken` (`TTL = 10 phút`) và tạo đơn an toàn trong giao dịch SQL chống trùng đơn (`idempotencyKey` + `SELECT ... FOR UPDATE`).
  - Tạo mới `backenddd/ai/AiOrderingOrchestrator.php` & `backenddd/ai/ai-order-draft-route.php`; mở rộng `FoodHubSystemPrompt.php` (`v3.0.0`), `meal-advisor-route.php` và `backenddd/api/index.php` (`/api/ai/order-drafts`).
- **Android Jetpack Compose AI Ordering UI**:
  - Mở rộng `MealAdvisorRepository.kt`, `MealAdvisorViewModel.kt`, `MealAdvisorScreen.kt`, `MainRouteContainerUser.kt`, `FirebaseAuthInterceptor.kt`: nút **Chọn đặt** trên thẻ món, xử lý xung đột khác cửa hàng (`StoreConflictCard`), bảng **Tóm tắt đơn đặt món (`CheckoutSummaryCard`)** chỉnh số lượng/địa chỉ/voucher tối ưu/COD-PayOS, nút **`Xác nhận đặt hàng — Xđ`** kèm khóa `idempotencyKey` cố định mỗi báo giá, và thẻ hoàn tất **`OrderCreatedSuccessCard`** điều hướng thẳng sang Theo dõi đơn / Thanh toán QR PayOS.
- **Kiểm thử đã xác nhận**:
  - `backenddd/tests/foodhub_ordering_agent_150_test.php`: **150/150 PASS (100%)** trên đủ 7 nhóm A–G.
  - `backenddd/tests/foodhub_ordering_http_integration_test.php`: **8/8 PASS (100%)** qua máy chủ HTTP PHP local.
  - Toàn bộ bộ test hồi quy PHP (`foodhub_conversation_120_test.php` 120/120, `foodhub_phase5_quality_120_test.php` 120/120, `foodhub_meal_quality_test.php` 82/82, `foodhub_vietnamese_context_test.php` 85/85, `recommendation_system_test.php` 31/31): **100% PASS**.
  - Android Gradle `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:testDebugUnitTest` (gồm `OrderingAgentViewModelTest`, `MealAdvisorScreenTest`, `HomeFeedCompositionTest`, `DeliveryEstimateTest`): **BUILD SUCCESSFUL**.
  - **Chưa đồng bộ lên Alwaysdata / TiDB production**: Cần sự cho phép của người dùng trước khi chạy migration `20261125_ai_order_drafts.sql` và đồng bộ tệp PHP lên Alwaysdata.

## Sửa lỗi Crash `NoSuchMethodError: cacheTtlMs$default` khi mở Ứng dụng — 25/11/2026

- **Nguyên nhân**: Các hàm `suspend inline fun <reified T> list/get/create/update` trong `FoodHubApi.kt` trước đó gọi trực tiếp các hàm `@PublishedApi internal` (`cacheTtlMs` có tham số mặc định `filters = emptyMap()`), khiến trình biên dịch nhúng lời gọi cầu nối tĩnh `FoodHubClient.cacheTtlMs$default(...)` vào từng ViewModel và gây lỗi `NoSuchMethodError` khi cài đặt tăng dần / Apply Changes trên thiết bị thật (`SM-A235F`).
- **Khắc phục**:
  - `app/src/main/java/com/example/dacs_3_composer/data/remote/FoodHubApi.kt`: Loại bỏ hoàn toàn `@PublishedApi internal` và chuyển toàn bộ logic bộ nhớ đệm + mạng vào các phương thức chuẩn không `inline` (`listTyped`, `getTyped`, `createObject`, `updateObject`); giữ `inline fun <reified T>` làm lớp bọc mỏng 1 dòng truyền `T::class.java`, tương thích nhị phân 100% với mọi bản build tăng dần.
  - Chạy `.\gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest`: **BUILD SUCCESSFUL** (45/45 tasks), sinh bản `app-debug.apk` mới hoàn toàn không còn `.dex` cũ.

## Phát triển Danh mục Món ăn Động & Phân loại Trực tiếp trên Trang chủ Khách hàng — 24/11/2026

- **Chuyển đổi Danh mục món ăn trên Trang chủ từ 5 ảnh tĩnh cố định sang hệ thống phân loại động theo dữ liệu thực tế TiDB**:
  - `app/src/main/java/com/example/dacs_3_composer/feature/customer/home/HomeViewModel.kt`: Bổ sung `HomeCategory(name, dishCount, imageUrl)`, `categories: StateFlow`, `selectedCategory: StateFlow`, `toggleCategory()`, `setCategoryFilter()` cùng các hàm thuần `buildCategories()`, `filterDishesByCategory()`, `filterRestaurantsByCategory()` — tự động tổng hợp toàn bộ 17+ danh mục món ăn đang mở bán từ TiDB (gộp không phân biệt hoa/thường, lấy ảnh thật đại diện trên Cloudinary và sắp xếp theo số lượng món giảm dần).
  - `app/src/main/java/com/example/dacs_3_composer/feature/customer/home/components/CategorySection.kt`: Nâng cấp giao diện tông trắng/xanh `#2159BC` gồm thẻ **"Tất cả"** + hàng cuộn ngang toàn bộ danh mục động kèm số lượng món (`"40 món"`, `"15 món"`, `"6 món"`...) và trạng thái viền xanh khi đang chọn; bấm **"Xem tất cả"** mở `AllCategoriesBottomSheet` dạng lưới 3 cột hiển thị trực quan tất cả nhóm món kèm nút mở nhanh toàn bộ thực đơn.
  - `app/src/main/java/com/example/dacs_3_composer/feature/customer/home/HomeScreen.kt`: Khi chạm vào một danh mục, lọc tức thì (`0 ms`) cả khu vực món ăn (**`"Danh mục: <Tên> (Có X món ăn...)"`** kèm chip **"Bỏ lọc"**) lẫn danh sách cửa hàng bên dưới (**`"Quán có món <Tên> (Y)"`**); chạm lại danh mục đang chọn hoặc **"Tất cả"** sẽ khôi phục toàn bộ bảng tin cá nhân hóa.
  - `app/src/main/java/com/example/dacs_3_composer/feature/customer/home/components/DeliciousDishSection.kt` (`AllDishesScreen`) & `MainRouteContainerUser.kt`: Đồng bộ danh mục đang chọn sang màn hình **Tất cả món ăn**, bổ sung thanh tìm kiếm nhanh trong danh mục và dải `FilterChip` chuyển đổi linh hoạt giữa các nhóm món.
- **Kiểm thử đã xác nhận**:
  - Bổ sung unit test cho `buildCategories`, `filterDishesByCategory` và `filterRestaurantsByCategory` trong `HomeFeedCompositionTest.kt`.
  - Android Gradle `:app:compileDebugKotlin` & `:app:testDebugUnitTest`: **BUILD SUCCESSFUL** (cần build/cài APK mới lên điện thoại để trải nghiệm giao diện Danh mục món ăn động mới).

## Mở rộng Đợt 2: Thêm 5 Nhà hàng + 50 Món ăn (TiDB/Cloudinary) & Nâng cấp 300 Mẫu Hội thoại Huấn luyện AI — 24/11/2026

- **Thêm 5 nhà hàng đặc trưng mới + 50 món ăn mới trên TiDB Cloud (`food_delivery_app`) & Cloudinary (`dhscw17vq`)**:
  1. `Cơm Tấm Sườn Nướng Sài Gòn Xưa` (`store_id = 90002`, Hải Châu, Đà Nẵng) — 10 món (`Cơm tấm`, `Món chính`, `Món phụ`, `Khai vị`, `Nước giải khát`, `Tráng miệng`).
  2. `Bếp Hàn Seoul — Tokbokki & Gà Rán` (`store_id = 90003`, Sơn Trà, Đà Nẵng) — 10 món (`Món Hàn`, `Món chính`, `Khai vị`, `Ăn vặt`, `Món phụ`, `Nước giải khát`).
  3. `Hải Sản & Ốc Ngon Biển Mỹ Khê` (`store_id = 90004`, Sơn Trà, Đà Nẵng) — 10 món (`Hải sản`, `Món chính`, `Đồ nướng`, `Món phụ`, `Nước giải khát`).
  4. `Góc Nhật Bản — Sushi, Ramen & Bento` (`store_id = 90005`, Hải Châu, Đà Nẵng) — 10 món (`Món Nhật`, `Món chính`, `Ăn vặt`, `Khai vị`, `Món phụ`, `Nước giải khát`, `Tráng miệng`).
  5. `Tiệm Chè, Sinh Tố & Trái Cây Nhiệt Đới` (`store_id = 90006`, Thanh Khê, Đà Nẵng) — 10 món (`Chè`, `Sinh tố`, `Tráng miệng`, `Nước giải khát`, `Ăn vặt`).
  - Đã tải **60 ảnh thật** (10 ảnh bìa/logo quán + 50 ảnh món ăn) lên Cloudinary (`foodhub_catalog/stores`, `foodhub_catalog/dishes`) và tự động xóa cache danh mục trên Alwaysdata (`foodhubInvalidateJsonCache('stores', 'dishes', 'categories')`).
  - **Tổng quy mô thực đơn mở bán trên TiDB Cloud**: **15 nhà hàng đang mở**, **129 món ăn** thuộc **17 danh mục** (`Món chính` 40, `Nước giải khát` 15, `Ăn vặt` 11, `Tráng miệng` 10, `Khai vị` 10, `Hải sản` 6, `Món phụ` 6, `Món chay` 5, `Món Hàn` 4, `Cơm tấm` 4, `Món Nhật` 4, `Sinh tố` 3, `Chè` 3, `Trà sữa` 3, `Cà phê` 2, `Đồ nướng` 2, `Bánh ngọt` 1).
- **Bổ sung thêm 100 mẫu hội thoại JSONL mới (`docs/AI_TRAINING_DATASET.jsonl`, dòng `201–300`, nâng tổng lên `300` mẫu)**:
  - Bao phủ 10 nhóm ngữ cảnh chuyên sâu (0 dòng trùng lặp, 0 câu mở đầu trùng lặp): 5 nhóm tư vấn món & ghép combo 1 chính + 1 phụ theo đúng thực đơn/giá của 5 nhà hàng mới (`Cơm Tấm Sài Gòn Xưa`, `Bếp Hàn Seoul`, `Hải Sản Biển Mỹ Khê`, `Góc Nhật Bản`, `Tiệm Chè & Sinh Tố Nhiệt Đới`), cộng 5 nhóm so sánh liên quán toàn sàn, phương ngữ Bắc–Trung–Nam/teencode đa lượt, xử lý sự cố thực tế, bài toán phí ship theo km/voucher và quản trị đa vai trò/bảo mật SQL/độ tuổi.
  - Mở rộng `backenddd/ai/MenuKnowledge.php` & `backenddd/ai/FoodHubSupport.php` hỗ trợ cầu nối danh mục động, từ khóa tìm kiếm và phân loại món chính/phụ cho 6 danh mục mới (`Cơm tấm`, `Món Hàn`, `Hải sản`, `Món Nhật`, `Chè`, `Sinh tố`) — bản sửa PHP AI đang ở repo local, sẵn sàng đồng bộ lên Alwaysdata khi người dùng yêu cầu.
- **Kiểm thử đã xác nhận**:
  - `backenddd/tests/foodhub_vietnamese_context_test.php`: **85/85 PASS** (xác minh đủ **300 mẫu JSONL hợp lệ**, 0 trùng lặp, tuân thủ hàng rào an toàn & phân loại đúng danh mục mới).
  - `backenddd/tests/foodhub_meal_quality_test.php` (**82/82 PASS**), `backenddd/tests/menu_knowledge_test.php` (**27/27 PASS**), `php -l` sạch 100%.

## Mở rộng 200 Mẫu Hội thoại Huấn luyện AI & Mở Trang Profile Món ăn từ Gợi ý AI — 24/11/2026

- **Bổ sung thêm 70 mẫu hội thoại JSONL mới (`docs/AI_TRAINING_DATASET.jsonl`, dòng `131–200`, tổng `200` mẫu)**:
  - Bao phủ 7 nhóm chuyên sâu không trùng lặp: (1) Trải nghiệm mở trang Profile món ăn từ gợi ý AI, giỏ hàng 1 quán/đổi nhà hàng, cá nhân hóa lịch sử tìm kiếm & giờ mở cửa quán; (2) Ghép combo theo thời tiết, tập gym, ăn xế, chay ít dầu mỡ, trẻ em không ăn cay & ngân sách gồm phí ship; (3) Ngôn ngữ đời thường nâng cao (ẩn ý rát họng/chạy deadline/ngày rằm, không dấu, câu hỏi gộp 2 ý, tự đổi ngân sách giữa chừng); (4) Thanh toán PayOS, COD, điều kiện áp mã giảm giá & đối soát minh bạch; (5) Theo dõi trạng thái đơn, bản đồ tài xế, đặt nhầm địa chỉ & xử lý sự cố thực tế; (6) Dị ứng tôm cua/lactose/đậu phộng, chế độ thuần chay (vegan), kiêng heo/bò & ranh giới y khoa; (7) Nghiệp vụ Nhà hàng/Shipper/Admin & chống Prompt Injection / bảo vệ dữ liệu riêng tư.
  - Bổ sung thêm 3 chủ đề FAQ runtime trong `backenddd/ai/FoodHubKnowledgeBase.php` & `backenddd/ai/FoodHubSupport.php` (`dish_profile_navigation`, `seller_revenue_and_categories`, `driver_vehicle_breakdown_or_incident`) và cập nhật `how_to_order` (chưa đồng bộ bản sửa 2 file PHP này lên Alwaysdata vì người dùng chưa yêu cầu).
- **Nhấn thẻ món ăn do AI gợi ý mở trực tiếp Trang Profile Món ăn (`DishDetailScreen`)**:
  - `app/src/main/java/com/example/dacs_3_composer/feature/customer/ai/MealAdvisorScreen.kt`: Đổi callback `onOpenRestaurant` sang `onOpenDish(item.dish.id)` kèm `onSelectDish(item.dish)` trong `DishCard` để mở trang Chi tiết món ăn thay vì trang thực đơn nhà hàng.
  - `app/src/main/java/com/example/dacs_3_composer/feature/customer/MainRouteContainerUser.kt`: Điều hướng `meal_advisor` sang `dish_detail/{dishId}` kèm truyền sẵn `selectedAiDish` vào `initialDish` để hiển thị tức thì ảnh, giá, mô tả và nút Thêm vào giỏ mà không phải chờ tải lại; cập nhật tương ứng ở `MainRouteContainerAdmin.kt`, `MainRouteContainerShipper.kt`, `MainRouteContainerRestaurant.kt` và test UI `MealAdvisorScreenTest.kt`.
- **Kiểm thử đã xác nhận**:
  - PHP: `backenddd/tests/foodhub_vietnamese_context_test.php` (**79/79 PASS**, xác minh đủ 200 mẫu JSONL hợp lệ, 0 dòng trùng lặp, tuân thủ hàng rào an toàn), `foodhub_conversation_120_test.php` (**120/120 PASS**), `foodhub_phase5_quality_120_test.php` (**120/120 PASS**), `foodhub_meal_quality_test.php` (**82/82 PASS**), `foodhub_support_test.php` (**PASS**).
  - Android Gradle `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:testDebugUnitTest`: **BUILD SUCCESSFUL** (cần build/cài APK mới lên điện thoại để trải nghiệm thao tác chạm mở trang Profile món từ khung gợi ý AI).

## Tối ưu Tốc độ Truyền Dữ liệu DB/API & Huấn luyện AI Đọc hiểu Hội thoại Tự nhiên — 24/11/2026

- **Nguyên nhân độ trễ 3–4 giây trước đây** (đã đo thực tế trên Alwaysdata Paris ↔ TiDB Cloud Singapore `ap-southeast-1`):
  - Mỗi kết nối lạnh tốn **`1.301,7 ms`** (gồm bắt tay TLS + `SET SESSION time_zone` + truy vấn thừa `SHOW SESSION STATUS LIKE 'Ssl_cipher'` `~160 ms` trên mọi request) cộng thêm `160 ms` tra `account($uid)` và `170–195 ms` truy vấn chính; khi mở Trang chủ bắn 6 request song song tạo tranh chấp kết nối lên đến 3–4s, cộng thêm lỗi N+1 truy vấn ở `GET /api/conversations`.
- **Tối ưu hóa tốc độ Backend & Android**:
  - `backenddd/database/connection.php`: Bật `PDO::ATTR_PERSISTENT` dùng lại kết nối ấm kèm tự kết nối lại khi hết hạn, bật `PDO::ATTR_EMULATE_PREPARES => true` (giảm 1 vòng RTT mỗi câu SQL) và chỉ kiểm tra `Ssl_cipher` 1 lần đầu trên mỗi worker (vẫn xác minh nghiêm ngặt CA + chứng chỉ TLS).
  - `backenddd/runtime.php` & `backenddd/api/index.php`: Nén phản hồi Gzip (`ob_gzhandler`), khởi tạo `$pdo` dạng **lazy** (chỉ mở kết nối TiDB khi cache miss hoặc ghi dữ liệu), bổ sung cache JSON riêng tư ngoài web root cho `account($uid)` (120s), `stores` (90s), `dishes` (90s), `categories` (90s), `vouchers` (60s), `addresses` (120s) kèm **cơ chế tự xóa cache tức thì (write-through invalidation)** ngay khi thêm/sửa/xóa món, quán, địa chỉ, voucher hoặc đặt đơn; gộp truy vấn `GET /api/conversations` từ `4×N+1` xuống **3 câu bulk `IN (...)`**.
  - `app/src/main/java/com/example/dacs_3_composer/data/remote/FoodHubApi.kt`: Bổ sung bộ nhớ đệm Firebase ID Token trên RAM (tránh nghẽn luồng `Tasks.await` khi gọi song song), `OkHttp ConnectionPool(8, 5m)` giữ ấm kết nối HTTP/2, và bộ nhớ đệm phản hồi ngắn hạn (60s) tự hủy ngay khi `create`/`update`/`delete` để chuyển tab hiển thị tức thì `0 ms`.
- **Nâng cấp AI đọc hiểu đoạn chat đời thường & đa lượt**:
  - `backenddd/ai/FoodHubKnowledgeBase.php`: Mở rộng viết tắt đời thường (`k` → `không` nhưng giữ nguyên `4 km`, `nc` → `nước`, `cf/cafe` → `cà phê`, `ts` → `trà sữa`, `bh/bjo` → `bây giờ`), nhận diện ngữ cảnh ẩn ý (`bụng kêu`, `tụt huyết áp`, `buồn miệng`, `khát nước`, `khô cổ`) và thêm 2 chủ đề mới (`change_or_modify_items` khi bấm nhầm món, `payos_pending_sync` khi chuyển khoản xong vẫn báo chờ thanh toán).
  - `backenddd/ai/ConversationContext.php`, `FoodHubSupport.php`, `MealChat.php`, `FoodHubSystemPrompt.php`, `MealAdvisor.php`: Thêm `analyzeDiscourse()` nhận diện hành động hội thoại (`self_correction` *"ý mình là..."*, `hesitation_or_comparison` *"phân vân..."*, `natural_confirmation` *"ok gửi đi"*, `follow_up_reference`), chấp nhận xác nhận tạo phiếu hỗ trợ tự nhiên (*"ok gửi đi"*, *"ok tạo phiếu hỗ trợ giúp mình nha"*) và mở rộng tham chiếu món ẩn ý (*"cái thứ 2 giá sao zậy"*, *"ly đầu tiên bán ở quán nào z"*).
  - `docs/AI_TRAINING_DATASET.jsonl`: Bổ sung thêm 12 hội thoại đa lượt thực tế và mở rộng thêm **50 mẫu hội thoại JSONL mới** theo 6 nhóm ngữ cảnh (Combo 1 chính + 1 phụ cùng quán trên 5 quán mới, Danh mục động TiDB, Ngôn ngữ đời thường/viết tắt/phương ngữ Bắc–Trung–Nam/tự đính chính, Khoảng cách & phí ship lũy tiến theo km, Trí tuệ cảm xúc & xử lý sự cố 2 bước/dị ứng, Hỗ trợ đa vai trò Restaurant/Shipper/Admin & bảo mật OTP/đơn người khác) → tổng **130 mẫu JSONL hợp lệ**, không trùng lặp.
- **Kiểm thử & Kết quả đo thực tế**:
  - `backenddd/tests/foodhub_vietnamese_context_test.php`: **76/76 PASS** (xác minh toàn bộ 130 mẫu JSONL hợp lệ chuẩn OpenAI/Groq chat format, không trùng lặp, không tự nhận là người thật, không bịa hành động); toàn bộ **12/12 bộ test PHP** & `php -l` đạt **100%**.
  - Android Gradle `:app:compileDebugKotlin` & `:app:testDebugUnitTest`: **BUILD SUCCESSFUL**.
  - ✅ **Đã đồng bộ toàn bộ 17 file lên Alwaysdata** (`checksums_verified: true`, `php_lint: true`, backup `/home/chinh/private/foodhub/backups/meal-advisor-20261124-034507`).
  - **Số liệu tốc độ đo thực tế trên Alwaysdata**: đọc 79 món + 10 quán từ cache server giảm từ **`~1.660 ms` xuống `7,51 ms`** (`0` vòng RTT sang Singapore), kết nối ấm TiDB giảm từ **`1.301,7 ms` xuống `157,99 ms`**, dung lượng JSON 79 món nén Gzip giảm **`87,5%`** (`71.681 bytes` → `8.943 bytes`).

## Khoảng cách Thực tế, Ước tính Thời gian Giao & Quy luật Tính phí Ship theo Km — 24/11/2026

- **Tính khoảng cách thực tế, thời gian giao dự kiến & hiển thị trên UI Khách hàng**:
  - Tạo mới `app/src/main/java/com/example/dacs_3_composer/feature/shared/location/DeliveryEstimate.kt`: Tính khoảng cách Haversine làm tròn 1 chữ số thập phân từ tọa độ quán `(latitude, longitude)` tới vị trí thực tế của người dùng (`rememberUserCoordinates`: ưu tiên GPS thiết bị tại Việt Nam, dự phòng sang địa chỉ giao hàng mặc định đã lưu để tránh lỗi GPS mặc định ở Mỹ trên máy ảo), ước tính thời gian giao (`prepMinutes + ceil(km × 2.5) + 3 phút`) và phí ship theo km.
  - `HomeScreen.kt`, `SearchScreen.kt`, `RestaurantItem.kt`, `RestaurantDetailScreen.kt`, `RestaurantInfoUserCard.kt`, `RestaurantDetail.kt`: Hiển thị đầy đủ **⭐ Đánh giá · ⏱️ Thời gian giao dự kiến · 📍 Khoảng cách (km) · 🚚 Ship dự kiến** ngay dưới banner và thông tin quán; sắp xếp mục **"Quán ngon gợi ý"** ưu tiên quán gần người dùng trước.
- **Quy luật tính tiền ship theo số km (đồng nhất Android + Backend PHP + AI CSKH)**:
  - Quy luật: **`0 – 3.0 km`: `15.000đ`**; **trên `3.0 km` cứ tăng mỗi `1 km` (làm tròn lên theo bậc km) cộng thêm `10.000đ`** (`3.1–4.0 km` = `25.000đ`, `4.1–5.0 km` = `35.000đ`, ...).
  - `CartScreen.kt`: Tự động tính lại khoảng cách, thời gian giao và phí ship khi khách đổi địa chỉ nhận hàng, hiển thị rõ công thức ngay tại dòng Phí giao hàng và cập nhật đúng mức giảm cho mã `free_shipping`.
  - `backenddd/api/index.php`: Bổ sung `foodhubDistanceKm()`, `foodhubShippingFee()`, `foodhubDeliveryEstimate()`; áp dụng trực tiếp vào `POST /api/orders` (`orders.delivery_fee`, `orders.total_amount`, `deliveries.delivery_fee` thu nhập shipper, voucher `free_shipping`, PayOS) và hỗ trợ `?lat=&lng=` trên `GET /api/stores`.
  - `backenddd/ai/FoodHubSupport.php`: Cập nhật câu trả lời phí giao hàng của FoodHub AI theo đúng quy luật km mới.
  - Tạo mới unit test `app/src/test/java/com/example/dacs_3_composer/feature/shared/location/DeliveryEstimateTest.kt`.
- **Kiểm thử & Triển khai**:
  - Android Gradle `:app:compileDebugKotlin` & `:app:testDebugUnitTest` (`DeliveryEstimateTest`): **BUILD SUCCESSFUL** (cần cài APK mới lên điện thoại để thấy giao diện khoảng cách/thời gian/phí ship mới).
  - PHP lint & 4 bộ test hỗ trợ (`foodhub_conversation_120_test.php`, `foodhub_support_test.php`, `foodhub_phase5_quality_120_test.php`, `foodhub_vietnamese_context_test.php`) đạt **100%**.
  - ✅ Đã đồng bộ lên Alwaysdata (`checksums_verified: true`, `php_lint: true`, backup `/home/chinh/private/foodhub/backups/meal-advisor-20261124-025944`).

## Biểu đồ Doanh thu Chi tiết Nhà hàng, Ảnh thật Món bán chạy & Nút Robot Trợ lý FoodHub — 24/11/2026

- **Biểu đồ doanh thu Nhà hàng xem chi tiết giống Admin**:
  - `app/src/main/java/com/example/dacs_3_composer/feature/restaurant/home/components/WeeklyRevenueCard.kt`: Tái sử dụng `AdminRevenueBars` + `adminRevenueSummary` cho phép chạm trực tiếp từng cột (`T2–CN`) trên trang Tổng quan để xem ngày, số đơn và doanh thu của ngày đó; nối nút `"Chi tiết"` (và thẻ `RevenueCard`) mở màn hình chi tiết.
  - Tạo mới `app/src/main/java/com/example/dacs_3_composer/feature/restaurant/home/RestaurantRevenueDetailScreen.kt` (định tuyến `restaurant_revenue_detail` trong `MainRouteContainerRestaurant.kt`): chuyển đổi `Tuần` / `Tháng`, điều hướng kỳ trước / kỳ sau, tổng doanh thu đơn hoàn tất & `%` tăng trưởng so với kỳ trước, 4 thẻ chỉ số (`Đơn tạo trong kỳ`, `Giao thành công`, `Giá trị đơn trung bình`, `Tỷ lệ hủy`), biểu đồ cột tương tác theo ngày, biểu đồ đường tăng trưởng lũy kế (`AdminRevenueLine`), danh sách đơn hoàn tất của ngày đang chọn & đơn mới trong kỳ kèm hộp thoại xem chi tiết từng đơn.
- **Hiển thị đúng ảnh thật của món trong danh sách "Món ăn bán chạy"**:
  - `backenddd/api/index.php` (`GET /api/orders`): `LEFT JOIN dishes d ON d.id = oi.dish_id` trả thêm trường `imageUrl` cho từng `order_items`.
  - `Order.kt`, `RestaurantHomeViewModel.kt`, `TopSellingDishItem.kt`: Bổ sung `OrderItem.imageUrl`, đối chiếu ảnh thật từ cả `OrderItem.imageUrl` lẫn danh sách món của quán theo `dishId` và tên món (giữ nguyên thứ tự xếp hạng `#1, #2, ...`), load qua Coil `ImageRequest` có `crossfade` thay vì chỉ hiện 1 ảnh cố định `R.drawable.images1`.
- **Thu gọn nút Trợ lý FoodHub của Nhà hàng thành icon Robot**:
  - `MainRouteContainerRestaurant.kt`: Thay `ExtendedFloatingActionButton("Trợ lý FoodHub")` cồng kềnh bằng nút tròn `FloatingActionButton` (`54.dp`, màu `#2159BC`) mang biểu tượng Robot `Icons.Filled.SmartToy` kèm chấm xanh trạng thái gọn mắt.
- **Kiểm thử & Triển khai**:
  - Android Gradle `:app:compileDebugKotlin` & `:app:testDebugUnitTest`: **BUILD SUCCESSFUL** (chưa cài APK trực tiếp lên điện thoại trong phiên này — cần build/cài bản APK mới để thấy toàn bộ thay đổi UI Android).
  - ✅ Đã đồng bộ `backenddd/api/index.php` lên Alwaysdata (`checksums_verified: true`, `php_lint: true`, backup `/home/chinh/private/foodhub/backups/meal-advisor-20261124-022847`).

## Mở rộng 5 Cửa hàng + 50 Món ăn (TiDB/Cloudinary), Danh mục linh hoạt & AI học Danh mục động — 24/11/2026

- **Mở rộng dữ liệu trên TiDB Cloud (`food_delivery_app`) & ảnh trên Cloudinary (`dhscw17vq`)**:
  - Tạo **5 cửa hàng mới** (`Phở & Bún Bò Cố Đô` #60002, `Trà Sữa & Cà Phê Mây House` #60003, `Bánh Mì & Xôi Nóng 3 Miền` #60004, `Bếp Chay An Lạc` #60005, `Pizza & Burger Street Kitchen` #60006) kèm **50 món ăn mới** (10 món/quán) và **60 ảnh thật** (ảnh bìa/logo quán + ảnh món ăn) upload vĩnh viễn lên Cloudinary (`foodhub_catalog/...`).
  - Tổng danh mục đang mở bán trong TiDB tăng lên **79 món ăn** thuộc **11 danh mục**: `Món chính` (35), `Nước giải khát` (10), `Ăn vặt` (8), `Khai vị` (7), `Tráng miệng` (6), `Món chay` (5), `Trà sữa` (3), `Cà phê` (2), `Món phụ` (1), `Đồ nướng` (1), `Bánh ngọt` (1).
- **Mở rộng danh mục tự do cho Nhà hàng (Android + Backend)**:
  - `app/src/main/java/com/example/dacs_3_composer/feature/restaurant/menu/components/CategoryTabs.kt`: Đổi `Row` cố định 2 mục (`Món chính`, `Khai vị`) sang `LazyRow` cuộn ngang hiển thị động tất cả danh mục thật của quán.
  - `app/src/main/java/com/example/dacs_3_composer/feature/restaurant/menu/RestaurantMenuScreen.kt` & `RestaurantViewModel.kt`: Nâng cấp `DishDialog` cho phép chọn nhanh từ danh sách gợi ý (`Món chính`, `Khai vị`, `Ăn vặt`, `Nước giải khát`, `Tráng miệng`, `Trà sữa`, `Cà phê`, `Đồ uống`, `Món phụ`, `Món chay`, `Đồ nướng`, `Bánh ngọt`, `Combo` + danh mục hiện có của quán) **hoặc tự nhập bất kỳ danh mục mới nào**, hiển thị danh mục trên từng thẻ món và cập nhật UI ngay khi sửa món.
  - `backenddd/api/index.php`: Chuẩn hóa khoảng trắng & so khớp không phân biệt hoa/thường khi tự tạo `menu_categories` trong `POST/PUT /api/dishes`, hỗ trợ lọc `GET /api/dishes?category=<tên danh mục>` và thêm `GET /api/categories`.
- **AI học danh mục món động trực tiếp từ TiDB (`menu_categories.name`)**:
  - `backenddd/ai/MenuKnowledge.php`: Thêm `categories()` đọc trực tiếp danh mục đang bán từ TiDB, `matchedCategories()` khớp thông minh theo tên danh mục đầy đủ / cụm cốt lõi (`"món giải khát"` → `"Nước giải khát"`, hỗ trợ cả danh mục hoàn toàn mới nhà hàng tự tạo như `"Sinh tố tươi"`) / cầu nối ngữ nghĩa tiếng Việt, `filterByCategories()`, ưu tiên SQL trong `candidates()`, và mở rộng `isSideDish()` / `isMainDish()` cho đồ uống/trà sữa/cà phê/bánh ngọt/món chay/đồ nướng.
  - `backenddd/ai/meal-advisor-route.php`, `backenddd/ai/FoodHubSupport.php`, `backenddd/ai/FoodHubSystemPrompt.php`, `backenddd/ai/MealAdvisor.php`: Truyền `menuSummary.categories` cho Groq, lọc chặt món đúng danh mục khi khách hỏi theo thể loại, tăng cache version lên `10`, bổ sung từ khóa đồ uống/thể loại vào bộ định tuyến nhanh.
  - `docs/AI_TRAINING_DATASET.jsonl`: Bổ sung 3 mẫu huấn luyện theo danh mục đồ uống/chay (tổng **68 mẫu JSONL hợp lệ**).
- **Kiểm thử & Triển khai**:
  - `backenddd/tests/foodhub_meal_quality_test.php`: **82/82 PASS** (gồm test học danh mục động `Nước giải khát` → Coca-Cola và danh mục tùy biến mới `Sinh tố tươi`).
  - Toàn bộ **12/12 bộ test PHP** & `php -l` đạt **100%**.
  - Android Gradle `:app:compileDebugKotlin`: **BUILD SUCCESSFUL** (chưa cài APK lên điện thoại trong phiên này — cần cài bản build mới trên điện thoại để thấy UI danh mục mở rộng ở màn hình Nhà hàng).
  - ✅ **Đã đồng bộ lên Alwaysdata (24/11/2026)**: 15 file (`checksums_verified: true`, `php_lint: true`, backup `/home/chinh/private/foodhub/backups/meal-advisor-20261124-015904`, Groq `openai/gpt-oss-120b`). Kiểm thử live 4/4 truy vấn danh mục động (`Nước giải khát`, `Trà sữa`/`Cà phê`, `Món chay`, `Combo trưa`) trên TiDB 79 món + Groq đều trả về đúng danh mục và đúng cửa hàng.

## Huấn luyện AI gợi ý Combo 1 Món chính + 1 Món phụ cùng quán — 23/11/2026

- **Nguyên nhân lỗi trước đó** (khi khách hỏi *"hãy gợi ý combo món ăn trưa nay cho tôi"* hoặc *"ghép giúp em 1 set đồ ăn trưa gồm 1 món chính và 1 món phụ dưới 100k"*):
  1. `MenuKnowledge::mealIntent()` chưa loại bỏ từ chỉ thời gian/đệm (`nay`, `trua nay`, `toi nay`, `em/anh/chi`, `tiet kiem nhat`), làm `canFilter = false` khiến bộ ghép combo trả về rỗng.
  2. `MenuKnowledge::wantsMeal()` chưa bao phủ các cách hỏi combo/bữa tối/sáng/set món/món chính + món phụ.
  3. `meal-advisor-route.php` chưa kiểm tra hậu kiểm bắt buộc combo phải có đúng **1 Món chính + 1 Món phụ cùng quán**.
  4. `FoodHubKnowledgeBase.php` có mẫu regex `do an.*oi` thiếu ranh giới từ `\b`, bắt nhầm `"đồ ăn ... dưới 100k"` (`duoi` chứa `oi`) thành sự cố chất lượng món.
- **Thay đổi đã thực hiện**:
  - `backenddd/ai/MenuKnowledge.php`: Mở rộng `wantsMeal()`, `mealQuestion()` (hỗ trợ lượt tiếp theo `"đổi combo khác"`), `mealIntent()`; thêm `isSideDish()` / `isMainDish()` và nâng cấp `meal()` luôn ưu tiên ghép **1 Món chính + 1 Món phụ cùng quán** trong ngân sách (kèm xoay vòng combo theo `$excludeIds`), cập nhật `mealAnswer()` nêu rõ món chính & món phụ.
  - `backenddd/ai/FoodHubSystemPrompt.php`: Bổ sung quy tắc bắt buộc cho `kind=meal` = `1 Món chính (ids[0]) + 1 Món phụ (ids[1]) cùng quán` (vẫn giữ độ dài prompt < 4500 ký tự).
  - `backenddd/ai/meal-advisor-route.php`: Tăng cache version lên `9`, tự sắp thứ tự `[Món chính, Món phụ]`, hậu kiểm chặt cùng quán + đúng ngân sách + đủ 1 chính & 1 phụ, nếu sai tự fallback sang `MenuKnowledge::meal()`, và hỗ trợ render câu trả lời tự nhiên cho cả `groq` và `cache`.
  - `backenddd/ai/FoodHubKnowledgeBase.php`, `backenddd/ai/FoodHubSupport.php`, `backenddd/ai/MealAdvisor.php`: Sửa regex `food_quality_issue` có `\b` tránh bắt nhầm `"đồ ăn dưới..."`, thêm `combo|set|suat|khau phan|bua` vào bộ lọc chuyển thẳng sang `MealAdvisor` và bổ sung `tiet kiem nhat`.
  - `docs/AI_TRAINING_DATASET.jsonl`: Bổ sung 5 mẫu huấn luyện combo (tổng **65 mẫu JSONL hợp lệ**).
- **Kiểm thử**:
  - `backenddd/tests/foodhub_meal_quality_test.php`: **72/72 checks PASS** (gồm 8 biến thể combo, xoay vòng `"đổi combo khác"`, nêu rõ món chính/món phụ).
  - `backenddd/tests/foodhub_vietnamese_context_test.php`: **63/63 checks PASS** (gồm 3 test hồi quy chống bắt nhầm combo/set đồ ăn).
  - Toàn bộ **12/12 bộ test PHP** và `php -l` đạt **100%**.
  - ✅ **Đã đồng bộ lên Alwaysdata (23/11/2026)**: 15 file (`checksums_verified: true`, `php_lint: true`, backup `/home/chinh/private/foodhub/backups/meal-advisor-20261123-085222`, Groq `openai/gpt-oss-120b`). Kiểm thử live 4/4 truy vấn combo trên TiDB + Groq đều trả về đúng **1 Món chính + 1 Món phụ cùng quán** trong ngân sách.

## Mở rộng Ngữ cảnh Tiếng Việt, Knowledge Base & Bộ dữ liệu Training (v2.2.0) — 23/11/2026

- **Kho kiến thức tiếng Việt FoodHub (`backenddd/ai/FoodHubKnowledgeBase.php`)**:
  - Bổ sung 19 chủ đề thực tế cho cả 3 vai trò (Khách hàng, Shipper, Nhà hàng): đổi địa chỉ/SĐT, đặt 2 quán cùng giỏ, hướng dẫn đặt món, ghi chú cho quán, liên hệ quán/shipper, báo đã giao nhưng chưa nhận / lỡ cuộc gọi, chất lượng đồ ăn (nguội/sống/dị vật/ôi thiu/sai ghi chú), lỗi không áp được voucher, mã freeship, quán tự hủy đơn PayOS, quên mật khẩu/đăng nhập, đăng ký đối tác Quán/Shipper, giờ mở cửa, theo dõi bản đồ, đánh giá quán, hóa đơn VAT, sự cố Shipper tại quán/khách không nghe máy, vận hành thực đơn & tạm đóng quán của Seller.
  - Chuẩn hóa tiếng Việt đời thường, teencode và vùng miền Bắc–Trung–Nam (`dchi`, `sdt`, `ck`, `cod`, `fs`, `ntn`, `tx`, `hok`, `hem`, `ib`, `bùn` ≠ `bún`).
  - Nhận diện ngữ cảnh thời tiết/tâm trạng/đói bụng (`trời mưa lạnh`, `cuối tháng hết tiền`, `đói quá`, `đêm khuya`, `ăn nhẹ eat clean`) để chuyển thẳng sang tư vấn món thật từ TiDB thay vì rơi vào `clarify`.
- **Cập nhật AI Engine**:
  - `FoodHubSupport.php`, `MealAdvisor.php`, `FoodHubSystemPrompt.php` (v`2.2.0`), `deploy-meal-advisor.py`: Tích hợp RAG nhẹ từ `FoodHubKnowledgeBase`, thêm intent `faq` và `farewell`, sửa lỗi regex `"hóa đơn đỏ"` bị bắt nhầm thành `"đơn đó"`, mở rộng `supportTopic()` và phân loại ticket `Chất lượng món` / `Chưa nhận được hàng`.
- **Bộ dữ liệu huấn luyện (`docs/AI_TRAINING_DATASET.jsonl`)**:
  - Làm sạch và mở rộng từ 25 mẫu cũ lên **60 mẫu hội thoại tiếng Việt chuẩn OpenAI/Groq JSONL** (bao gồm hội thoại đa lượt, 4 vai trò, an toàn chống ảo giác & prompt injection, loại bỏ hoàn toàn câu tự nhận người thật hay bịa hành động).
- **Kiểm thử**:
  - Mới tạo `backenddd/tests/foodhub_vietnamese_context_test.php`: **60/60 checks PASS**.
  - Toàn bộ **12/12 bộ test PHP** và `php -l` đạt **100%**.
  - ✅ **Đã đồng bộ lên TiDB Cloud & Alwaysdata (23/11/2026)**:
    - TiDB migration `20261123_user_search_history.sql` thành công (`user_search_history = true`, `user_recommendation_preferences = true`).
    - Alwaysdata deploy thành công toàn bộ **15 file** (AI v2.2.0 + Recommendation + `GET /api/dishes/{id}`, `checksums_verified: true`, `php_lint: true`, backup `/home/chinh/private/foodhub/backups/meal-advisor-20261123-082417`).
    - Lưu ý cho điện thoại: các nâng cấp AI v2.2.0 chạy ngay lập tức trên app hiện tại; để thấy giao diện Android mới (mục "Món ngon cho bạn" trộn ngẫu nhiên + ưu tiên gợi ý tìm kiếm và màn hình Profile món ăn `DishDetailScreen`), cần build/cài bản APK mới lên điện thoại.

## Hệ thống Đề xuất Món ăn Cá nhân hóa theo Lịch sử Tìm kiếm — 23/11/2026

- **Database Migration (chưa chạy lên TiDB production — chờ kiểm tra/xác nhận)**:
  - `backenddd/database/migrations/20261123_user_search_history.sql`: Bảng `user_search_history` (`id`, `user_id`, `search_query`, `normalized_query`, `searched_at`, index `(user_id, searched_at)` & `(user_id, normalized_query)`) và `user_recommendation_preferences` (`user_id`, `search_personalization_enabled`, `retention_days`, `updated_at`).
- **PHP Backend**:
  - `backenddd/recommendation/SearchHistoryService.php`: Chuẩn hóa truy vấn tiếng Việt UTF-8, chặn truy vấn nhạy cảm (OTP/email/SĐT/token), deduplication trong cửa sổ 60s, tôn trọng tùy chọn bật/tắt cá nhân hóa và hạn lưu trữ `retentionDays`, hỗ trợ PDO và private per-user JSON fallback.
  - `backenddd/recommendation/RecommendationEngine.php`: Thuật toán Content-Based (`0.40 × TextSimilarity + 0.25 × CategorySimilarity + 0.20 × exp(-0.08 × daysSince) + 0.15 × log(1+freq)/log(11)`), từ điển đồng nghĩa tiếng Việt có chọn lọc, giới hạn đa dạng (tối đa 1 biến thể/tên gốc & 3 món/quán lượt đầu), lọc chặt món hợp lệ (chưa xóa, đang bán, còn kho, giá > 0, quán đang mở/active), cold-start fallback theo số lượt đặt thật (`order_items`, loại đơn `cancelled`) + `rating_avg`, per-user cache TTL 180s.
  - `backenddd/recommendation/recommendation-route.php` & `backenddd/api/index.php`: Các endpoint xác thực Firebase: `POST/GET/DELETE /api/search/history`, `GET /api/recommendations/personalized?limit=10`, `GET/PATCH /api/recommendations/preferences`.
- **Android Kotlin / Jetpack Compose**:
  - `app/src/main/java/com/example/dacs_3_composer/data/repository/RecommendationRepository.kt`: Tái sử dụng `FoodHubClient.api`, thêm `RecommendationRefreshBus` để làm mới đúng 1 lần khi quay về trang chủ.
  - `SearchViewModel.kt`: Ghi nhận tìm kiếm đã xác nhận bất đồng bộ (chống trùng do recomposition, lỗi mạng không chặn kết quả tìm kiếm).
  - `HomeViewModel.kt`, `HomeScreen.kt`, `DeliciousDishItem.kt`: **Gộp trực tiếp** gợi ý cá nhân hóa + xáo trộn ngẫu nhiên vào chính mục **"Món ngon cho bạn"** (không tạo mục riêng "Dành riêng cho bạn"). Quy luật: ưu tiên các món liên quan tìm kiếm gần đây ở đầu (xáo trộn nhẹ từng cụm 3 món, gắn nhãn tinh tế `"Gợi ý"`), phần món còn lại xáo trộn ngẫu nhiên theo phiên (thay vì hiển thị cứng theo `created_at DESC`), kèm nút làm mới ngay tại tiêu đề mục.
  - `app/src/main/java/com/example/dacs_3_composer/feature/customer/dish/DishDetailScreen.kt` + `MainRouteContainerUser.kt` + `SearchScreen.kt` + `CartViewModel.kt` + `GET /api/dishes/{id}` trong `backenddd/api/index.php`: Tạo màn hình **Profile chi tiết món ăn** (`dish_detail/{dishId}`) hiển thị ảnh lớn, danh mục, trạng thái, giá, mô tả, thẻ nhà hàng ("Xem quán"), các món khác cùng quán, chọn số lượng và thêm ngay vào giỏ hàng (kèm hộp thoại xác nhận nếu giỏ đang có món của quán khác). Nhấn món từ Trang chủ, Tất cả món hoặc Tìm kiếm đều mở thẳng Profile món ăn.
  - `app/src/test/java/com/example/dacs_3_composer/feature/customer/home/HomeFeedCompositionTest.kt`: Unit test kiểm chứng quy luật ưu tiên món liên quan tìm kiếm + trộn ngẫu nhiên.
- **Kiểm thử**:
  - `backenddd/tests/recommendation_system_test.php`: **31/31 checks PASS** (`P50 = 4.04ms`, `P95 = 5.45ms` trên SQLite in-memory).
  - Toàn bộ 11/11 bộ test PHP (bao gồm hồi quy AI Phase 4 & 5) và `php -l` đạt 100%.
  - Android Gradle `:app:compileDebugKotlin` + `:app:testDebugUnitTest` (`HomeFeedCompositionTest`): **BUILD SUCCESSFUL** (chưa cài APK/test trực tiếp trên điện thoại thật trong phiên này).
  - **Chưa deploy lên Alwaysdata và chưa chạy migration lên TiDB production** (đúng theo yêu cầu).

## Phase 4 (Personalization & Adaptive Intelligence) & Phase 5 (Quality & Performance Optimization) — 22/11/2026

- **Phase 4 — Cá nhân hóa có kiểm soát & Bộ nhớ 3 tầng**:
  - `backenddd/ai/UserPersonalization.php`: Lưu trữ sở thích dài hạn (Layer B) theo `userId` đã xác thực (hỗ trợ cả bảng `user_ai_preferences` trên PDO lẫn private per-user JSON fallback), quản lý consent rõ ràng (`personalizationEnabled` mặc định `false`, `useFoodPreferences`, `rememberCommunication`, `consentVersion`, `consentUpdatedAt`), trích xuất ký ức có kiểm soát (`extractCandidateMemories`: chỉ nhận tuyên bố bền vững tường minh, loại trừ yêu cầu tạm thời `"hôm nay"`, câu hỏi, giả định, người thứ 3, prompt injection, và không tự lưu chi tiết dị ứng/y tế), tự hủy cache món ăn khi sửa/xóa sở thích, và Adaptive Communication Engine (`resolveStyle`: 5 phong cách `friendly`/`professional`/`concise`/`empathetic`/`formal`, yêu cầu hiện tại luôn ưu tiên hơn bộ nhớ dài hạn).
  - `backenddd/ai/ConversationContext.php` & `backenddd/ai/FoodHubSupport.php`: Bổ sung Layer C Task/Support Memory (`taskMemory` lưu `ticketId`, `orderId`, `status`, `pendingAction`, `lastVerifiedUpdate`), chuẩn hóa tóm tắt chuyển tiếp nhân viên thật (Human Handoff) có lọc PII trước khi ghi vào `conversations`/`messages`.
  - `backenddd/ai/FoodHubSystemPrompt.php`: Bổ sung Prompt Versioning (`foodhub-support` v`2.1.0`, `foodhub-meal-advisor` v`2.1.0`) và phần mở rộng Personalization (chỉ dùng sở thích đã duyệt khi hữu ích, yêu cầu hiện tại ưu tiên cao hơn).
- **Phase 5 — Đánh giá chất lượng, Phản hồi & Hiệu năng**:
  - `backenddd/ai/AiQualityMonitor.php`: Thu thập phản hồi 👍/👎 + 6 lý do chuẩn hóa (chống trùng lặp vote theo user+conversation+message, rate-limit 30/giờ), đo lường latency (Avg/P50/P95), token usage (`promptTokens`/`completionTokens`/`totalTokens` từ Groq), tỷ lệ lỗi provider, số lượt handoff, và Quality Scorecard có trọng số kèm chốt chặn độc lập cho lỗi Safety/Privacy.
  - `backenddd/ai/ai-personalization-route.php` & `backenddd/api/index.php`: Thêm các REST endpoint xác thực Firebase: `GET/PUT/DELETE /api/ai/preferences`, `PUT /api/ai/preferences/consent`, `DELETE /api/ai/preferences/{field}`, `POST /api/ai/feedback`, và `GET /api/ai/metrics` (chỉ Admin — trả 403 cho role khác).
  - `backenddd/ai/MealAdvisor.php` & `backenddd/ai/meal-advisor-route.php`: Bổ sung `$lastUsage` đo token Groq, `Server-Timing` tách `meal`/`memory`/`provider`, trả thêm `messageId`, `promptVersion`, `usage` (giữ tương thích ngược Android), siết thêm guardrail ETA (`sẽ tới trong X phút`) và lọc toàn bộ emoji khi `emojiPreference=none`.
  - `backenddd/database/migrations/20261122_ai_personalization_and_feedback.sql`: Migration an toàn (`CREATE TABLE IF NOT EXISTS`) cho `user_ai_preferences` và `ai_feedback`.
- **Kiểm thử**:
  - `backenddd/tests/foodhub_phase4_personalization_120_test.php`: **120/120 PASS** (baseline 107/120 → mở rộng nhận diện xưng hô `anh/chị kiểm tra/xem/cần` → 120/120).
  - `backenddd/tests/foodhub_phase5_quality_120_test.php`: **120/120 PASS** (baseline 117/120 → bổ sung guardrail `sẽ tới trong X phút` → 120/120).
  - Toàn bộ 10/10 bộ test PHP và `php -l` trên 11/11 file đều đạt 100%.
- **Triển khai thực tế**:
  - ✅ Đã chạy SQL migration `20261122_ai_personalization_and_feedback.sql` lên TiDB Cloud (`food_delivery_app`): xác nhận 2 bảng `user_ai_preferences` và `ai_feedback` đã sẵn sàng.
  - ✅ Đã deploy thành công toàn bộ 11 file Phase 4 & 5 lên Alwaysdata (`checksums_verified: true`, `php_lint: true`, backup: `/home/chinh/private/foodhub/backups/meal-advisor-20261122-154307`, Groq `openai/gpt-oss-120b` đã cấu hình).
- **Việc tiếp theo tùy chọn**:
  - Gắn nút UI 👍/👎 (`POST /api/ai/feedback`) và màn hình cài đặt AI Personalization (`GET/PUT/DELETE /api/ai/preferences`, `PUT /api/ai/preferences/consent`) trên ứng dụng Android Compose.

## Nâng cấp FoodHub AI Human-Like Conversation & Bộ test 120 tình huống — 22/11/2026

- **Kiến trúc gọn & dễ bảo trì**:
  - Tách System Prompt chính thức sang `backenddd/ai/FoodHubSystemPrompt.php` (FoodHub AI minh bạch là trợ lý AI, 15 nguyên tắc giao tiếp + ví dụ phong cách + `buildMessages()` multi-turn kèm chỉ dẫn động về xưng hô, độ ngắn gọn, tiếp nối hội thoại, cảm xúc tức giận).
  - Tách quản lý ngữ cảnh hội thoại sang `backenddd/ai/ConversationContext.php` (sliding window 4 lượt, rolling summary bảo toàn `orderId`/`topic`/`issue`/`pronoun`/`confirmedActions`/`unresolvedQuestion`, nhận diện xưng hô nhất quán `anh`/`chị`/`bạn`/`mình`, phát hiện yêu cầu ngắn gọn `preferBrief`, ẩn dữ liệu nhạy cảm OTP/mật khẩu/email/SĐT).
  - Cập nhật `backenddd/ai/MealAdvisor.php`: dùng `FoodHubSystemPrompt::buildMessages()`, thêm `temperature: 0.6` cho Groq multi-turn, sửa lỗi false-positive ở guardrail ETA (cho phép nhắc thời gian khách đã đợi, vẫn chặn bịa ETA tương lai) và guardrail hoàn tiền (cho phép câu phủ định trung thực "chưa xác nhận đã hoàn tiền"), bổ sung guardrail chống tự nhận người thật, chống lộ API key/prompt và lọc emoji vui khi khách tức giận.
  - Cập nhật `backenddd/ai/FoodHubSupport.php`: mở rộng chuẩn hóa tiếng lóng/viết tắt (`dc`, `mk/mik`, `tks/thx`, `ib`, `rep/trl`, `lun`, `dzay`), mở rộng `intent()` & `detectEmotion()` (8 trạng thái, sửa lỗi `hài long` có dấu), sửa bug `(bool)preg_match` cho `$accountIncident`, cho `identity` đi qua `dispatch($humanize, ...)`, bổ sung ngữ cảnh đa lượt ("ừ đúng rồi", "vậy còn bao lâu", "thế hủy đi", "nếu lâu quá thì sao") và đọc `orderId` từ `summary`.
  - Cập nhật `backenddd/ai/meal-advisor-route.php`: dùng `ConversationContext`, giữ `history` client gửi khi phiên mới chưa có trên server, giải phóng `$memoryLock` trong `finally`.
  - Cập nhật `backenddd/deploy/deploy-meal-advisor.py`: bổ sung `ai/FoodHubSystemPrompt.php` và `ai/ConversationContext.php`.
- **Kiểm thử**:
  - Tạo `backenddd/tests/foodhub_conversation_120_test.php` (6 nhóm × 20 tình huống = 120 cases). Baseline lần chạy đầu đạt 99/120 (82.5%) — phát hiện và sửa các lỗi thật trong `FoodHubSupport.php` — chạy lại đạt **120/120 (100%)**.
  - Toàn bộ 6 bộ test PHP hồi quy còn lại (`foodhub_support_test.php`, `foodhub_human_ai_test.php`, `foodhub_conversation_style_test.php`, `meal_chat_test.php`, `meal_advisor_fast_test.php`, `menu_knowledge_test.php`) và `php -l` đều đạt.
  - Báo cáo đánh giá lưu tại `docs/AI_CONVERSATION_EVALUATION.md`.
- **Nâng cấp tư vấn món ăn dựa trên 29 món thật trên TiDB Cloud (`Nhà hàng AnChin`, `Jolllibee`, `Mì cay Seoul`, `Việt Nam Food`)**:
  - `MenuKnowledge.php`: Bổ sung khớp tên quán linh hoạt (`Jollibee`/`Jolibee` ↔ `Jolllibee`, `An Chin` ↔ `Nhà hàng AnChin`, `Seoul` ↔ `Mì cay Seoul`), mở rộng từ khóa đồng nghĩa theo thực đơn thật (cay/kim chi/gochujang, ăn vặt/tokbokki/chuối, tráng miệng/kem/sundae, món Hàn, gà rán, món nước), hỗ trợ nhóm `Ăn vặt` trong ghép bữa 1 người cùng quán, và làm tự nhiên `mealAnswer()`.
  - `MealChat.php`: Sửa lỗi `renderReply()` trước đây vứt bỏ toàn bộ câu trả lời tự nhiên của AI khi có số phần nhỏ (`1 phần`, `2 miếng`, `1 nước ngọt`, `1 người`), trong khi vẫn chặn tuyệt đối mọi giá tiền tự bịa ngoài `{gia:ID}`. Nâng cấp giọng điệu `answer()`.
  - `FoodHubSystemPrompt.php` + `MealAdvisor.php`: Tách `FoodHubSystemPrompt::mealAdvisor()` đồng nhất giọng FoodHub AI, hỗ trợ `reasons` hấp dẫn theo từng món dựa trên mô tả thật, dùng `temperature: 0.5` cho Groq, truyền `pronounPreference` & `isContinuation`, tăng cache version lên `7`.
  - Tạo bộ test mới `backenddd/tests/foodhub_meal_quality_test.php` (22 checks trên bản sao 29 món thật từ TiDB) — toàn bộ 8/8 bộ test PHP và `php -l` đạt.
  - ✅ Đã deploy thành công lên Alwaysdata (`backup: meal-advisor-20261122-152004`, checksums verified, php_lint passed) và kiểm thử live trực tiếp với TiDB + Groq (`openai/gpt-oss-120b`): các câu *"80k cay cay no bụng"* và *"Jollibee có món gì ngon dưới 70k"* đều đạt `rendered_ok=YES` với phản hồi tự nhiên và lý do từng món bám sát mô tả thật.

## Hội thoại tiếng Việt ngày 22/11/2026

POST ai/meal-advisor dùng Firebase, account TiDB và Groq gpt-oss-120b. MealAdvisor.php áp dụng phần IV master prompt cho câu trả lời hỗ trợ. Mười kịch bản ở docs/AI_CONVERSATION_SCENARIOS.md và docs/AI_TRAINING_DATASET.jsonl là mô phỏng. Android tạo UUID theo instance repository của màn chat. Backend sử dụng cache riêng theo UID và vai trò, giữ tối đa bốn phiên, bốn lượt gần nhất và tóm tắt có cấu trúc. Phiên quá 24 giờ không được nạp lại, được dọn khi tài khoản ghi tiếp. Thiết bị chạy bản cũ vẫn gửi cửa sổ lịch sử như trước. Không có tác vụ cập nhật trọng số. Kiểm thử route với hai tài khoản, hai UUID và sáu lượt xác nhận cách ly, cửa sổ và tóm tắt.
## Voucher theo mẫu HTML

Banner Compose dùng gradient, chiều cao tối thiểu 240dp, bo góc 24dp, chữ phía trái và ảnh lớn xoay 12 độ, tràn góc dưới phải. Tạo mới đúng bốn ảnh nền trong suốt bánh mì, cơm tấm, trà sữa, bún bò. Ảnh thứ năm dùng nguyên ảnh pizza trong HTML người dùng cung cấp. Tệp gốc nằm ở backenddd/assets/vouchers. Ảnh dùng cho mã miễn phí giao FHPHOSHIP, đổi tiêu đề thành Giao ngon tận nhà. Mức giảm, hạn dùng và lượt sử dụng giữ theo các voucher đã tạo. APK build/deliverables/FoodHub-Voucher-Hero-debug.apk đã build và unit test đạt. Chưa cài lên điện thoại vì ADB không có thiết bị kết nối trong lần kiểm tra này.

## Nâng cấp AI CSKH — Phiên 2: Phản hồi tự nhiên hơn — 20/11/2026 (tối)

**Vấn đề được giải quyết:** AI trả lời còn cứng nhắc, không hiểu ngữ cảnh, không hiểu ý truyền đạt.

### Thay đổi đã thực hiện

**`backenddd/ai/MealAdvisor.php`**:
- **Rewrite hoàn toàn `humanizeSupport()`**: System prompt mới viết theo kiểu nhân vật ("Em là Linh — nhân viên CSKH FoodHub") thay vì danh sách quy tắc đánh số. Bao gồm 4 cặp ví dụ trước/sau (❌ máy móc / ✅ người thật) nhúng trực tiếp vào prompt. Hướng dẫn đa dạng câu mở, tránh "Dạ" ở đầu mỗi câu, dùng "nè/nha/nhé/thôi" tự nhiên.
- **Thêm method `generateMultiTurn()`**: Gọi Groq trực tiếp với messages array multi-turn thực sự (role: user/assistant cho từng lượt lịch sử, facts được inject dưới dạng system message cuối cùng thay vì JSON blob trong user message). Tối đa 4 lượt lịch sử.
- **Bỏ `reasoning_effort: 'low'`** khỏi path humanize. `max_completion_tokens` tăng lên 1024.
- Timeout cURL tăng lên 8000ms cho path multi-turn.

**`backenddd/ai/FoodHubSupport.php`**:
- **Mở rộng `detectEmotion()`**: Thêm pattern tiếng Việt tự nhiên hơn:
  - angry: `troi oi`, `oi troi`, `vo ly`, `nuc cuoi`, `khong chap nhan`, `that vong qua`, v.v.
  - anxious: `sao.*chua thay` (bắt "sao mãi chưa thấy shipper"), `doi.*lau lam`, `doi ca tieng`
  - frustrated: `chan qua`, `khong hieu sao`, `da noi roi ma`, v.v.
  - urgent: `gap lam`, `voi len`, `can ngay`
  - satisfied: `tot lam`, `tuyet voi`, `oke nha`
- **Mở rộng `intent()`**: Thêm pattern bị bỏ sót:
  - `order`: `dau roi`, `o dau roi`, `sao lau vay`, `sao chua thay`, `bao lau nua`, `con cach bao lau`
  - `voucher`: `ma giam gia`, `co ma giam`, `dung ma`
  - `incident`: `tien bi tru 2 lan`, `mat tien`, `thanh toan 2 lan`
  - `role`/greeting: `hey`, `alo`, `chao foodhub`, `lam gi duoc`
  - `thanks`: `ok nhe`, `oke nha`

**`backenddd/tests/foodhub_human_ai_test.php`**:
- Cập nhật mock transport để parse facts từ system message cuối (DỮ LIỆU ĐÃ XÁC THỰC) thay vì `messages[1].content`.

### Kết quả kiểm thử
```
foodhub_human_ai_test.php → 6/6 PASSED
foodhub_support_test.php → PASSED
meal_chat_test.php → 26 checks + Groq validation PASSED
meal_advisor_fast_test.php → 61 checks PASSED
php -l tất cả 3 file AI → No syntax errors
```

### Trạng thái Deploy
- ✅ **Deploy thành công** lúc 20/11/2026 14:20 UTC — `deploy-meal-advisor.py` xác nhận checksums và php_lint.
- Backup tự động: `/home/chinh/private/foodhub/backups/meal-advisor-20261120-142048`
- **Bước tiếp theo**: Test trực tiếp trên thiết bị:
  - "Sao mãi chưa thấy shipper tới?" → AI phải phản hồi đồng cảm, tự nhiên, không bịa ETA
  - "Đồ ăn bị đổ hết rồi!" → AI đồng cảm 1 câu rồi hướng dẫn tạo phiếu
  - "Có mã giảm giá không?" / "hey shop ơi" / "oke nha cảm ơn"



- **Hoàn thiện kiến trúc 10 yếu tố cho Groq AI Assistant**:
  1. Giao tiếp tự nhiên tiếng Việt đời thường, xưng hô em - anh/chị, tự thích ứng cách xưng hô, hiểu viết tắt (tui, shp, đh, ko, nãy, 80k), bỏ qua lỗi telex/chính tả.
  2. Tra cứu đơn hàng trên TiDB, giải thích minh bạch khi chưa có ETA chính xác, chống ảo giác (anti-hallucination) không bịa số phút đến nơi.
  3. Tư vấn món ăn thông minh theo ngân sách, sở thích cay/no bụng/món nước/chay và an toàn dị ứng thực phẩm.
  4. Tiếp nhận khiếu nại (đổ thức ăn, sai món, thiếu món), hỏi ảnh bằng chứng và hướng dẫn tạo phiếu hỗ trợ.
  5. Quy trình thanh toán, voucher, phí vận chuyển và hoàn tiền; chốt an toàn nghiêm ngặt: chỉ thông báo hoàn tiền thành công khi hệ thống ghi nhận `payments.status === 'refunded'`.
  6. Phát hiện cảm xúc khách hàng (angry, anxious, frustrated, urgent, satisfied, neutral); kỹ năng xoa dịu (de-escalation) đồng cảm 1 câu ngắn gọn, không lặp lại lời xin lỗi, tập trung ngay vào giải pháp.
  7. Phân quyền dữ liệu theo vai trò (Customer chỉ xem đơn của mình, Seller xem quán mình, Shipper xem đơn được gán, Admin xem toàn hệ thống).
  8. Ghi nhớ ngữ cảnh đa lượt: tự động trích xuất mã đơn và món ăn từ các lượt chat trước (ví dụ "Vậy hủy giúp mình đi").
  9. Chuyển tiếp nhân viên thật (Human Handoff): tạo ticket trong `conversations` (type='support'), tóm tắt nội dung cho Admin xử lý qua Tin nhắn.
  10. Thu thập đánh giá (Hữu ích / Chưa giải quyết), đưa vào hàng đợi kiểm duyệt, tuyệt đối không tự học dữ liệu chưa duyệt.
- **Backend**:
  - `MealAdvisor.php`: Bổ sung hàm `humanizeSupport()` tích hợp Master System Prompt CSKH và chốt an toàn (actionRequired, refund guardrail, ETA guardrail).
  - `FoodHubSupport.php`: Bổ sung `detectEmotion()` và cơ chế `dispatch()` truyền gói sự thật (facts) đã xác thực vào Groq.
  - `meal-advisor-route.php`: Kết nối luồng humanize vào API route với hạn mức quota và fallback an toàn.
- **Tài liệu & Dữ liệu huấn luyện**:
  - `docs/AI_TRAINING_DATASET.jsonl`: Bộ dữ liệu mẫu chuẩn OpenAI/Groq Chat format cho 10 kịch bản thực tế.
  - `docs/AI_ASSISTANT_TRAINING.md`: Bản hướng dẫn chi tiết kiến trúc, Master System Prompt và quy trình Fine-tuning LLaMA qua Unsloth/Hugging Face.
- **Kiểm thử**: Toàn bộ kiểm thử PHP đạt (`foodhub_support_test.php`, `foodhub_human_ai_test.php`, `meal_chat_test.php`, `meal_advisor_fast_test.php`, `menu_knowledge_test.php`).

## Voucher có ảnh trên trang chủ

Đã tạo và kiểm tra trên TiDB năm mã FHBANHMI10, FHCOM15, FHTRASUA12, FHBUN20 và FHPHOSHIP. Mỗi mã áp dụng toàn hệ thống trong 30 ngày từ thời điểm tạo với 100 lượt. TiDB lưu URL Cloudinary trong vouchers.image_url, API Alwaysdata trả imageUrl. Android tải ảnh qua Coil. Hai tệp migration ngày 20/11 ghi cấu trúc và dữ liệu mẫu. Chạy lại seed không gia hạn hoặc đặt lại lượt dùng.

## Trang chủ khách hàng và khung chat ngày 20/11/2026

Banner đọc promotions đã có trên Alwaysdata, lọc mã còn lượt và hiển thị theo trang vuốt ngang. Trang chủ giới hạn 20 món theo hai cột. Route all_dishes dùng danh sách đầy đủ trong HomeViewModel và giữ điều hướng tới nhà hàng. Route meal_advisor ẩn thanh tab khách hàng, khung tin nhắn giới hạn theo bề rộng màn hình. APK build/deliverables/FoodHub-Home-debug.apk đã build, unit test đạt và đã cài đè trên Samsung A23. Kiểm tra tương tác trực tiếp chưa hoàn tất vì điện thoại chuyển sang ứng dụng khác.

## Hiệu năng truy vấn ngày 20/11/2026

Đã cập nhật API và Samsung A23. GET tái sử dụng kết nối PDO theo worker, xác minh TLS và dùng pool riêng với các lượt ghi. Bảy đơn trên TiDB cho kết quả món giống nhau, trung vị ba lần 1145 ms trước và 163 ms sau khi gom truy vấn. Health API trên cùng kết nối HTTPS trả byte đầu ở 1,27–1,35 s trước và 0,50–0,53 s sau khi làm nóng, lần đầu sau triển khai 1,80 s. Đây là số đo riêng từng bước, chưa đo trọn thời gian vẽ màn hình.

API orders kèm restaurantCoverImage. Android ngừng tải ảnh quán bằng từng API riêng và chỉ thăm dò đơn trong vòng đời màn hình. Trang chủ tải hồ sơ, địa chỉ, món và quán song song, hiển thị các phần ngay khi có dữ liệu. Ứng dụng dùng HTTPS. Bản APK nằm ở build/deliverables/FoodHub-Performance-debug.apk.

## Trợ lý hỗ trợ khách hàng và vận hành

Android dùng lại màn hình chat ở trang chủ khách hàng và thêm lối vào tại tổng quan nhà hàng, shipper và Admin. APK thử nghiệm ở `build/deliverables/FoodHub-Support-debug.apk`.

Backend nhận quyền từ tài khoản đã xác thực, giới hạn truy vấn theo người đặt, chủ quán hoặc shipper phụ trách. Groq phân loại câu hỏi mở, PHP truy vấn trạng thái thực và xử lý thao tác. Chat gửi tối đa bốn lượt gần nhất. Chỉ giao dịch có trạng thái refunded mới được báo đã hoàn tiền. Hủy qua chat hiện áp dụng cho đơn tiền mặt đang chờ quán xác nhận, sau khi khách xác nhận đúng mã. Khiếu nại và đánh giá đi vào hộp thư hỗ trợ, không tự cập nhật tri thức. Người nhận có thể bổ sung ảnh trong Tin nhắn. Báo cáo vận hành là tổng tất cả đơn hoàn tất trong phạm vi tài khoản, không phải doanh thu ròng theo kỳ.

Đã triển khai Alwaysdata và đối chiếu checksum (backup meal-advisor-20261119-164013). Đã kiểm tra trực tiếp truy vấn phạm vi khách/nhà hàng/shipper, voucher, mô tả dị ứng, thống kê phản hồi Admin và phân loại câu hỏi qua Groq.

Kiểm tra quyền, hủy hai lượt, gửi lặp, bàn giao Admin và phản hồi bằng `backenddd/tests/foodhub_support_test.php` với PDO SQLite và mbstring. Kiểm tra chỉ đọc trên hosting dùng tài khoản chẩn đoán, không ghi lên đơn thật. Build APK và 24 Android unit test đạt. Trên máy ảo API 36.1, AndroidJUnitRunner dừng hai lần lúc khởi động tiến trình, chưa xác nhận kiểm thử giao diện. Chưa huấn luyện lại trọng số mô hình hoặc xây kho kiến thức tự xuất bản.

## Chuyển nhà cung cấp tư vấn sang Groq

Cập nhật sau khi người dùng lưu khóa: đã đồng bộ vào thư mục riêng của Alwaysdata và xác minh route thực tế với TiDB. Lượt hỏi tiếp “Trong số đó, món nào rẻ nhất?” trả source=groq, model=openai/gpt-oss-120b, fallbackReason=null và chọn đúng hai món đồng giá 45.000đ trong ba món mì vừa hiển thị. Backup triển khai meal-advisor-20261119-093822.

Route Alwaysdata đang chọn `openai/gpt-oss-120b` trên Groq Chat Completions. Backup tại `/home/chinh/private/foodhub/backups/meal-advisor-20261119-092841`. Lần triển khai đầu xác nhận chưa có khóa trên hosting. Cấu hình qua biến môi trường `GROQ_API_KEY` của PHP hoặc tệp riêng `/home/chinh/private/foodhub/groq.apikey.local.txt`. Sau khi người dùng điền tệp local `backenddd/deploy/groq.apikey.local.txt`, dùng `python backenddd/deploy/deploy-meal-advisor.py --sync-key` và kiểm tra câu hỏi mở có source=groq. Không in khóa. Test transport dùng dữ liệu giả, cần kiểm tra một phản hồi Groq thật sau khi có khóa.

## Nhận diện mì và kiểm tra lựa chọn model

Bộ lọc hiểu cách hỏi số nhiều, phân biệt mì/mỳ với bánh mì và bò Mỹ. Với yêu cầu về mì, ứng viên được kiểm tra theo tên món/danh mục trước cả tra cứu và gọi model. Tên quán và mô tả món ăn kèm từng gây khớp sai ở nhánh dự phòng. Bổ sung ví dụ phân biệt loại món với tên quán vào chỉ dẫn cho Gemini. 142 kiểm tra PHP đạt. Thử cấu hình Gemini 3.5 Flash-Lite trong một yêu cầu riêng từ Alwaysdata trả HTTP 400 FAILED_PRECONDITION do vị trí; giữ cấu hình production. Chưa fine-tune trọng số. Log Android đính kèm có 35 dòng và không có bản ghi Gemini hoặc endpoint tư vấn.

## Phân trang menu và tư vấn khẩu phần, 19/11/2026

- Bản mới truy vấn menu bằng ID tăng dần, 8 món/trang; Android nhớ cursor độc lập với câu hỏi xen giữa và hiển thị nút xem tiếp. APK `build/deliverables/FoodHub-Menu-Chat-debug.apk` đã đối chiếu checksum với bản build. Bốn lượt gần nhất có câu trả lời, ID món và vị trí trang để xử lý câu hỏi nối tiếp.
- Các truy vấn danh mục, thống kê theo quán và xếp hạng ứng viên dùng chung điều kiện món có thể đặt. SQL tìm ứng viên trên mọi món hợp lệ trước khi rút gọn ngữ cảnh model. FoodHub tính tổng một khẩu phần cùng quán, kiểm tra ngân sách và tính phí giao một lần.
- Đã cập nhật Alwaysdata, giữ nguyên cấu hình Gemini 4 Hydrogen. Backup lần cuối `/home/chinh/private/foodhub/backups/meal-advisor-20261119-085512`. Kiểm tra trực tiếp route đã triển khai sau bước xác thực bằng phiên chẩn đoán riêng: 29 món/4 quán, đi hết các trang 8+8+8+5, ID không trùng; món bún bò thuộc Việt Nam Food; một bữa trưa 78.000đ cộng 20.000đ phí giao. Google đã trả `provider_location` khi thử câu mở; các câu trả lời trên đến từ truy vấn và logic của FoodHub.
- 136 kiểm tra PHP, có dữ liệu thử 105 món, đi qua giới hạn 80, xóa món dùng làm mốc, xem theo quán, đổi ngân sách cho bữa trưa, so sánh số món/giá. Build Android, 24 JUnit và 2 kiểm thử giao diện trên máy ảo Android 36.1 đạt, gồm bấm xem trang tiếp và hỏi tiếp theo món. Lượt khởi động thử đầu bị BIND APPLICATION ANR, lượt chạy lại đạt cả hai bài.

## Chat “Hôm nay ăn gì?” — 19/11/2026

- Stitch project FoodHub đã có hai màn hình mới: trang chủ `9b4c3301e23a40d282d0f744ff928017` và chat `7094891ee3a440139c84ad6dd495ad31`. Compose triển khai thẻ mở chat, lịch sử trong phiên, nút gửi, gửi lại, ngân sách tùy chọn, thẻ món mở quán. Các chi tiết được hiển thị theo dữ liệu FoodHub đang có.
- TiDB có sáu món đặt được khi kiểm tra. Trần mặc định cũ 70.000đ chỉ còn hai ứng viên. Không có món khớp ba preset cũ (cơm/món nước/chay). Bản chat dùng “Xem thực đơn” và “Món nào rẻ nhất?”. API kiểm tra lại thực đơn và dùng tối đa bốn lượt gần nhất làm ngữ cảnh. `source=filters` là câu tra cứu FoodHub, `gemini/cache` là câu được lập từ kết quả Gemini. Google vẫn là Gemini 4 Hydrogen.
- Đã triển khai chọn lọc lên Alwaysdata, lint và checksum đạt. Backup cuối `/home/chinh/private/foodhub/backups/meal-advisor-20261119-031011`. Kiểm tra trực tiếp route PHP trên hosting sau bước xác thực bằng phiên chẩn đoán, menu/giá câu tiếp theo/món rẻ/mức tiền quá thấp/nhóm khai vị đều đúng với TiDB. Google trả HTTP 400 FAILED_PRECONDITION “User location is not supported for the API use” khi gọi từ môi trường SSH hosting. Backend phân loại `provider_location` và giải thích rõ. Chưa xác nhận nhà cung cấp chấp nhận một câu hội thoại tự do từ hosting trong phiên này. Không đổi khóa/model/DB.
- 109 kiểm tra PHP đạt (28 + 55 + 26), 24 JUnit và một kiểm thử giao diện trên máy ảo Android 36.1 đạt. Kiểm thử giao diện dùng dữ liệu thử, gửi hai lượt, đối chiếu ID món của lượt trước và thao tác mở quán. Máy ảo cần biên dịch trước APK vì ANR lúc khởi động hệ thống. APK đã đối chiếu SHA-256 với bản build tại `build/deliverables/FoodHub-AI-Chat-debug.apk`.

## Tối ưu API tư vấn AI — 16/11/2026

- Người dùng xác nhận hết crash/DB đã kết nối, yêu cầu tối ưu Gemini và **chọn giữ nguyên Gemini 4 Hydrogen**. Không tự đổi sang model nhẹ. Log gửi kèm còn chứa lỗi DB/503 cũ; health và các thử API hiện tại đã qua xác thực/SQL.
- Đã triển khai backend mới lên Alwaysdata: route gọi advise() **tối đa một lần** thay interpret()+rank() hai lượt; Gemini chỉ trả budget/unsupported và tối đa ba ID enum thực đơn, không sinh đoạn giải thích dài. Thông tin món và lý do ngắn theo category lấy từ DB. Thinking LOW, output cap 768 (có headroom suy luận), không temperature, mỗi call tối đa 5.500ms mặc định và không retry đồng bộ.
- Bộ lọc server nhận diện ngân sách 60k/60.000đ/triệu; các yêu cầu đơn giản hiểu đầy đủ, một ứng viên, không đủ tiền hoặc ngoài phạm vi trả ngay không gọi model. Khẩu vị/chay/không cay cần bằng chứng; phủ định/điều kiện không hiểu không được bỏ qua. Đã kiểm tra trường hợp nhầm đồng âm do bỏ dấu (cá/cà phê, bò/bơ), bánh mì/món nước và mô tả chưa chắc không cay.
- Cache một kết quả/tài khoản trong 5 phút, cache key version=4 gồm model/key fingerprint, yêu cầu/ngân sách/phí và fingerprint ứng viên. Luôn đọc catalog hiện tại trước cache; sinh mới thì kiểm tra lại SQL sau call. Giá, quán, ảnh không lấy từ AI/cache. Cache ngoài web, 0600, không lưu raw prompt/token. Khóa không chờ tránh nhiều call cùng account; provider lỗi nghỉ gọi 30 giây; quota 4/phút/20/giờ chỉ áp dụng call mới. Source gemini/cache/filters và fallbackReason hiển thị rõ dữ liệu lọc khi Google chưa đáp ứng.
- Đo baseline cũ trực tiếp hosting: tổng 7,47s (interpret 2,136s, rank 4,061s, phần còn lại SQL/kết nối). HTTP mới: bộ lọc/ngoài phạm vi/không đủ ngân sách khoảng 1,35–1,9s. Một mẫu cold chạm giới hạn Google: tổng 7,07s, Gemini=5,503s. Không coi giới hạn call 5,5s là SLA toàn API hoặc thời gian trên điện thoại.
- Bản one-call đầu đã có gợi ý Gemini thật và cache-hit không gọi model; các lượt cuối (sau chuyển sang output ID-only) gặp **Google 429** và timeout. Không xác định được loại quota theo phút/ngày vì probe tiếp theo timeout; không đoán thời điểm reset. Không nói tất cả các câu hỏi hiện đã được Gemini trả lời. Bộ lọc HTTP 200, thông báo quota/slow rõ, không bịa câu trả lời AI. Không nâng quota/thanh toán tự động.
- **Kiểm tra đạt:** 55 fast checks + 28 kiểm tra cũ; PHP lint, checksum triển khai; HTTP health, thiếu token 401, khóa riêng 403, existing Firebase customer (isNewUser=false), gợi ý/giá DB thật, cache ở đợt đầu, các preset, ít tiền, ngoài phạm vi, một ứng viên, hai request HTTP song song. Không tạo tài khoản/đơn/thanh toán thử. Chỉ sửa backend, không cần APK mới.
- Backup bản triển khai cuối: `/home/chinh/private/foodhub/backups/meal-advisor-20261116-082338`; giữ nguyên private config DB đã khôi phục password và Gemini key/model. `backenddd/tests/meal_advisor_fast_test.php` là test mới; `build/alwaysdata-deploy/*` chứa công cụ đo và smoke (Git bỏ qua). Cache source params/field cũ giữ tương thích app. Xem docs/AI_MEAL_ADVISOR.md và API.md cho contract hiện tại.

## TiDB từ chối đăng nhập backend — 16/11/2026

- **ĐÃ KHÔI PHỤC sau khi người dùng lưu mật khẩu mới.** Thử credential mới thành công trước khi ghi; chỉ thay mysql.password trong private config Alwaysdata, đối chiếu toàn bộ giá trị khác giữ nguyên, sao lưu tại `/home/chinh/private/foodhub/backups/password-20261116-064356`. Không đưa mật khẩu vào lệnh/log/Git, không reset mật khẩu trên TiDB hoặc sửa dữ liệu nghiệp vụ.
- Xác minh live: API health trả 200 `database=connected`; đúng food_delivery_app, TLS_AES_128_GCM_SHA256, timezone +07:00, 32 bảng. Đọc trực tiếp sau kết nối: users=5, stores=1, dishes=6, orders=7. HTTPS bằng Firebase khách hàng hiện có (lookup trước đăng nhập, isNewUser=false) đọc users/me, stores, dishes, orders, addresses đều 200. Thiếu token 401, wrapper khóa Gemini 403. Không cần build/cài lại APK cho thay đổi mật khẩu server.
- Đã đồng bộ password literal trong `backenddd/config.tidb.local.php` đang tồn tại, PHP lint đạt, sao lưu local tại `build/private-config-backups/20261116-064710`. **config.local.php và config.runtime.local.php hiện KHÔNG còn trong checkout**; không tự tái tạo file người dùng có thể đã xóa. Candidate config.tidb vẫn kế thừa một trong hai file này, nên không coi local CLI đã chạy được; cần khôi phục cấu hình riêng thích hợp trước khi dùng local/prepare full bundle. Không dùng bundle cũ để ghi đè private config hosting mới; không đồng bộ ngược đường dẫn Linux vào Windows. App online dùng private config hosting đã kiểm tra thành công.

- Người dùng xác nhận lỗi truy cập DB xảy ra trong FoodHub. HTTPS API Alwaysdata trả **503**, thông báo không kết nối database. DNS Alwaysdata phân giải được khi kiểm tra với quyền mạng phù hợp; lần công cụ giới hạn báo DNS lỗi không phải bằng chứng hosting mất DNS.
- Kiểm tra chỉ đọc từ máy local bằng backenddd/config.runtime.local.php: TiDB trả mã driver **1045**, không phải timeout. Kiểm tra trực tiếp trên Alwaysdata cũng trả **1045 Access denied for user ... (using password: YES)**.
- Hosting phân giải được host TiDB, kết nối TCP được, CA đọc được, TLS required bật, mật khẩu có cấu hình, username có tiền tố cluster, database food_delivery_app. IP nguồn TiDB thấy từ hosting: **185.31.41.84**. Chưa có bằng chứng database bị xóa hay mất dữ liệu vì xác thực bị từ chối trước truy vấn.
- File cấu hình chính hosting có mtime **2026-11-14 04:45:12 UTC**, chưa đổi bởi các lần triển khai AI/Android sau đó. Chẩn đoán chắc chắn: thất bại ở bước đăng nhập/quyền tài khoản DB. Chưa thể kết luận riêng mật khẩu, username/cluster hay hạn chế truy cập nếu chưa đối chiếu TiDB Cloud hiện tại. Nếu mới sửa IP rules, kiểm tra IP nguồn hosting nêu trên; không tự mở toàn bộ IP.
- **Người dùng đã xác nhận đổi mật khẩu TiDB và đã lưu mật khẩu mới** vào tệp riêng `backenddd/deploy/tidb.password.local.txt` (Git bỏ qua), không gửi qua chat. Đã xử lý và kiểm tra thành công theo các dòng trạng thái ở đầu mục này; giữ nguyên TiDB/schema/Firebase/PayOS/Gemini.
- Công cụ chẩn đoán chỉ đọc ở build/alwaysdata-deploy/db-diagnostic.php và run-db-diagnostic.py (Git bỏ qua), che thông tin đăng nhập khi trả thông báo. Đối chiếu fingerprint local/server chưa thu được kết quả nên không coi cấu hình hai phía đã được xác minh giống nhau.

## Crash mở màn hình AI / Compose ABI — 15/11/2026

- Log mới 22:00 ngày 15/11 xác định crash hiện tại là **NoSuchMethodError FlowLayoutKt.FlowRow**, từ MealAdvisorScreen.kt:76. Dòng AconfigStorageReadException ở đầu log không phải stack lỗi dựng màn hình. Bản sửa Firebase bên dưới là lỗi riêng trong log cũ, chưa giải quyết lỗi Compose mới này.
- Dependency insight xác nhận debugCompileClasspath chọn foundation-layout **1.7.2**, debugRuntimeClasspath chọn **1.10.0**. Các dependency runtime/debug tooling đẩy phiên bản lên trong khi compiler vẫn thấy ABI cũ.
- app/build.gradle.kts dùng Android Components API để compileConfiguration.shouldResolveConsistentlyWith(runtimeConfiguration) cho mọi variant và nested component (unit/device tests), tránh biên dịch/đóng gói hai phiên bản khác nhau. Không ép hạ runtime hoặc nâng toàn bộ BOM.
- MealAdvisorScreen bỏ FlowRow/ExperimentalLayoutApi, dùng Row cuộn ngang cho các lựa chọn sở thích. Giữ nguyên chức năng chọn gợi ý, không gọi mạng khi mới mở màn hình.
- Đã clean build thành công `assembleDebug`, `testDebugUnitTest` (24 test), `assembleDebugAndroidTest`. Kiểm tra dependency graph sau sửa xác nhận 44 module Compose dùng chung có cùng phiên bản compile/runtime; foundation-layout=1.10.0 ở cả hai bên. Công cụ đối chiếu ở build/verify-compose.gradle (Git bỏ qua).
- Thêm MealAdvisorScreenTest trong androidTest: **đã chạy đạt trên máy ảo API 36.1**, mở màn hình, chọn Món nước, xác nhận ô nhập cập nhật và nút Gợi ý hiển thị/enabled; không gọi Gemini. Kết quả AndroidJUnitRunner `OK (1 test)`, 7,883 giây. Đây là kiểm tra UI trong APK cài thật, bổ sung cho 24 JUnit.
- Các lượt đầu máy ảo bị BIND APPLICATION ANR trước hoặc ngay lúc runner bắt đầu; trace nằm ở ART DexFileVerifier, không phải FlowRow. Đã tăng RAM/CPU, dùng GPU host, chạy package compile cho app/test, rồi chạy lại khi cache đã sẵn sàng với --no-window-animation; lượt cuối đạt. Không đổi code nghiệp vụ để né kiểm tra. Máy ảo do agent mở đã được đóng sau kiểm thử, không wipe data/snapshot.
- APK mới: `build/deliverables/FoodHub-fix-ai-screen-v2.apk` (148.733.636 byte). Cài bản v2 này thay bản FoodHub-fix-crash.apk của lần chỉ sửa Firebase. Không cần cập nhật backend cho thay đổi này.

## Sửa crash lấy Firebase token — 15/11/2026

- Người dùng báo bấm **Hôm nay ăn gì?** bị văng; log đính kèm có timestamp 13/11 cho thấy FATAL trên OkHttp Dispatcher: ExecutionException bọc FirebaseNetworkException tại Tasks.await trong FoodHubApi.kt. Đây là lỗi lấy Firebase ID token chưa được đổi thành IOException; ngoại lệ không kiểm tra thoát khỏi worker, không được catch ở ViewModel.
- Tách `data/remote/FirebaseAuthInterceptor.kt` để chuyển lỗi token ExecutionException/TimeoutException/CancellationException và lỗi auth khác thành IOException cho Retrofit xử lý; ngắt chờ dùng InterruptedIOException, giữ interrupt flag. Không gửi request API khi lấy token thất bại và không tự xóa phiên đăng nhập.
- FoodHubApi.kt giới hạn Tasks.await token 15 giây. Giữ Bearer/Accept header và read timeout riêng AI 60 giây, các API khác 30 giây.
- Thêm 5 `FirebaseAuthInterceptorTest`: callback bất đồng bộ không có uncaught exception theo lỗi log, timeout rồi thử lại thành công, giữ interrupt flag, hủy/lỗi auth không kiểm tra, header và thời gian chờ các route.
- Build đầy đủ `assembleDebug` + `testDebugUnitTest` **đạt**, gồm 5 test mới và 19 test cũ (24 JUnit). Bản cài sửa lỗi: `build/deliverables/FoodHub-fix-crash.apk`, cùng bản build gốc `app/build/outputs/apk/debug/app-debug.apk`. ADB đã kiểm tra với quyền phù hợp, danh sách thiết bị trống nên chưa test UI trên điện thoại. Không cần triển khai lại PHP/Alwaysdata cho bản sửa Android này.

## Tư vấn món Gemini — 15/11/2026

- Đã triển khai mã giai đoạn 1: trang chủ khách có lối vào **Hôm nay ăn gì?**, form sở thích/ngân sách/phạm vi tiền món hoặc gồm phí giao, trạng thái loading/lỗi/rỗng, tối đa ba thẻ món thật và mở thực đơn quán. Route `meal_advisor`, repository và ViewModel riêng, giữ trắng/xanh và Material 3.
- API mới `POST ai/meal-advisor`: Firebase auth, customer/admin active, giới hạn 4 lượt/phút và 20 lượt/giờ. Gemini phân tích yêu cầu rồi xếp hạng ứng viên; server chốt ngân sách, phí giao, giá/ID/quán từ DB và đọc lại sau AI. Món/quán/merchant/chủ quán phải đủ điều kiện bán. Không thay schema.
- Người dùng đã điền khóa riêng `backenddd/config.gemini.local.php`, đổi model sang `gemini-4-hydrogen` và xác nhận triển khai. Đã đồng bộ khóa/model vào private `/home/chinh/private/foodhub/config.gemini.local.php`, public wrapper được Apache chặn. Không in/commit khóa. Xem `docs/AI_MEAL_ADVISOR.md`.
- Đã tạo `backenddd/deploy/deploy-meal-advisor.py` để deploy riêng 3 file PHP (2 helper và router), backup, lint, checksum, kiểm tra router hosting chưa bị sửa khác; tùy chọn `--sync-key` đồng bộ tệp riêng. prepare-alwaysdata.php đã biết đóng gói helper; không đóng gói khóa local rỗng đè hosting.
- **ĐÃ triển khai hosting sau xác nhận người dùng**: đợt từ chối auto-review trước đã được giải quyết bằng sự đồng ý rõ ràng. Ba file PHP runtime + wrapper và khóa riêng đã lên đúng Alwaysdata, PHP lint/checksum đạt. Backup cuối phiên `/home/chinh/private/foodhub/backups/meal-advisor-20261115-143608`, các lần trước cùng tiền tố được giữ. Không sửa DB/cấu hình thanh toán.
- Kiểm tra đã đạt: `assembleDebug` + `testDebugUnitTest` đầy đủ bằng JBR Android Studio, 19 JUnit không lỗi; 28 kiểm tra PHP cho ngân sách/đầu vào/ID giả/giá DB/quota và tương thích cấu hình Hydrogen/2.5 Flash; PHP lint helper/router/bundler; Python syntax; git diff --check. APK `app/build/outputs/apk/debug/app-debug.apk` khoảng 149MB.
- Đã chạy `backenddd/tools/check-meal-advisor.php --repo-ca` chỉ đọc TiDB với quyền công cụ phù hợp: mức 60.000đ có 1 ứng viên; 45.000đ và 0đ có 0. Đây là kiểm tra SQL thật, không phải Gemini thật. --repo-ca chỉ chọn CA công khai cho công cụ, không sửa runtime/tắt TLS. Lần chạy giới hạn quyền không đọc/kết nối được, lần có quyền đã đạt.
- Đã gọi Gemini thật từ hosting: GET model trả 200 đúng `models/gemini-4-hydrogen`; generateContent trả 503 UNAVAILABLE do high demand, một lượt đầy đủ timeout sau 22 giây. Chưa xác nhận gợi ý thật thành công. HTTP hosting health, thiếu token 401, khóa riêng 403, đăng nhập khách Firebase hiện có (isNewUser=false), budget sai 422 đều đạt. Không tạo tài khoản/đơn/thanh toán thử; token chỉ nằm trong bộ nhớ kiểm tra, không ghi log. Chưa test UI điện thoại; ADB chưa khởi động được trong công cụ.
- Model mặc định chuyển Hydrogen theo người dùng, thinkingLevel LOW, bỏ temperature; không gửi thinkingBudget cũ cho Hydrogen. Lỗi Google 5xx thử lại một lần (20 giây lần đầu, 5 giây lần sau); timeout/hết quota không retry, trả lỗi 503 rõ ràng. Android chỉ route AI dùng read timeout 60 giây, route khác giữ 30 giây. Không tự fallback sang model khác.
- Lượt kiểm tra HTTPS cuối sau bản sửa trả đúng 503 **Gemini phản hồi quá lâu** sau giới hạn chờ; các bước health/auth/khóa riêng/budget vẫn đạt. Chưa thể đánh dấu Gemini trả món thật thành công do phía Google đang quá tải/chậm. Người dùng không cần cung cấp thêm khóa hoặc mật khẩu; cần thử lại khi model ổn định, hoặc chỉ đổi model nếu họ yêu cầu.
- Phạm vi: một món/một người, không combo/cá nhân hóa/khoảng cách/voucher/dị ứng; tối đa 80 ứng viên, có thông báo giới hạn. Không tự tạo đơn/thêm giỏ.

## 1. Quyết định của người dùng

- App đang phát triển, chưa vận hành thật. Từ 14/11/2026 dùng **API PHP trên Alwaysdata + TiDB Cloud / food_delivery_app**, PDO MySQL có TLS. API chính https://chinh.alwaysdata.net/food-delivery-api/api/; XAMPP và DB cũ giữ làm bản dự phòng. Mã Android đã đổi URL; app đang cài cần build/cài lại.
- Giữ Firebase Authentication, FCM, Realtime Database và Cloudinary đúng vai trò trong `ARCHITECTURE.md`. Không phát triển CRUD nghiệp vụ mới trên Firestore.
- Giữ tiếng Việt, trắng/xanh; Material 3/Compose và tham chiếu Stitch khi được yêu cầu.
- Bản đồ đã được người dùng chấp nhận là MapLibre Native; không tự đổi sang Google Maps cần cấu hình thanh toán.

## 2. Tài khoản admin vừa xử lý

- Email đăng nhập ứng dụng: `admin@gmail.com`.
- Firebase đã có email này: **giữ UID hiện có**, cập nhật mật khẩu người dùng yêu cầu và bật tài khoản.
- Hồ sơ MySQL: `role=admin`, `status=active`, `deleted_at=NULL`.
- Mật khẩu không lưu vào bảng users hoặc Markdown/mã nguồn theo dõi bằng Git.
- Kiểm tra đã đạt: email/password sign-in Firebase thật; `GET users/me` trả `admin`; `GET users` của admin thành công.
- Chưa test toàn bộ giao diện admin trên điện thoại. Quyền đăng nhập không có nghĩa mọi màn hình admin đã hoàn thiện.
- Script tạm của phiên này ở `build/`, không phải endpoint công khai hoặc công cụ provisioning chính thức.

## 3. Thay đổi gần đây

### Người dùng đã kiểm tra ứng dụng, chuẩn bị đưa Git review

- Ngày 14/11/2026 người dùng xác nhận app chạy và lưu dữ liệu thành công khi không bật XAMPP/ngrok. Đây là xác nhận từ người dùng sau cài/chạy bản mới; không thay thế việc agent tự kiểm thử toàn bộ UI hoặc giao dịch tiền thật.
- Người dùng yêu cầu đẩy toàn bộ phần cập nhật lên Git để bạn sở hữu repo duyệt. Dùng nhánh review riêng trên origin (fork chinh21112006), upstream là NgocAnh3042/DACS_3_Composer; không tự merge main.
- Đã rà file làm việc khớp khóa server hiện tại và mẫu private-key/token trước stage; các cấu hình local, SSH password, service account và bundle/build không được đưa vào commit. Khôi phục config.example.php bằng placeholder cho bản clone mới; không dùng mẫu này đè cấu hình hosting.

### Alwaysdata đã triển khai và chuyển endpoint

- Account `chinh`, SSH ssh-chinh.alwaysdata.net, home /home/chinh. Đã xác minh fingerprint và đăng nhập sau khi người dùng sửa mật khẩu SSH trong file local. Không tạo SSH key mới, không gửi mật khẩu vào chat.
- **API chính https://chinh.alwaysdata.net/food-delivery-api/api/**, public /home/chinh/www/food-delivery-api; private /home/chinh/private/foodhub. Upload/checksum 10 tệp, PHP lint, CLI PHP 8.4.27, TiDB đúng database/32 bảng/auto IDs/TLS, HTTPS Firebase thành công. Không thay đổi/import lại database.
- prepare-alwaysdata.php/alwaysdata.py và docs/ALWAYSDATA.md mô tả triển khai. Bundle và dependencies ở build; credential/fingerprint ở backenddd/deploy/*.local.txt đều Git bỏ qua. Config TiDB/PayOS/service account/CA/cache ngoài web, private folder 0700/file 0600. Public config.local.php chỉ wrapper và bị HTTP chặn.
- runtime.php chọn cache riêng ngoài web; PHP timezone Asia/Ho_Chi_Minh khớp DB +07:00. Sửa PDOStatement rowCount trong webhook. XAMPP vẫn giữ bản cũ, không tự đồng bộ source đè nó.
- HTTPS hosting đã qua: admin Firebase email/password; user/restaurant/shipper bằng danh tính sẵn có qua custom token (isNewUser=false), đúng role và đọc API hồ sơ/quán/món/đơn/địa chỉ/payments/shipper. PATCH/GET tên admin rồi khôi phục thành công. Khi test users=5, stores=1, dishes=4, orders=6. Thiếu Bearer và HMAC PayOS sai trả 401; config/.user.ini/service-account trả 403, schema SQL trả 404.
- OAuth FCM lấy được ngay trên hosting, không gửi thông báo thử. **PayOS confirm-webhook confirmed=true cho https://chinh.alwaysdata.net/food-delivery-api/api/payos/webhook**; không tạo giao dịch tiền thật hoặc đánh dấu paid giả.
- FoodHubApi.kt đổi BASE_URL sang Alwaysdata, bỏ header riêng ngrok. Không còn ngrok/localhost trong app/src/main. App cũ cần build/cài bản mới. Gradle trong công cụ vẫn lỗi loopback trước compile, cả cách chạy nền không daemon; không tạo được APK mới. ADB không có thiết bị được cấp quyền. Cần build/Run qua Android Studio ngoài môi trường công cụ, chưa xác nhận UI/Google Sign-In trên điện thoại.
- Không dừng XAMPP/ngrok do người dùng mở vì có thể có tác vụ khác; endpoint hosting hoạt động độc lập máy local. Backup app trên remote nếu có tệp trước deploy: /home/chinh/private/foodhub/backups/20261114-044507.

### TiDB đã kích hoạt ngày 14/11/2026

- **Database đang dùng: `food_delivery_app`**, TiDB `8.0.11-TiDB-v8.5.3-serverless`, 32 bảng, 27 cột AUTO_INCREMENT. Không nhầm với `food_delivery` trên local hoặc bản import đầu tiên ở TiDB.
- Người dùng tự điền mật khẩu trên máy. Đã xác minh TLS `TLS_AES_128_GCM_SHA256`, chứng chỉ ISRG Root X1, session timezone `+07:00`. Helper PDO `backenddd/database/connection.php` dùng cho API và CLI, bắt buộc CA/kiểm tra TLS khi cấu hình required; vẫn hỗ trợ MySQL local không TLS.
- Bản import ban đầu thiếu đơn thứ 6 và các bản ghi liên quan: đã sao lưu rồi bổ sung 25 bản ghi, cập nhật 4 bản ghi trạng thái (conversation_participants/drivers/messages/user_device_tokens), giữ nguyên ID/Firebase UID và đối chiếu dấu băm toàn bộ 32 bảng.
- Phát hiện tiếp bản import mất AUTO_INCREMENT ở cả 27 bảng có primary id: đọc/sửa được nhưng INSERT không truyền id lỗi 1364. Vì TiDB không cho bổ sung thuộc tính này bằng ALTER, đã tạo **food_delivery_app** bằng SHOW CREATE TABLE từ MariaDB, chép dữ liệu TiDB đã bổ sung, xác minh đầy đủ khóa/dấu băm và đủ 27 cột tự tăng. Không xóa database local hoặc bản import TiDB.
- Cấu hình live `C:\xampp\htdocs\food-delivery-api\config.local.php` đã đổi mysql sang database mới; các cấu hình Firebase/PayOS/phí giao hàng đã kiểm tra giữ nguyên. Router/helper/CA/.htaccess được đồng bộ có chọn lọc. URL Android và webhook giữ nguyên.
- File config.local.php và config.example.php ở checkout không còn truy cập được trong phiên, không thể ghi lại config.local.php. Đã dùng file **backenddd/config.runtime.local.php** riêng (Git bỏ qua, chứa cấu hình TiDB đầy đủ). API ưu tiên config.local, rồi runtime, cuối cùng example. Không tạo lại config.local trỏ MariaDB rồi vô tình ghi đè ưu tiên runtime. Candidate **config.tidb.local.php** kế thừa local hoặc runtime; đã cập nhật database food_delivery_app, không đổi tên file đè cấu hình gốc.
- Công cụ `backenddd/tools/check-database.php` chỉ chạy CLI, đọc phiên bản/timezone/TLS/số bảng/số dòng và phát hiện primary id thiếu AUTO_INCREMENT. Test `backenddd/tests/database_connection_test.php` đạt.
- Bản sao lưu ngoài web root: `C:\xampp\private\foodhub-backups\tidb-20261114-032718` (cấu hình MariaDB + snapshot trước đồng bộ), `tidb-schema-20261114-033741` (TiDB trước sửa schema, DDL chuẩn, cấu hình trước activation). Chứa dữ liệu/khóa, không copy vào Git/htdocs. Rollback cấu hình không tự chép dữ liệu mới từ TiDB về local.
- Kiểm tra đạt: admin email/password Firebase thật; các danh tính user/restaurant/shipper hiện có sign-in bằng custom token để kiểm tra API, `isNewUser=false`, đúng vai trò; đọc hồ sơ/quán/món/đơn/địa chỉ/payments/shipper. Cập nhật tên admin, đọc lại rồi khôi phục; TiDB SELECT FOR UPDATE/INSERT/lastInsertId/rollback thành công, không để lại bản ghi thử. Counts tại thời điểm chuyển users=5, stores=1, dishes=4, orders=6.
- Public HTTPS ngrok health, users/me admin và orders=6 bằng Firebase token thật đạt sau khi người dùng xử lý AVG. Lỗi trước đó là AVG Web/Mail Shield thay certificate connect.ngrok-agent.com thành **AVG ... Untrusted Root**. Không tắt TLS hoặc tin cậy root này. Thử overlay CA host không sửa được và không dùng làm cấu hình chính; cấu hình ngrok gốc giữ nguyên. Người dùng mở tunnel của họ (PID 23988 trong phiên); không dừng tunnel người dùng.
- Apache và MySQL local ban đầu tắt; phiên này bật nền để so sánh, dữ liệu MariaDB giữ nguyên. Sau chuyển chỉ cần Apache + Internet/ngrok, không cần MySQL local cho API. Chưa chạy toàn bộ UI/đăng nhập Google trực tiếp trên thiết bị hoặc thanh toán thật trong phiên chuyển DB. Các vấn đề PayOS bên dưới chưa tự sửa.

### Địa chỉ khách hàng và nhà hàng

- Bộ dùng chung `feature/shared/location/AddressLocationPicker.kt` đã vào hồ sơ địa chỉ, giỏ hàng, hồ sơ quán và quản lý quán.
- Gõ số nhà/đường có gợi ý Photon; chọn kết quả lấy luôn tọa độ, không bắt buộc kéo map.
- Đã sửa `lang=vi` bị dịch vụ từ chối sang `lang=default`.
- GPS reverse ưu tiên `DeviceAddressLookup` / Android Geocoder, có Photon dự phòng.
- Giữ tọa độ được chọn, chỉ tra tên gần ghim; thiếu số nhà thì nhắc bổ sung.
- Hủy yêu cầu cũ, cache giới hạn, tra sau khi dừng pan; không tự đưa zoom về mức cố định sau mỗi lần kéo.

### Shipper map

- `ShipperMapView.kt`: MapLibre + OpenFreeMap, RTDB vị trí và OSRM tuyến đường.
- Chạm trong map khóa cuộn trang; ngoài khung cuộn trang bình thường. Có guard native và khung Compose, xử lý multi-touch/thả/cancel/dispose.
- Chạm map ngừng camera tự bám GPS; nút định vị bật lại.
- Truyền trạng thái touch tới LazyColumn của cả tổng quan và chi tiết đơn.

### Thu nhập shipper

- Mẫu Stitch “Thu nhập giao hàng (Shipper)”, screen `3aeab867043b4da399712cc64071cbfa`, project `17203895360811157884`.
- Chạm icon ví/ô Thu nhập hôm nay mở `shipper_earnings`.
- `feature/shipper/earnings/`: tuần/tháng, biểu đồ cột chọn ngày, chi tiết đơn, số đơn, trung bình, ngày cao nhất, so kỳ trước.
- Tính tổng phí giao hàng của đơn `COMPLETED` đúng shipper, theo `Order.completedAt`.
- Backend lấy ngày hoàn tất từ orders/deliveries/log; đã cập nhật repo và bản XAMPP.
- Không có dữ liệu rút tiền, số dư ví, thưởng, khấu trừ hoặc payout trong báo cáo này.

### Tổng quan và cá nhân admin

- Stitch mới: “Tổng quan quản trị (Material 3 Mobile)” screen `f0b537457bad4398951c7743d38aa1cc`; “Cá nhân quản trị (Material 3 Admin)” screen `9c22edc97c034bf2b335c2ec146e24af`.
- Dashboard đã thay bố cục cũ: tuần/tháng và chuyển kỳ hoạt động thật; cột doanh thu từng ngày và đường doanh thu lũy kế kỳ này/kỳ trước.
- Doanh thu admin dùng `totalPrice` của đơn `COMPLETED`, theo `completedAt`; không phải phí giao hàng shipper hay lợi nhuận. So sánh cùng số ngày đầu hai kỳ, có xử lý tháng dài/ngắn khác nhau và không vẽ dữ liệu tương lai.
- Có KPI đơn tạo, đơn giao thành công, tỷ lệ hủy theo đơn tạo trong kỳ, giá trị đơn trung bình; tổng tài khoản/quán/shipper hiện tại, 5 đơn mới trong kỳ và hộp thoại chi tiết đơn thật.
- Hồ sơ mới cho đổi avatar Cloudinary, sửa tên/số điện thoại qua payload PATCH riêng để tránh xung đột alias `fullName/name`, `phoneNumber/phone`. Email đăng nhập chỉ đọc; bỏ chỉ số uptime giả và các mục xe/payout chưa có.
- Menu đáy: Tổng quan, Người dùng, Khuyến mãi, Cá nhân. Các lối tắt đã nối; header/hồ sơ mở được hộp thư hỗ trợ và chat qua route `admin_messages`, `admin_chat/{conversationId}`.
- 6 kiểm tra `AdminRevenueSummaryTest` đạt; các tệp thay đổi qua kiểm tra biên dịch Kotlin/Compose riêng. API hồ sơ/tài khoản/đơn/quán được gọi thật bằng admin và thành công. Chưa chạy UI mới trên điện thoại.

## 4. Kiểm tra và giới hạn xác nhận

| Phần | Kết quả |
| --- | --- |
| Địa chỉ | 7 JUnit đã đạt; có biên dịch riêng tệp liên quan |
| Shipper/thu nhập | 5 JUnit đã đạt; các tệp thay đổi qua biên dịch Kotlin/Compose riêng |
| Admin dashboard mới | 6 JUnit đã đạt; biên dịch riêng và kiểm tra API đọc bằng admin đạt |
| Completion date API | PHP lint repo/bản Apache và SQL EXPLAIN đạt |
| DB local | MariaDB 10.4.32, database food_delivery, 32 bảng |
| DB đang dùng | TiDB Cloud food_delivery_app, 32 bảng, 27 cột ID tự tăng, TLS + timezone +07:00 |
| Chuyển TiDB | Đối chiếu dữ liệu 32 bảng, bốn vai trò, hồ sơ ghi/đọc/khôi phục, INSERT/lastInsertId/rollback đạt; public ngrok + token thật đạt |
| Admin | Sign-in Firebase thật và API quyền admin đạt |
| Alwaysdata | HTTPS bốn vai trò, hồ sơ ghi/đọc/khôi phục, FCM OAuth, chặn file riêng, PayOS confirm-webhook đạt; URL Android đã đổi |
| Full build APK | Gradle trong công cụ từng bị lỗi loopback trước biên dịch; chưa xác nhận full APK mới |
| Thiết bị | Chưa kiểm chứng độ mượt map và toàn bộ giao diện thu nhập/admin mới trên điện thoại |
| Photon | Gợi ý đã trả được tên tiếng Việt; reverse public server cũng từng timeout, đã thêm lựa chọn Android Geocoder |

## 5. Những phần cần biết trước khi test/mở rộng

Các quan sát dưới đây từ code hiện tại, chưa được tự động sửa trong phiên viết tài liệu.

1. **PayOS rowCount đã sửa trên source/hosting.** UPDATE payment lấy rowCount từ PDOStatement; bản XAMPP cũ chưa đồng bộ có thể vẫn còn lỗi cũ. Alwaysdata qua kiểm tra HMAC sai (401) và PayOS confirm-webhook hợp lệ; chưa thử giao dịch tiền thật hoặc toàn bộ nhánh cập nhật paid/webhook lặp trong phiên triển khai, không coi là PayOS end-to-end.
2. **AdminCustomerViewModel tạo tài khoản bằng Firebase client auth chính.** `createUserWithEmailAndPassword` có thể chuyển phiên admin sang tài khoản mới. Cần luồng server/Admin SDK hoặc FirebaseAuth phụ khi hoàn thiện chức năng này. Tài khoản admin vừa xử lý không đi qua luồng đó.
3. **Admin còn một số phần mẫu ngoài dashboard/profile mới.** Tổng quan thật dùng `AdminAnalyticsScreen`, không phải class `AdminOverviewScreen` rỗng. `AdminPaymentScreen` là khung; màn khiếu nại có dữ liệu/nút mẫu, mục đơn hàng đang comment khỏi bottom navigation. Các component analytics/profile cũ còn trong cây nguồn không có nghĩa chúng vẫn là giao diện đang dùng.
4. **Khóa tài khoản chưa được chặn toàn API.** `account()` hiện lọc `deleted_at`, chưa bắt buộc `status=active` ở mọi route. Không coi thao tác đổi suspended là đã vô hiệu hóa mọi token/API.
5. **Trạng thái chưa là state machine đầy đủ.** Có quyền/sở hữu và tập trạng thái, chưa chặn đủ chuyển ngược/nhảy bước. PATCH completed lặp có thể tăng `completed_trips` lại; biểu đồ đếm đơn, không dựa hoàn toàn vào counter.
6. **Giỏ server/tùy chọn món chưa nối đủ.** Có bảng carts/options, nhưng giỏ hiện ở state CartViewModel và chưa có CRUD giỏ trong router.
7. **Phí ship client/server cần đồng bộ khi sửa.** Server chốt bằng `config['delivery_fee']`, không dùng trực tiếp lựa chọn phí UI.
8. **Lượt voucher tăng lúc tạo đơn.** Chưa thấy xử lý trả lượt khi hủy đơn chờ thanh toán; cần xác định chính sách nếu mở rộng.
9. **Phân biệt doanh thu admin và thu nhập shipper.** Dashboard admin mới đã chuyển sang ngày hoàn tất; admin tổng hợp `totalPrice`, shipper tổng hợp `shippingFee`. Các card analytics cũ chưa dùng trong dashboard mới không phải nguồn dữ liệu hiện hành.
10. **Rules RTDB/secrets nằm ngoài repo.** Không suy ra rules đang triển khai từ code client.

## 6. Bản đồ mã nguồn

| Việc cần sửa | Đọc đầu tiên |
| --- | --- |
| Login/role | AuthViewModel, MainActivity, FoodHubClient, verifyToken/account/externalUser trong PHP |
| Món/quán không lưu | RestaurantStoreRepository, MenuRepository, ViewModel nhà hàng, nhánh stores/dishes |
| Địa chỉ/GPS | AddressLocationPicker, AddressSearch, DeviceAddressLookup, CustomerAddressForm, form quán |
| Map shipper rung/scroll | ShipperMapView, ShipperDashboardScreen, HeatMapBanner, ActiveDeliveryCard, MapRouteSection, ShipperOrderDetailScreen |
| Thu nhập | EarningsSummary, ShipperEarningsScreen, ShipperViewModel, Order.completedAt, GET orders |
| PayOS | PaymentRepository, PaymentViewModel/Screen, MainActivity deep link, payments/create-link, payos/webhook |
| Chat/FCM | ChatRepository, PresenceManager, FirebasePushService, conversations/messages/device-tokens/notifyUser |
| Schema | schema.sql, migration, SHOW CREATE TABLE của DB đang chạy |

## 7. Cập nhật tài liệu cho phiên sau

Sau thay đổi đáng kể, cập nhật ngày, chức năng/file/route liên quan, dữ liệu đã đổi và kiểm tra thực sự đã chạy. Nếu tài liệu khác code, kiểm tra implementation và bản Apache rồi sửa mô tả; không ép code khớp một ghi chú cũ bằng cách xóa dữ liệu hoặc bỏ xác thực.

## 8. Refactor Android tiếp tục (26/11/2026)

- Các commit refactor đã có: `08648a4` khảo sát/tài liệu; `3c725b8` network; `76a04bd` domain search history; `70cc676` DTO/error mapping; `ffd1ecc` Hilt/search history; `41f2974` auth presentation; `c614125` customer search; `e7d3a37` customer home.
- Cart vừa được chuyển vào `feature/customer/cart/presentation/` cùng các import consumer. Build `assembleDebug` và unit test `testAlwaysdataDebugUnitTest`, `testLocalDebugUnitTest` đã đạt. Chưa thử app trên thiết bị.
- Cart đã thêm `CartUiState`/`StateFlow`; Cart, Home, chi tiết món và chi tiết quán thu thập lifecycle-aware. `CartViewModel` vẫn được chia sẻ từ `MainRouteContainerUser`. Build `assembleDebug` và hai flavor unit test tiếp tục đạt. API/Firebase vẫn gọi trực tiếp; chưa tách repository/use case hoặc event.
- Bước tiếp theo: chọn lát customer còn lại và tiếp tục chuyển presentation/data theo từng phần nhỏ; giữ semantics và scope giỏ hàng. Không bắt đầu feature khác nếu chưa kiểm tra consumer dùng chung.
- Customer Order vừa chuyển `OrderScreen`, `OrderDetailScreen`, `OrderViewModel` sang `feature/customer/order/presentation/`; screen theo dõi đơn còn ở package cũ và tham chiếu ViewModel mới. Giữ polling/API/logic; build cùng hai flavor unit test đạt. Chưa chuyển data layer hay thống nhất OrderUiState.
- Git index có các thay đổi không liên quan đã được stage trước đó (đặc biệt rename `backenddd/` thành `backenddd/`, cùng `.gitignore`, `.idea/vcs.xml`, `docs/DATABASE.md`). Không reset/stage/commit chúng. Chỉ commit file refactor Android và tài liệu được sửa có chủ đích bằng pathspec cụ thể/`git commit --only`; không push GitHub nếu chưa được yêu cầu.

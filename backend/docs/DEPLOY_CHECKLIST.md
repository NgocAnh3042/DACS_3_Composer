# Checklist Triển Khai Spring Boot Backend lên Render

> **Cảnh báo quan trọng:** Web Laravel (`https://foodhub-web-cyyb.onrender.com`) đang chạy LIVE và dùng chung database **TiDB Cloud** với backend này. Thực hiện đúng thứ tự bên dưới để tránh gián đoạn hệ thống đang chạy.

---

## 1. Chuẩn bị & Kiểm tra Schema TiDB Cloud (TRƯỚC KHI PUSH)

1. **Sao lưu (Backup) TiDB Cloud:**
   - Vào TiDB Cloud Console → chọn Cluster → tạo **Manual Backup / Snapshot** trước khi triển khai bản mới.
2. **Chạy script kiểm tra chỉ đọc:**
   - Mở TiDB SQL Editor (hoặc MySQL client kết nối TiDB Cloud) và chạy toàn bộ nội dung file `backend/db/verify-schema.sql`.
   - Kiểm tra kết quả:
     - Truy vấn kiểm tra bảng thiếu (`missing_table`): phải trả **0 dòng**.
     - Truy vấn kiểm tra cột thiếu (`missing_column`): phải trả **0 dòng**.
     - Truy vấn kiểm tra tên bảng chữ hoa (`table_name <> LOWER(table_name)`): phải trả **0 dòng**.
   - Nếu thiếu bảng/cột nào do môi trường chưa chạy đủ migration PHP cũ, đối chiếu với `backenddd/database/migrations/*.sql` để bổ sung thủ công (chỉ dùng `CREATE TABLE IF NOT EXISTS` / `ALTER TABLE ... ADD COLUMN`).

---

## 2. Cấu hình Biến Môi Trường trên Render Dashboard

Vào Render → Service `foodhub-spring-api` → **Environment**:

### Biến bắt buộc / đã có
- `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `DB_CA_CERT` (`certs/isrgrootx1.pem`)
- `FIREBASE_PROJECT_ID` (`dacs3-anchin-go`), `FIREBASE_SERVICE_ACCOUNT_FILE` (`/etc/secrets/firebase-service-account.json`)
- `PAYOS_CLIENT_ID`, `PAYOS_API_KEY`, `PAYOS_CHECKSUM_KEY`
- `PAYOS_RETURN_URL`, `PAYOS_CANCEL_URL`, `PAYOS_WEB_RETURN_URL`, `PAYOS_WEB_CANCEL_URL`
- `DELIVERY_FEE` (`15000`), `FLYWAY_ENABLED` (`false`)

### Biến mới cần thêm cho Giai đoạn 1–4
| Biến | Bắt buộc? | Ghi chú |
|---|---|---|
| `OTP_SECRET` | Có (nếu test OTP giao hàng) | Tự sinh chuỗi hex ngẫu nhiên 64 ký tự. Không dùng chuỗi ngắn/mặc định yếu. |
| `AI_PROVIDER` | Tùy chọn (`groq`) | `groq` hoặc `gemini` |
| `GROQ_API_KEY` | Có (nếu dùng AI tư vấn/Vision) | Lấy từ Groq Console. Thiếu key thì app vẫn chạy, endpoint AI trả `503 provider_unconfigured`. |
| `GROQ_MODEL` | Tùy chọn | Kiểm tra tên model hiện hành tại `https://console.groq.com/docs/models`. |
| `AI_VISION_MODEL` | Tùy chọn | Kiểm tra tên model Vision hiện hành tại `https://console.groq.com/docs/models`. Nếu sai model, API tự fallback sang gợi ý text (không lỗi 500). |
| `GEMINI_API_KEY` | Tùy chọn | Chỉ cần nếu dùng Gemini làm chính hoặc dự phòng. |
| `GEMINI_MODEL` | Tùy chọn (`gemini-2.5-flash`) | Model Gemini. |
| `AI_TIMEOUT_MS` | Tùy chọn (`8000`) | Khuyến nghị `8000`–`15000` ms. |

---

## 3. Đẩy code (Push) & Theo dõi Deploy trên Render

1. Kiểm tra lại git local sạch sẽ:
   ```bash
   git status
   git log -n 10 --oneline
   ```
2. Push lên nhánh `main` (chỉ chạy khi bạn đã kiểm tra xong):
   ```bash
   git push origin main
   ```
3. Mở **Render Dashboard → `foodhub-spring-api` → Logs**:
   - Đợi Docker build (`./gradlew bootJar -x test --no-daemon`) hoàn tất.
   - Theo dõi log khởi động Spring Boot:
     - Thấy `FoodHubTiDBPool - Start completed.`
     - Thấy `Started BackendApplication in ... seconds`
     - Kiểm tra xem có dòng cảnh báo `OTP_SECRET is not configured` không (nếu đã thêm `OTP_SECRET` thì sẽ không còn cảnh báo này).
   - **Lưu ý Render Free Cold Start:** Gói Free tự ngủ sau ~15 phút không có traffic; lần gọi đầu tiên sau khi ngủ mất **30–60 giây** để container khởi động lại.

---

## 4. Smoke Test nhanh sau khi Deploy (curl / Postman)

Thay `<FIREBASE_ID_TOKEN>` bằng ID token lấy từ app hoặc Web khi cần test endpoint đăng nhập:

```bash
# 1. Health check & kết nối TiDB (kỳ vọng: 200 OK)
curl.exe -i https://foodhub-spring-api.onrender.com/api

# 2. Actuator health cho Render (kỳ vọng: 200 {"status":"UP"})
curl.exe -i https://foodhub-spring-api.onrender.com/actuator/health

# 3. Public catalog không cần token (kỳ vọng: 200 OK)
curl.exe -i https://foodhub-spring-api.onrender.com/api/stores

# 4. Endpoint yêu cầu xác thực nhưng không gửi token (kỳ vọng: 401)
curl.exe -i https://foodhub-spring-api.onrender.com/api/users/me

# 5. Endpoint xác thực với Firebase token thật (kỳ vọng: 200 OK, trả hồ sơ user)
curl.exe -i -H "Authorization: Bearer <FIREBASE_ID_TOKEN>" https://foodhub-spring-api.onrender.com/api/users/me
```

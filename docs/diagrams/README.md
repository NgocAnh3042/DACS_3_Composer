# Bộ biểu đồ thiết kế hệ thống FoodHub (Draw.io)

Tổng cộng **48 biểu đồ** được tổ chức thành **6 tệp `.drawio` đa trang** (mỗi tệp tương ứng một nhóm biểu đồ, mở trực tiếp bằng **Draw.io Desktop**). Dữ liệu bảng, lớp, API và kiến trúc bám sát mã nguồn thực tế của FoodHub (Android Kotlin/Compose, Backend PHP trên Alwaysdata, TiDB Cloud `food_delivery_app`, Firebase Auth/FCM/RTDB, Cloudinary, PayOS, MapLibre/OpenFreeMap/OSRM/Photon, Groq/Gemini AI).

## Danh mục 6 tệp `.drawio`

| STT | Tệp Draw.io | Số trang | Danh sách mã biểu đồ |
| --- | --- | --- | --- |
| 1 | [01-use-case.drawio](01-use-case.drawio) | 5 | `UC-00` (Tổng quát hệ thống), `UC-01`, `UC-02`, `UC-03`, `UC-04` |
| 2 | [02-activity.drawio](02-activity.drawio) | 11 | `ACT-01` → `ACT-11` |
| 3 | [03-sequence.drawio](03-sequence.drawio) | 11 | `SEQ-01` → `SEQ-11` |
| 4 | [04-class.drawio](04-class.drawio) | 5 | `CLS-01` → `CLS-05` |
| 5 | [05-erd.drawio](05-erd.drawio) | 10 | `ERD-01` → `ERD-10` |
| 6 | [06-architecture.drawio](06-architecture.drawio) | 6 | `ARC-01` → `ARC-06` |

## Cách mở và xuất ảnh hàng loạt bằng Draw.io Desktop

- **Mở chỉnh sửa trực tiếp**: Nhấp đúp từng tệp `.drawio` bằng **Draw.io Desktop** (`C:\Program Files\draw.io\draw.io.exe`), chuyển giữa các biểu đồ bằng thanh **Tab ở cạnh dưới**.
- **Xuất PNG/PDF độ nét cao**: Trong Draw.io Desktop chọn `File -> Export as -> PNG / PDF`, hoặc chạy CLI `draw.io.exe -x -f png -p <index> -s 2 -o <out.png> <file.drawio>`.
- Thư mục `png/` chứa các ảnh mẫu đã kết xuất kiểm chứng trực tiếp bằng Draw.io Desktop CLI (`UC-00.png`, `ACT-01.png`, `SEQ-01.png`, `CLS-01.png`, `ERD-02.png`, `ARC-01.png`).

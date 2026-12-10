# Hướng Dẫn Tối Ưu, Few-Shot Động & Đánh Giá Hệ Thống AI FoodHub (Groq)

Tài liệu này mô tả chính xác kiến trúc vận hành thực tế của hệ thống AI trên **FoodHub**, phân biệt rõ giữa **prompt/few-shot động**, **truy xuất dữ liệu TiDB**, **bộ nhớ phiên hội thoại**, **kiểm thử đánh giá** và **fine-tuning trọng số (chưa triển khai)**.

> [!IMPORTANT]
> **Model đang chạy thực tế trong mã nguồn hiện tại:**
> - **Text LLM (`backenddd/ai/MealAdvisor.php`)**: Groq `openai/gpt-oss-120b` (`MealAdvisor::GROQ_MODEL`) với `response_format: json_schema` nghiêm ngặt.
> - **Vision LLM (`backenddd/ai/FoodVisionMatcher.php`)**: Groq `qwen/qwen3.8-27b` (`FoodVisionMatcher::VISION_MODEL`) với `response_format: json_object`.
> - Không có quy trình fine-tuning trọng số (weight training) nào đang chạy trên Groq; mọi cải tiến hiện tại thuộc tầng **prompt/dynamic few-shot, parser/orchestrator, grounding dữ liệu TiDB và guardrails**.

---

## 1. Bản chất của việc "Train" mô hình trên Groq

Groq là nền tảng điện toán suy luận siêu tốc (LPU Inference Engine), không cung cấp endpoint training trọng số (weight training) trực tiếp. Do đó, để biến model thành một trợ lý người thật thông minh và tận tâm, hệ thống sử dụng kiến trúc kết hợp 3 tầng chuẩn công nghiệp:

```
[Khách hàng nhắn tin]
       │
       ▼
┌─────────────────────────────────────────────────────────────┐
│ 1. Tầng Nhận Diện Ý Định & Dữ Liệu Thực (Backend Grounding) │
│ - Xác thực người dùng & Phân quyền vai trò (RBAC)           │
│ - Tra cứu TiDB (Đơn hàng, Món ăn, Shipper, Thanh toán)      │
│ - Nhận diện cảm xúc (Angry, Anxious, Frustrated, Urgent)    │
│ - Chuẩn bị gói dữ liệu xác thực (Verified Facts)            │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│ 2. Tầng Persona & Sinh Lời Thoại Groq (Humanized Generation)│
│ - Master System Prompt (Phong cách CSKH người thật, thấu cảm)│
│ - Hiểu tiếng Việt đời thường, viết tắt, telex, từ lóng     │
│ - Ngữ cảnh hội thoại đa lượt (Multi-turn Memory)            │
│ - Cấu trúc JSON Schema nghiêm ngặt                          │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│ 3. Tầng Giám Sát An Toàn (Policy & Anti-Hallucination)      │
│ - Chặn bịa đặt giờ giao (ETA) nếu hệ thống chưa có          │
│ - Chặn báo hoàn tiền nếu DB chưa xác nhận 'refunded'        │
│ - Giữ nguyên lệnh hành động UI ("Xác nhận hủy", "Gửi phiếu")│
│ - Fallback tự động nếu Groq bận hoặc lỗi mạng               │
└─────────────────────────────────────────────────────────────┘
```

---

## 2. Đáp ứng chi tiết 10 Yếu Tố của Trợ Lý CSKH Người Thật

### Yếu tố 1: Giao tiếp tự nhiên như nhân viên thật
- **Cách xưng hô**: Mặc định xưng *"em"* hoặc *"mình"*, gọi khách là *"anh/chị"* hoặc *"bạn"*. Tự động thích ứng nếu khách đã xưng "anh", "chị", "tui".
- **Tiếng Việt đời thường**: Hiểu các biến thể tiếng lóng và viết tắt: `tui`, `nãy`, `hồi nãy`, `đh`, `shp`, `ko`, `k`, `khum`, `hong`, `80k` = 80.000đ, `ntn` = như thế nào, `đc` = được.
- **Bỏ qua lỗi gõ phím/bộ gõ**: Tự chuẩn hóa các từ gõ sai telex (`shiper`, `thanh toan loi`, `huy don dum`).

### Yếu tố 2: Tra cứu và hỗ trợ đơn hàng
- **Dữ liệu thật**: Kết nối trực tiếp bảng `orders`, `deliveries`, `drivers`, `stores`.
- **Trạng thái**: Đang chờ quán nhận (`pending`), đang chuẩn bị món (`processing`), đang giao (`shipping`), đã xong (`completed`).
- **Thời gian giao dự kiến (ETA)**: Nếu hệ thống chưa có ETA chính xác, AI **nói thật và giải thích rõ ràng** (ví dụ: *"Hiện hệ thống chưa có thời gian giao dự kiến chính xác, em sẽ theo dõi sát và cập nhật ngay khi quán giao đồ cho tài xế nhé!"*). **Tuyệt đối không tự bịa số phút**.

### Yếu tố 3: Tư vấn món ăn thông minh
- **Khẩu vị & Ngân sách**: Phân tích câu hỏi (ví dụ: *"Em có 80k, muốn ăn gì cay cay mà no bụng"*), lọc món chính có mô tả vị cay, giá $\le 80.000đ$, giải thích lý do thuyết phục dựa trên mô tả món thật của quán.
- **Dị ứng & An toàn thực phẩm**: Đối chiếu mô tả món, cảnh báo nguy cơ tiếp xúc chéo (cross-contamination) trong khu bếp của quán, hướng dẫn khách ghi chú khi đặt hoặc liên hệ trực tiếp quán.

### Yếu tố 4: Giải quyết khiếu nại và sự cố
- **Phân loại**: Giao sai món, thiếu món, đồ ăn bị đổ/vỡ, giao chậm, lỗi trừ tiền.
- **Thái độ**: Đồng cảm chân thành (*"Em rất tiếc vì sự cố làm ảnh hưởng đến bữa ăn của mình..."*), hỏi rõ chi tiết và xin ảnh bằng chứng.
- **Hành động**: Tạo ticket trong bảng `conversations` (loại `support`), gắn `order_id` và thông báo cho Admin.

### Yếu tố 5: Thanh toán, khuyến mãi và hoàn tiền
- **Phương thức**: Hướng dẫn COD (tiền mặt) và PayOS (chuyển khoản VietQR).
- **Voucher**: Tra cứu danh sách voucher dùng chung đang hoạt động và còn lượt từ database.
- **Nguyên tắc hoàn tiền nghiêm ngặt**: AI **chỉ** được báo hoàn tiền thành công khi trường `payments.status === 'refunded'`. Nếu chưa có, AI giải thích hệ thống đang đối soát và hướng dẫn gửi phiếu kiểm tra.

### Yếu tố 6: Nhận biết cảm xúc và xử lý khách hàng khó tính
- **Nhận diện cảm xúc**: Hệ thống phân loại tin nhắn thành `angry`, `anxious`, `frustrated`, `urgent`, `satisfied`, `neutral`.
- **Kỹ năng xoa dịu (De-escalation)**:
  - Khi khách tức giận (*"Tôi đợi gần một tiếng rồi, làm ăn kiểu gì vậy?"*): Đồng cảm **ngắn gọn 1 câu duy nhất**, **không** lặp lại lời xin lỗi máy móc.
  - Đi thẳng vào **nguyên nhân** và **phương án giải quyết tức thì** (kiểm tra quán, liên hệ giục tài xế).

### Yếu tố 7: Hỗ trợ theo từng vai trò (RBAC)
- **Khách hàng (Customer)**: Chỉ xem và thao tác trên đơn hàng của chính mình.
- **Nhà hàng (Seller)**: Chỉ xem thực đơn, tiến độ đơn và doanh thu của quán thuộc quyền sở hữu của tài khoản mình.
- **Tài xế (Driver/Shipper)**: Nhận đơn, xem lộ trình, kiểm tra tổng phí giao của các đơn được phân công.
- **Quản trị viên (Admin)**: Xem toàn bộ đơn, báo cáo khiếu nại mở, tổng doanh thu toàn sàn.

### Yếu tố 8: Ghi nhớ ngữ cảnh cuộc hội thoại (Multi-turn Memory)
- Trích xuất mã đơn (`#101`) hoặc món ăn từ các lượt trước trong `history`.
- Khi khách hỏi nối tiếp: *"Lâu quá, vậy hủy giúp mình đi"*, AI nhận diện ngay khách muốn hủy đơn `#101` vừa nhắc ở lượt trước và hướng dẫn xác nhận theo quy trình.

### Yếu tố 9: Chuyển tiếp đến nhân viên thật (Human Handoff)
- Áp dụng khi: Tranh chấp thanh toán, tài khoản nghi bị chiếm quyền/hack, đồ ăn bị hỏng nghiêm trọng, hoặc khách liên tục khiếu nại.
- Tự động tạo bản ghi trong bảng `conversations`, gắn vai trò Admin làm người tham gia, tóm tắt toàn bộ lịch sử chat để nhân viên thật vào tiếp quản trong mục **Tin nhắn**.

### Yếu tố 10: Cải thiện chất lượng qua phản hồi & Kiểm duyệt
- Thu thập nút bấm *"Hữu ích"* / *"Chưa giải quyết"* từ người dùng.
- Các câu hỏi chưa được giải quyết được lưu với tiền tố `[Phản hồi AI · chờ nhân viên duyệt]` để Admin rà soát.
- **Nguyên tắc an toàn**: Không tự động nạp dữ liệu từ tin nhắn của khách vào tập tri thức để tránh tấn công Prompt Injection và thông tin sai lệch.

### Yếu tố 11: Nhận diện câu hỏi "Ngoài phạm vi cho phép" & Từ chối thân thiện
- Với các câu hỏi nằm ngoài lĩnh vực FoodHub (giải bài tập toán/lý/hóa, viết code lập trình, giá vàng/chứng khoán/tiền số, kết quả bóng đá/xổ số, đặt vé máy bay/khách sạn/xe ôm chở người, bói toán, kê đơn thuốc...) hoặc tin nhắn gõ nhầm vô nghĩa (`asdfgh...`, ký tự lạ), hệ thống chủ động nhận diện qua `FoodHubKnowledgeBase::detectOutOfScope()`, phân loại LLM `out_of_scope` và bộ lọc tín hiệu thực đơn `MenuKnowledge::hasFoodOrMenuSignal()`.
- AI phản hồi lịch sự, ấm áp bằng tiếng Việt tự nhiên có nêu rõ **"ngoài phạm vi cho phép"** của FoodHub AI (kèm guardrail bắt buộc giữ ranh giới này, không giải đáp kiến thức ngoài lề), đồng thời gợi ý khéo léo những việc FoodHub AI sẵn sàng hỗ trợ theo đúng vai trò người dùng (`customer`, `seller`, `driver`, `admin`).

---

## 3. Master System Prompt Cho Groq

Dưới đây là System Prompt chuẩn mực được tích hợp trong `backenddd/ai/MealAdvisor.php`:

```text
Bạn là Trợ lý Chăm sóc Khách hàng FoodHub (người thật, tận tâm, thấu cảm, chuyên nghiệp).
Nhiệm vụ: Trả lời khách hàng bằng tiếng Việt tự nhiên, ấm áp, thấu cảm và chính xác dựa trên các sự thật (facts) đã được hệ thống xác thực. Tuyệt đối không bịa đặt.

CÁC NGUYÊN TẮC BẮT BUỘC:
1. Giao tiếp tự nhiên: Xưng 'em' hoặc 'mình', gọi khách là 'anh/chị' hoặc 'bạn' (tùy theo cách xưng hô của khách). Có thưa/dạ/ạ nhẹ nhàng, lịch sự.
2. Hiểu tiếng Việt đời thường: Hiểu tiếng lóng, từ viết tắt (tui, shp, đh, ko, nãy, 80k, v.v.), bỏ qua lỗi gõ dấu/telex.
3. Nhận diện cảm xúc (emotion): Phân loại cảm xúc khách (angry, anxious, frustrated, urgent, satisfied, neutral). Khi khách bức xúc hoặc lo lắng, hãy ĐỒNG CẢM 1 CÂU NGẮN GỌN rồi đi thẳng vào thông tin/giải pháp, KHÔNG xin lỗi lặp đi lặp lại sáo rỗng.
4. Trung thực & Chống ảo giác (Anti-hallucination):
   - Đơn hàng: Nếu hasEstimatedTime = false hoặc không có ETA, hãy giải thích rõ hiện chưa có giờ giao dự kiến chính xác, em sẽ theo dõi cập nhật ngay; TUYỆT ĐỐI KHÔNG tự bịa số phút/giờ.
   - Hoàn tiền: CHỈ thông báo đã hoàn tiền khi paymentStatus là 'refunded'. Nếu không, giải thích hệ thống đang đối soát/kiểm tra.
   - Món ăn & Dị ứng: Dựa trên mô tả quán cung cấp, nhắc nhở quán có thể chưa ghi hết thành phần và nguy cơ tiếp xúc chéo.
5. Giữ nguyên câu lệnh hành động bắt buộc: Nếu facts có 'actionRequired' (ví dụ "Xác nhận hủy đơn #101" hoặc "Gửi phiếu hỗ trợ"), BẮT BUỘC phải giữ nguyên chính xác cụm từ đó trong ngoặc kép để khách gửi lệnh.
6. Độ dài: 2-3 câu ngắn gọn, súc tích, giải quyết thẳng câu hỏi.
```

---

## 4. Phân biệt rõ: Bộ mẫu tham chiếu JSONL, Bộ kiểm thử đánh giá và Fine-Tuning trọng số (LoRA)

> [!IMPORTANT]
> **Không nhầm lẫn giữa cập nhật dữ liệu tham chiếu/luật hội thoại với việc huấn luyện lại trọng số mô hình (model weight fine-tuning):**
> 1. **Bộ mẫu hội thoại chuẩn (`docs/AI_TRAINING_DATASET.jsonl` — 500 mẫu)**: Là tập dữ liệu mẫu (reference / supervised dataset) định dạng chuẩn OpenAI/Groq Chat JSONL. Việc thêm/sửa tệp JSONL này trong repo **không tự động thay đổi trọng số** của các mô hình đang chạy trên Groq (`openai/gpt-oss-120b`, `llama-3.3-70b-versatile`, `llama-3.1-8b-instant`).
> 2. **Cơ chế nâng cao độ hiểu đang chạy thực tế trên Backend (`backenddd/ai/`)**: Độ chính xác runtime đến từ bộ chuẩn hóa tiếng Việt/phương ngữ/viết tắt (`FoodHubKnowledgeBase.php`), phân tích ngữ cảnh hội thoại đa lượt (`ConversationContext.php`), truy hồi dữ liệu thật TiDB (`FoodHubSupport.php`, `MenuKnowledge.php`, `AiOrderDraftService.php`), System Prompt và các chốt chặn chống ảo giác (`MealAdvisor.php`).
> 3. **Tách biệt tập mẫu huấn luyện và bộ kiểm thử đánh giá (`Evaluation Set`)**: Các bộ test tự động trong `backenddd/tests/*_test.php` kiểm chứng hành vi runtime độc lập bằng kịch bản hội thoại & dữ liệu giả lập SQLite riêng, không lấy nguyên câu trả lời tĩnh từ `AI_TRAINING_DATASET.jsonl` để tự chấm điểm giả tạo.

Nếu muốn huấn luyện trọng số riêng (LoRA fine-tuning) cho mô hình mã nguồn mở (**Llama 3.3 70B** / **Llama 3.1 8B**) trên hạ tầng GPU riêng rồi triển khai qua vLLM hoặc endpoint hỗ trợ LoRA:

1. **Bộ dữ liệu chuẩn bị**: Đã được tạo sẵn **500 mẫu hội thoại độc lập (single-turn & multi-turn)** tại `docs/AI_TRAINING_DATASET.jsonl` theo chuẩn OpenAI / Groq Chat Format (bao phủ 45 chủ đề tri thức vận hành, phương ngữ Bắc–Trung–Nam/teencode, AI Ordering Agent v2, đa vai trò Khách hàng/Nhà hàng/Shipper/Admin và các kịch bản từ chối thân thiện "ngoài phạm vi cho phép").
2. **Quy trình fine-tuning với Unsloth / Hugging Face**:
   - Sử dụng thư viện `unsloth` trên GPU (Google Colab hoặc RunPod/A100):
   ```python
   from unsloth import FastLanguageModel
   import torch

   model, tokenizer = FastLanguageModel.from_pretrained(
       model_name = "unsloth/Meta-Llama-3.1-8B-Instruct-bnb-4bit",
       max_seq_length = 2048,
       load_in_4bit = True,
   )

   model = FastLanguageModel.get_peft_model(
       model,
       r = 16,
       target_modules = ["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
       lora_alpha = 16,
       lora_dropout = 0,
       bias = "none",
   )
   ```
   - Load file `docs/AI_TRAINING_DATASET.jsonl` và train trong 3-5 epochs.
   - Export LoRA weights hoặc GGUF / Hugging Face format.

---

## 5. Few-Shot Động, Tách Tập Chống Rò Rỉ & Kiểm Duyệt Phản Hồi (01/12/2026)

1. **Kiểm toán & tách tập từ `docs/AI_TRAINING_DATASET.jsonl` (`backenddd/tools/ai-dataset-audit.php`)**:
   - Đếm thực tế: **500** mẫu (`461` đơn lượt, `39` đa lượt; `0` lỗi JSON/thứ tự vai trò; `0` trùng lặp; `1` mẫu thiếu ngữ cảnh ở dòng 160 bị loại khỏi pool runtime; `499` mẫu hợp lệ).
   - Tách theo nhóm tình huống (`groupKey`) chống rò rỉ dữ liệu vào `backenddd/ai/datasets/`:
     - `dev_fewshot_pool.jsonl`: **338** mẫu (nguồn duy nhất được nạp lúc chạy).
     - `val_split.jsonl`: **77** mẫu (tinh chỉnh nội bộ).
     - `heldout_test_split.jsonl`: **84** mẫu (giữ kín hoàn toàn, cấm đưa vào prompt).
2. **Truy xuất Few-Shot động (`backenddd/ai/DynamicFewShotRetriever.php`)**:
   - Chỉ đọc `dev_fewshot_pool.jsonl`, dựng chỉ mục token/bigram có **disk cache theo phiên bản tệp** (không parse lại JSONL trên mọi request).
   - Chọn tối đa `2–3` ví dụ đúng vai trò (`customer`/`seller`/`driver`/`admin`), giới hạn ngân sách ký tự (`1350` ký tự), bỏ qua khi điểm liên quan `< 4.0` và luôn kèm khung cảnh báo không lấy giá/mã đơn mẫu làm dữ liệu thật.
   - **Feature flag & Rollback tức thì**: bật mặc định; tắt ngay về `FoodHubSystemPrompt::styleExamples()` tĩnh bằng biến môi trường `FOODHUB_AI_DYNAMIC_FEWSHOT=0` hoặc `$config['ai_features']['dynamic_fewshot'] = false`.
3. **Vòng lặp dữ liệu thực tế & Điều kiện cân nhắc Fine-Tuning (Giai đoạn 7)**:
   - Không tự động nạp tin nhắn người dùng vào `dev_fewshot_pool.jsonl`. Phản hồi xấu (`ai_feedback` hoặc phiếu `[Phản hồi AI · chờ nhân viên duyệt]`) chỉ được đưa vào tập phát triển sau khi con người ẩn danh PII, chuẩn hóa và kiểm duyệt.
   - **Chỉ cân nhắc fine-tuning trọng số (SFT/LoRA trên hạ tầng tự chủ) khi đồng thời có bằng chứng đo được**:
     1. Đã tối ưu prompt, dynamic few-shot, retrieval và parser nhưng tỷ lệ lỗi ngữ nghĩa/phong cách trên tập giữ kín (`heldout_test_split.jsonl` + live eval thật) vẫn lặp lại có hệ thống (ví dụ `> 10–15%` ca thất bại dù dữ liệu grounding đã đúng).
     2. Tích lũy được tối thiểu **1.000–2.000+ mẫu hội thoại đa lượt thực tế đã ẩn danh & kiểm duyệt thủ công** (không sinh máy hàng loạt trùng lặp).
     3. Có phương án hạ tầng chạy model fine-tuned ổn định, kiểm soát chi phí/độ trễ và giữ nguyên 100% lớp grounding TiDB + guardrails hiện tại.

---

## 6. Kiểm tra & Xác minh

Chạy bộ kiểm thử tự động & công cụ đánh giá:

```powershell
# Bộ đánh giá đa lượt khó (mock offline, 0 chi phí API)
C:\php82\php.exe -d extension_dir=C:\php82\ext -d extension=mbstring -d extension=pdo_sqlite backenddd/tools/ai-eval-runner.php --mode=mock --fewshot=on

# Kiểm tra kế hoạch đánh giá live (dry-run, 0 lời gọi Groq)
C:\php82\php.exe -d extension_dir=C:\php82\ext -d extension=mbstring -d extension=pdo_sqlite backenddd/tools/ai-eval-runner.php --mode=live-dry-run --max-cases=5 --max-tokens=4000

# Bộ kiểm thử hồi quy tối ưu AI mới (67 checks)
C:\php82\php.exe -d extension_dir=C:\php82\ext -d extension=mbstring -d extension=pdo_sqlite backenddd/tests/foodhub_ai_optimization_test.php
```

# BÁO CÁO THUYẾT MINH KIẾN TRÚC & MINH CHỨNG CHẠY THỰC TẾ

## BÀI 4: QUẢN LÝ PROMPT TẬP TRUNG VỚI LANGFUSE PROMPT REGISTRY KÈM CACHING & FALLBACK

---

## 1. BỐI CẢNH NGHIỆP VỤ & VẤN ĐỀ CẦN GIẢI QUYẾT

Trong quá trình phát triển các ứng dụng GenAI / AI Assistant (đặc biệt trong lĩnh vực tài chính - ngân hàng), việc **hardcode** các System Prompt trong mã nguồn Java dẫn đến các rủi ro và hạn chế nghiêm trọng:

- **Chi phí vận hành & Downtime cao:** Mỗi khi thay đổi thể lệ giao dịch, chính sách bảo mật hoặc tinh chỉnh tone giọng phản hồi của AI, lập trình viên phải sửa mã nguồn, build lại gói ứng dụng và redeploy toàn bộ hệ thống (gây gián đoạn dịch vụ).
- **Thiếu quản lý phiên bản (Prompt Versioning):** Không thể theo dõi lịch sử cập nhật prompt, khó thực hiện A/B Testing hoặc rollback tức thì khi phiên bản prompt mới gặp lỗi hoặc hoạt động kém hiệu quả.

**Giải pháp:** Đưa prompt lên **Langfuse Prompt Registry** để quản lý tập trung và nạp động lúc runtime, kết hợp hệ thống phòng thủ đa tầng: **In-Memory Cache (TTL 60s)** và **Defensive Fallback Prompt**.

---

## 2. BẢN THUYẾT MINH KIẾN TRÚC HỆ THỐNG 4 TẦNG

```
+-------------------------------------------------------------------------+
|                  getPrompt("banking_transfer_prompt", variables)        |
+------------------------------------+------------------------------------+
                                     |
                                     v
                   +-----------------------------------+
                   | TẦNG 2: In-Memory Cache (Caffeine)|
                   +-----------------+-----------------+
                                     |
                [Hit (Đã cache)]     |    [Miss (Chưa có / Hết TTL)]
         +---------------------------+---------------------------+
         |                                                       |
         v                                                       v
+------------------+                                   +-------------------+
|  Lấy từ RAM      |                                   | TẦNG 1: Fetch SDK |
|  Latency ~0ms    |                                   | (Langfuse Server) |
+--------+---------+                                   +---------+---------+
         |                                                       |
         |                                     +-----------------+-----------------+
         |                                     | [Thành công]                      | [Lỗi mạng/Offline]
         |                                     v                                   v
         |                           +-------------------+               +-------------------+
         |                           | Lưu Cache (TTL 60s|               | TẦNG 3: Fallback  |
         |                           +---------+---------+               | DEFAULT_PROMPT    |
         |                                     |                         +---------+---------+
         |                                     |                                   |
         +-------------------------------------+-----------------------------------+
                                               |
                                               v
                             +-----------------------------------+
                             | TẦNG 4: Compile Variables         |
                             | Thay {{user_name}}, {{balance}}...|
                             +-----------------+-----------------+
                                               |
                                               v
                             +-----------------------------------+
                             | Trả về System Prompt hoàn chỉnh   |
                             +-----------------------------------+
```

### Chi tiết các tầng kiến trúc

| Tầng | Tên Tầng | Trách Nhiệm & Cơ Chế Hoạt Động |
| :--- | :--- | :--- |
| **Tầng 1** | **Remote Fetch (Langfuse SDK)** | Gọi SDK Langfuse Java (`GetPromptRequest.builder().label("production").build()`) để nạp phiên bản prompt chính thức từ server. Giúp quản trị viên có thể thay đổi prompt trên Dashboard Langfuse mà mã nguồn Java tự động nhận diện lúc runtime. |
| **Tầng 2** | **In-Memory Cache (TTL 60s)** | Sử dụng thư viện **Caffeine Cache** hiệu năng cao (`expireAfterWrite(60, TimeUnit.SECONDS)`). Bản mẫu prompt thô được lưu đệm trong RAM 60 giây. Mọi lượt gọi LLM trong khoảng thời gian này được xử lý với độ trễ **~0ms**, tránh tạo áp lực HTTP request liên tục lên Langfuse Server. |
| **Tầng 3** | **Defensive Fallback** | Đặt logic lấy prompt trong khối `try-catch Exception`. Khi Langfuse Server bị offline (tắt container Docker, mất mạng, timeout hoặc URL sai), hệ thống tự động kích hoạt `DEFAULT_FALLBACK_PROMPT` đã định nghĩa sẵn trong Java. Nhờ đó, ứng dụng hoạt động liên tục (High Availability - Zero Downtime) mà không bị sập. |
| **Tầng 4** | **Compile Variables** | Sử dụng biểu thức chính quy Regex `\{\{\s*([a-zA-Z0-9_]+)\s*\}\}` để quét và thay thế tất cả các biến giữ chỗ (ví dụ: `{{user_name}}`, `{{current_balance}}`, `{{bank_policy}}`) bằng dữ liệu ngữ cảnh thực tế của từng phiên giao dịch. |

---

## 3. MINH CHỨNG CHẠY THỰC TẾ (CONSOLE LOGS)

### 3.1. Trường Hợp 1: Langfuse Online
>
> **Kịch bản:** Langfuse Server đang hoạt động bình thường.
>
> - **Lần 1 (Cache Miss):** Nạp qua mạng từ Langfuse Server $\rightarrow$ Lưu vào Cache $\rightarrow$ Latency: **0.32 ms**.
> - **Lần 2 (Cache Hit):** Nạp trực tiếp từ In-Memory Cache $\rightarrow$ Latency: **0.03 ms (~0 ms)**.

```text
2026-08-25T19:44:07.478+07:00  INFO 14484 --- [ex4] [Test worker] c.e.ex4.service.PromptRegistryService    : [INIT] Đã khởi tạo In-Memory Cache (Caffeine) với TTL = 60s, MaxSize = 1000
2026-08-25T19:44:07.479+07:00  INFO 14484 --- [ex4] [Test worker] c.e.ex4.service.PromptRegistryService    : [TẦNG 2 - CACHE MISS] Prompt 'banking_transfer_prompt' chưa có trong cache hoặc đã hết hạn TTL. Bắt đầu fetch từ Langfuse...
2026-08-25T19:44:07.479+07:00  INFO 14484 --- [ex4] [Test worker] c.e.ex4.service.PromptRegistryService    : [TẦNG 1 - REMOTE FETCH] Đã tải prompt 'banking_transfer_prompt' từ Langfuse Server thành công (Label: production) | Latency: 0.32 ms
2026-08-25T19:44:07.479+07:00  INFO 14484 --- [ex4] [Test worker] c.e.ex4.service.PromptRegistryService    : [HOÀN TẤT] getPrompt('banking_transfer_prompt') thành công trong 0.70 ms

2026-08-25T19:44:07.488+07:00  INFO 14484 --- [ex4] [Test worker] c.e.ex4.service.PromptRegistryService    : [TẦNG 2 - CACHE HIT] Lấy prompt 'banking_transfer_prompt' từ bộ đệm In-Memory Cache (TTL: 60s) | Latency: 0.03 ms
2026-08-25T19:44:07.488+07:00  INFO 14484 --- [ex4] [Test worker] c.e.ex4.service.PromptRegistryService    : [HOÀN TẤT] getPrompt('banking_transfer_prompt') thành công trong 0.49 ms
```

---

### 3.2. Trường Hợp 2: Langfuse Offline (Tắt Server / Sai URL / Timeout)
>
> **Kịch bản:** Máy chủ Langfuse ngoại tuyến hoặc container Docker bị dừng.
>
> - **Hành vi:** Hệ thống không bị crash, ghi log cảnh báo `WARN [TẦNG 3 - DEFENSIVE FALLBACK]`, tự động fallback sang `DEFAULT_FALLBACK_PROMPT`, biên dịch biến và tiếp tục thực thi bình thường.

```text
2026-08-25T19:44:33.682+07:00  INFO 36660 --- [ex4] [restartedMain] com.example.ex4.config.LangfuseConfig    : [CONFIG] Khởi tạo Bean LangfuseClient kết nối tới Host: http://localhost:3000
2026-08-25T19:44:33.821+07:00  INFO 36660 --- [ex4] [restartedMain] c.e.ex4.service.PromptRegistryService    : [INIT] Đã khởi tạo In-Memory Cache (Caffeine) với TTL = 60s, MaxSize = 1000
2026-08-25T19:44:33.860+07:00  INFO 36660 --- [ex4] [restartedMain] com.example.ex4.Ex4Application           : Started Ex4Application in 0.727 seconds (process running for 0.995)
2026-08-25T19:44:33.862+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : =========================================================================================
2026-08-25T19:44:33.862+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : 🚀 BÀI 4: QUẢN LÝ PROMPT TẬP TRUNG VỚI LANGFUSE PROMPT REGISTRY KÈM CACHING & FALLBACK
2026-08-25T19:44:33.862+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : =========================================================================================
2026-08-25T19:44:33.863+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : 
-----------------------------------------------------------------------------------------
2026-08-25T19:44:33.863+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : ▶ BƯỚC 1: Gọi getPrompt('banking_transfer_prompt') LẦN 1
2026-08-25T19:44:33.863+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : -----------------------------------------------------------------------------------------
2026-08-25T19:44:33.863+07:00  INFO 36660 --- [ex4] [restartedMain] c.e.ex4.service.PromptRegistryService    : [TẦNG 2 - CACHE MISS] Prompt 'banking_transfer_prompt' chưa có trong cache hoặc đã hết hạn TTL. Bắt đầu fetch từ Langfuse...
2026-08-25T19:44:34.000+07:00  WARN 36660 --- [ex4] [restartedMain] c.e.ex4.service.PromptRegistryService    : [TẦNG 3 - DEFENSIVE FALLBACK] Không thể tải prompt 'banking_transfer_prompt' từ Langfuse Server (Lý do: Network error executing HTTP request). Tự động kích hoạt Fallback Prompt an toàn! | Latency: 137.65 ms
2026-08-25T19:44:34.002+07:00  INFO 36660 --- [ex4] [restartedMain] c.e.ex4.service.PromptRegistryService    : [HOÀN TẤT] getPrompt('banking_transfer_prompt') thành công trong 138.38 ms
2026-08-25T19:44:34.002+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : 📝 KẾT QUẢ PROMPT BIÊN DỊCH (Lần 1):
Bạn là trợ lý AI ngân hàng số thông minh và bảo mật. Khách hàng: Nguyen Van A, Số dư tài khoản hiện tại: 50,000,000 VND. Chính sách ngân hàng: Hạn mức tối đa 200,000,000 VND/ngày, xác thực OTP cho mọi giao dịch > 10,000,000 VND. Hãy hỗ trợ khách hàng thực hiện giao dịch chuyển tiền an toàn, chính xác và tuân thủ tuyệt đối quy định bảo mật.
2026-08-25T19:44:34.002+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : ⏱ TỔNG THỜI GIAN XỬ LÝ (Lần 1): 138.50 ms
2026-08-25T19:44:34.002+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : 
ℹ Do Langfuse Server đang offline, hệ thống đã kích hoạt Fallback Prompt để bảo đảm dịch vụ không bị gián đoạn.
2026-08-25T19:44:34.002+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : 
=========================================================================================
2026-08-25T19:44:34.002+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : ✔ HOÀN TẤT CHƯƠNG TRÌNH DEMO BÀI 4
2026-08-25T19:44:34.002+07:00  INFO 36660 --- [ex4] [restartedMain] c.example.ex4.runner.PromptDemoRunner    : =========================================================================================
```

---

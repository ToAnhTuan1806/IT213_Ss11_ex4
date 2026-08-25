package com.example.ex4.runner;

import com.example.ex4.service.PromptRegistryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class PromptDemoRunner implements CommandLineRunner {

    private final PromptRegistryService promptRegistryService;

    @Override
    public void run(String... args) {
        log.info("=========================================================================================");
        log.info("🚀 BÀI 4: QUẢN LÝ PROMPT TẬP TRUNG VỚI LANGFUSE PROMPT REGISTRY KÈM CACHING & FALLBACK");
        log.info("=========================================================================================");

        Map<String, Object> sampleVariables = new HashMap<>();
        sampleVariables.put("user_name", "Nguyen Van A");
        sampleVariables.put("current_balance", "50,000,000 VND");
        sampleVariables.put("bank_policy", "Hạn mức tối đa 200,000,000 VND/ngày, xác thực OTP cho mọi giao dịch > 10,000,000 VND");

        String promptName = "banking_transfer_prompt";

        // =====================================================================================
        // KỊCH BẢN: CHẠY LẦN 1 (Cache Miss -> Remote Fetch hoặc Fallback nếu Langfuse Offline)
        // =====================================================================================
        log.info("\n-----------------------------------------------------------------------------------------");
        log.info("▶ BƯỚC 1: Gọi getPrompt('{}') LẦN 1", promptName);
        log.info("-----------------------------------------------------------------------------------------");
        long startCall1 = System.nanoTime();
        String result1 = promptRegistryService.getPrompt(promptName, sampleVariables);
        double elapsed1 = (System.nanoTime() - startCall1) / 1_000_000.0;

        log.info("📝 KẾT QUẢ PROMPT BIÊN DỊCH (Lần 1):\n{}", result1);
        log.info("⏱ TỔNG THỜI GIAN XỬ LÝ (Lần 1): {} ms", String.format("%.2f", elapsed1));

        // =====================================================================================
        // KỊCH BẢN: CHẠY LẦN 2 (Cache Hit -> Lấy từ In-Memory Cache với Latency ~0ms)
        // =====================================================================================
        // Nếu lần 1 lấy được từ server và đưa vào cache, lần 2 sẽ hit cache 100%
        if (promptRegistryService.getPromptCache().getIfPresent(promptName) != null) {
            log.info("\n-----------------------------------------------------------------------------------------");
            log.info("▶ BƯỚC 2: Gọi getPrompt('{}') LẦN 2 (Kiểm tra Cache Hit)", promptName);
            log.info("-----------------------------------------------------------------------------------------");
            long startCall2 = System.nanoTime();
            String result2 = promptRegistryService.getPrompt(promptName, sampleVariables);
            double elapsed2 = (System.nanoTime() - startCall2) / 1_000_000.0;

            log.info("📝 KẾT QUẢ PROMPT BIÊN DỊCH (Lần 2):\n{}", result2);
            log.info("⏱ TỔNG THỜI GIAN XỬ LÝ (Lần 2): {} ms (Giảm latency ~0ms nhờ In-Memory Cache)", String.format("%.2f", elapsed2));
        } else {
            log.info("\nℹ Do Langfuse Server đang offline, hệ thống đã kích hoạt Fallback Prompt để bảo đảm dịch vụ không bị gián đoạn.");
        }

        log.info("\n=========================================================================================");
        log.info("✔ HOÀN TẤT CHƯƠNG TRÌNH DEMO BÀI 4");
        log.info("=========================================================================================\n");
    }
}

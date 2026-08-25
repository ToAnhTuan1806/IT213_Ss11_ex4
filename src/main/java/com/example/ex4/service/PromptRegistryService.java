package com.example.ex4.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.langfuse.client.LangfuseClient;
import com.langfuse.client.resources.prompts.requests.GetPromptRequest;
import com.langfuse.client.resources.prompts.types.Prompt;
import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
public class PromptRegistryService {

    private final LangfuseClient langfuseClient;

    @Value("${langfuse.cache.ttl-seconds:60}")
    private long cacheTtlSeconds;

    @Value("${langfuse.cache.max-size:1000}")
    private long cacheMaxSize;

    @Getter
    private Cache<String, String> promptCache;

    // Pattern tìm kiếm các biến giữ chỗ dạng {{variable_name}} hoặc {{ variable_name }}
    private static final Pattern VARIABLE_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_]+)\\s*\\}\\}");

    // TẦNG 3: Default Fallback Prompt được định nghĩa cứng trong mã nguồn Java
    public static final String DEFAULT_FALLBACK_PROMPT =
            "Bạn là trợ lý AI ngân hàng số thông minh và bảo mật. "
                    + "Khách hàng: {{user_name}}, Số dư tài khoản hiện tại: {{current_balance}}. "
                    + "Chính sách ngân hàng: {{bank_policy}}. "
                    + "Hãy hỗ trợ khách hàng thực hiện giao dịch chuyển tiền an toàn, chính xác và tuân thủ tuyệt đối quy định bảo mật.";

    // Fallback template chuyên biệt theo từng promptName (phòng thủ đa lớp)
    private static final Map<String, String> FALLBACK_PROMPT_REGISTRY = new HashMap<>();

    static {
        FALLBACK_PROMPT_REGISTRY.put("banking_transfer_prompt", DEFAULT_FALLBACK_PROMPT);
        FALLBACK_PROMPT_REGISTRY.put("customer_support_prompt",
                "Bạn là chuyên viên chăm sóc khách hàng ngân hàng. Xin chào {{user_name}}. "
                        + "Chính sách hỗ trợ: {{bank_policy}}. Hãy giải đáp thắc mắc nhiệt tình và chu đáo.");
    }

    public PromptRegistryService(LangfuseClient langfuseClient) {
        this.langfuseClient = langfuseClient;
    }

    @PostConstruct
    public void init() {
        // TẦNG 2: Khởi tạo Caffeine In-Memory Cache với TTL (mặc định 60 giây)
        this.promptCache = Caffeine.newBuilder()
                .expireAfterWrite(cacheTtlSeconds, TimeUnit.SECONDS)
                .maximumSize(cacheMaxSize)
                .recordStats()
                .build();
        log.info("[INIT] Đã khởi tạo In-Memory Cache (Caffeine) với TTL = {}s, MaxSize = {}", cacheTtlSeconds, cacheMaxSize);
    }

    /**
     * Phương thức chính lấy và biên dịch Prompt từ Langfuse Registry kết hợp Caching & Fallback.
     *
     * @param promptName Tên prompt trên Langfuse (vd: banking_transfer_prompt)
     * @param variables  Map chứa các biến ngữ cảnh để thay thế vào template (vd: user_name, current_balance)
     * @return Chuỗi System Prompt hoàn chỉnh đã điền đầy đủ dữ liệu
     */
    public String getPrompt(String promptName, Map<String, Object> variables) {
        long startTime = System.nanoTime();

        // 1. Lấy raw prompt template (qua Cache -> Remote Fetch -> Defensive Fallback)
        String rawTemplate = getRawPromptTemplate(promptName);

        // 2. TẦNG 4: Compile Variables (thay thế các placeholder {{...}} bằng dữ liệu thực tế)
        String compiledPrompt = compileVariables(rawTemplate, variables);

        double totalElapsedMs = (System.nanoTime() - startTime) / 1_000_000.0;
        log.info("[HOÀN TẤT] getPrompt('{}') thành công trong {} ms", promptName, String.format("%.2f", totalElapsedMs));

        return compiledPrompt;
    }

    /**
     * Lấy raw template từ In-Memory Cache. Nếu Cache Miss thì gọi Remote Langfuse, nếu lỗi thì Fallback.
     */
    public String getRawPromptTemplate(String promptName) {
        long startFetchTime = System.nanoTime();

        // TẦNG 2: Kiểm tra In-Memory Cache
        String cachedPrompt = promptCache.getIfPresent(promptName);
        if (cachedPrompt != null) {
            double elapsedMs = (System.nanoTime() - startFetchTime) / 1_000_000.0;
            log.info("[TẦNG 2 - CACHE HIT] Lấy prompt '{}' từ bộ đệm In-Memory Cache (TTL: {}s) | Latency: {} ms",
                    promptName, cacheTtlSeconds, String.format("%.2f", elapsedMs));
            return cachedPrompt;
        }

        log.info("[TẦNG 2 - CACHE MISS] Prompt '{}' chưa có trong cache hoặc đã hết hạn TTL. Bắt đầu fetch từ Langfuse...", promptName);

        String template = null;
        try {
            // TẦNG 1: Remote Fetch từ Langfuse Prompt Registry với label "production"
            long remoteStartTime = System.nanoTime();
            GetPromptRequest request = GetPromptRequest.builder()
                    .label("production")
                    .build();

            Prompt remotePrompt = langfuseClient.prompts().get(promptName, request);
            if (remotePrompt != null) {
                if (remotePrompt.isText() && remotePrompt.getText().isPresent()) {
                    template = remotePrompt.getText().get().getPrompt();
                } else if (remotePrompt.isChat() && remotePrompt.getChat().isPresent()) {
                    template = remotePrompt.getChat().get().getPrompt().toString();
                }
            }

            if (template != null && !template.isBlank()) {
                double remoteElapsedMs = (System.nanoTime() - remoteStartTime) / 1_000_000.0;
                log.info("[TẦNG 1 - REMOTE FETCH] Đã tải prompt '{}' từ Langfuse Server thành công (Label: production) | Latency: {} ms",
                        promptName, String.format("%.2f", remoteElapsedMs));
                // Lưu vào cache cho các lượt gọi kế tiếp trong vòng TTL 60s
                promptCache.put(promptName, template);
                return template;
            } else {
                throw new IllegalStateException("Nội dung prompt trả về từ Langfuse Server rỗng!");
            }

        } catch (Exception ex) {
            // TẦNG 3: Defensive Fallback khi Langfuse Offline, Timeout, lỗi mạng hoặc không tìm thấy Prompt
            double fallbackElapsedMs = (System.nanoTime() - startFetchTime) / 1_000_000.0;
            log.warn("[TẦNG 3 - DEFENSIVE FALLBACK] Không thể tải prompt '{}' từ Langfuse Server (Lý do: {}). "
                            + "Tự động kích hoạt Fallback Prompt an toàn! | Latency: {} ms",
                    promptName, ex.getMessage(), String.format("%.2f", fallbackElapsedMs));

            template = resolveFallbackPrompt(promptName);
            return template;
        }
    }

    /**
     * TẦNG 4: Biên dịch biến ngữ cảnh vào template {{variable_name}}
     */
    public String compileVariables(String template, Map<String, Object> variables) {
        if (template == null) {
            return "";
        }
        if (variables == null || variables.isEmpty()) {
            return template;
        }

        Matcher matcher = VARIABLE_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        int replacedCount = 0;

        while (matcher.find()) {
            String varName = matcher.group(1);
            Object val = variables.get(varName);
            String replacement = (val != null) ? Matcher.quoteReplacement(String.valueOf(val)) : matcher.group(0);
            matcher.appendReplacement(sb, replacement);
            if (val != null) {
                replacedCount++;
            }
        }
        matcher.appendTail(sb);

        log.debug("[TẦNG 4 - COMPILE] Đã thay thế {} biến ngữ cảnh vào template", replacedCount);
        return sb.toString();
    }

    /**
     * Lấy Fallback Prompt phù hợp với tên promptName
     */
    public String resolveFallbackPrompt(String promptName) {
        return FALLBACK_PROMPT_REGISTRY.getOrDefault(promptName, DEFAULT_FALLBACK_PROMPT);
    }

    /**
     * Hỗ trợ xóa cache thủ công (phục vụ mục đích test hoặc khi có webhook invalidate cache)
     */
    public void invalidateCache(String promptName) {
        if (promptName == null) {
            promptCache.invalidateAll();
            log.info("[CACHE] Đã xóa toàn bộ bộ đệm In-Memory Cache");
        } else {
            promptCache.invalidate(promptName);
            log.info("[CACHE] Đã xóa cache cho prompt: '{}'", promptName);
        }
    }
}

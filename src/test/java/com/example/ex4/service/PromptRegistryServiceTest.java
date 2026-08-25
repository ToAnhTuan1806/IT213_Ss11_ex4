package com.example.ex4.service;

import com.langfuse.client.LangfuseClient;
import com.langfuse.client.resources.prompts.PromptsClient;
import com.langfuse.client.resources.prompts.requests.GetPromptRequest;
import com.langfuse.client.resources.prompts.types.Prompt;
import com.langfuse.client.resources.prompts.types.TextPrompt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PromptRegistryServiceTest {

    @Mock
    private LangfuseClient langfuseClient;

    @Mock
    private PromptsClient promptsClient;

    private PromptRegistryService promptRegistryService;

    @BeforeEach
    void setUp() {
        promptRegistryService = new PromptRegistryService(langfuseClient);
        ReflectionTestUtils.setField(promptRegistryService, "cacheTtlSeconds", 60L);
        ReflectionTestUtils.setField(promptRegistryService, "cacheMaxSize", 1000L);
        promptRegistryService.init();
    }

    @Test
    @DisplayName("Kịch bản 1: Langfuse Online - Lần 1 Remote Fetch, Lần 2 Hit Cache (0ms)")
    void testRemoteFetchAndCacheHit() {
        // Arrange
        String promptName = "banking_transfer_prompt";
        String remoteTemplate = "Remote Template: Xin chào {{user_name}}, số dư của bạn là {{current_balance}}.";

        TextPrompt textPrompt = mock(TextPrompt.class);
        when(textPrompt.getPrompt()).thenReturn(remoteTemplate);
        Prompt promptWrapper = Prompt.text(textPrompt);

        when(langfuseClient.prompts()).thenReturn(promptsClient);
        when(promptsClient.get(eq(promptName), any(GetPromptRequest.class))).thenReturn(promptWrapper);

        Map<String, Object> variables = new HashMap<>();
        variables.put("user_name", "Tran Van B");
        variables.put("current_balance", "10,000,000 VND");

        // Act 1: Lần 1 - Remote Fetch (Cache Miss)
        String result1 = promptRegistryService.getPrompt(promptName, variables);

        // Assert 1
        assertEquals("Remote Template: Xin chào Tran Van B, số dư của bạn là 10,000,000 VND.", result1);
        verify(promptsClient, times(1)).get(eq(promptName), any(GetPromptRequest.class));

        // Act 2: Lần 2 - Hit Cache
        String result2 = promptRegistryService.getPrompt(promptName, variables);

        // Assert 2
        assertEquals("Remote Template: Xin chào Tran Van B, số dư của bạn là 10,000,000 VND.", result2);
        // Xác minh promptsClient.get chỉ được gọi đúng 1 lần (Lần 2 lấy từ Cache, không gọi server)
        verify(promptsClient, times(1)).get(eq(promptName), any(GetPromptRequest.class));
    }

    @Test
    @DisplayName("Kịch bản 2: Langfuse Offline / Error - Kích hoạt Defensive Fallback an toàn")
    void testDefensiveFallbackWhenLangfuseOffline() {
        // Arrange
        String promptName = "banking_transfer_prompt";

        when(langfuseClient.prompts()).thenReturn(promptsClient);
        when(promptsClient.get(eq(promptName), any(GetPromptRequest.class)))
                .thenThrow(new RuntimeException("Connection refused: Langfuse Server is offline (http://localhost:3000)"));

        Map<String, Object> variables = new HashMap<>();
        variables.put("user_name", "Le Thi C");
        variables.put("current_balance", "25,000,000 VND");
        variables.put("bank_policy", "OTP cho giao dịch trên 5,000,000 VND");

        // Act
        String result = promptRegistryService.getPrompt(promptName, variables);

        // Assert: Ứng dụng không bị crash mà tự động dùng Fallback Prompt với biến đã được thay thế
        assertNotNull(result);
        assertTrue(result.contains("Le Thi C"));
        assertTrue(result.contains("25,000,000 VND"));
        assertTrue(result.contains("OTP cho giao dịch trên 5,000,000 VND"));
        assertTrue(result.contains("Bạn là trợ lý AI ngân hàng số thông minh và bảo mật"));
    }

    @Test
    @DisplayName("Kiểm tra Tầng 4: Biên dịch biến ngữ cảnh (Compile Variables)")
    void testCompileVariables() {
        String template = "Xin chào {{ user_name }}, mã giao dịch của bạn là {{txn_id}}, số tiền: {{ amount }}.";
        Map<String, Object> variables = Map.of(
                "user_name", "Nguyen Van A",
                "txn_id", "TXN123456",
                "amount", "500,000 VND"
        );

        String compiled = promptRegistryService.compileVariables(template, variables);

        assertEquals("Xin chào Nguyen Van A, mã giao dịch của bạn là TXN123456, số tiền: 500,000 VND.", compiled);
    }

    @Test
    @DisplayName("Kiểm tra xóa bộ đệm Cache Invalidation")
    void testCacheInvalidation() {
        String promptName = "banking_transfer_prompt";
        String template = "Template version 1";
        TextPrompt textPrompt = mock(TextPrompt.class);
        when(textPrompt.getPrompt()).thenReturn(template);

        when(langfuseClient.prompts()).thenReturn(promptsClient);
        when(promptsClient.get(eq(promptName), any(GetPromptRequest.class))).thenReturn(Prompt.text(textPrompt));

        promptRegistryService.getPrompt(promptName, Map.of());
        verify(promptsClient, times(1)).get(eq(promptName), any(GetPromptRequest.class));

        // Xóa cache
        promptRegistryService.invalidateCache(promptName);

        // Gọi lại -> phải fetch lại từ server
        promptRegistryService.getPrompt(promptName, Map.of());
        verify(promptsClient, times(2)).get(eq(promptName), any(GetPromptRequest.class));
    }
}

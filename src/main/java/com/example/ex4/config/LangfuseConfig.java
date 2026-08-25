package com.example.ex4.config;

import com.langfuse.client.LangfuseClient;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Getter
@Configuration
public class LangfuseConfig {

    @Value("${langfuse.host:http://localhost:3000}")
    private String host;

    @Value("${langfuse.public-key:pk-lf-default}")
    private String publicKey;

    @Value("${langfuse.secret-key:sk-lf-default}")
    private String secretKey;

    @Bean
    public LangfuseClient langfuseClient() {
        log.info("[CONFIG] Khởi tạo Bean LangfuseClient kết nối tới Host: {}", host);
        return LangfuseClient.builder()
                .url(host)
                .credentials(publicKey, secretKey)
                .build();
    }
}

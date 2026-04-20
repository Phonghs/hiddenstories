package com.hiddenstories.hiddenstoriespipeline.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class ApiConfig {

    private static final int BUFFER_10MB = 10 * 1024 * 1024;
    private static final int BUFFER_50MB = 50 * 1024 * 1024;

    @Bean("elevenLabsClient")
    public WebClient elevenLabsClient(
            @Value("${api.elevenlabs.base-url}") String baseUrl,
            @Value("${api.elevenlabs.key}") String apiKey) {

        return WebClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("xi-api-key", apiKey)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                .exchangeStrategies(bufferStrategy(BUFFER_50MB))
                .build();
    }

    @Bean("tavilyClient")
    public WebClient tavilyClient(
            @Value("${api.tavily.base-url}") String baseUrl) {

        return WebClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                .exchangeStrategies(bufferStrategy(BUFFER_10MB))
                .build();
    }

    @Bean("serperClient")
    public WebClient serperClient(
            @Value("${api.serper.base-url}") String baseUrl,
            @Value("${api.serper.key}") String apiKey) {

        return WebClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("X-API-KEY", apiKey)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                .exchangeStrategies(bufferStrategy(BUFFER_10MB))
                .build();
    }

    @Bean("pexelsClient")
    public WebClient pexelsClient(
            @Value("${api.pexels.base-url}") String baseUrl,
            @Value("${api.pexels.key:}") String apiKey) {

        WebClient.Builder b = WebClient.builder()
                .baseUrl(baseUrl)
                .exchangeStrategies(bufferStrategy(BUFFER_10MB));
        if (apiKey != null && !apiKey.isBlank()) {
            b.defaultHeader(HttpHeaders.AUTHORIZATION, apiKey);
        }
        return b.build();
    }

    @Bean("pixabayClient")
    public WebClient pixabayClient(
            @Value("${api.pixabay.base-url}") String baseUrl) {

        return WebClient.builder()
                .baseUrl(baseUrl)
                .exchangeStrategies(bufferStrategy(BUFFER_10MB))
                .build();
    }

    /** Generic client for downloading binary assets (images / videos). */
    @Bean("downloadClient")
    public WebClient downloadClient() {
        return WebClient.builder()
                .exchangeStrategies(bufferStrategy(BUFFER_50MB))
                .build();
    }

    private ExchangeStrategies bufferStrategy(int maxSize) {
        return ExchangeStrategies.builder()
                .codecs(c -> c.defaultCodecs().maxInMemorySize(maxSize))
                .build();
    }
}

package com.hiddenstories.hiddenstoriespipeline.service.claude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.Model;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class ClaudeClient {

    private final AnthropicClient client;

    @Value("${api.claude.model-opus}")
    private String opusModel;

    @Value("${api.claude.model-sonnet}")
    private String sonnetModel;

    @Value("${api.claude.model-haiku}")
    private String haikuModel;

    @Value("${api.claude.max-tokens}")
    private int maxTokens;

    public ClaudeClient(@Value("${api.claude.key}") String apiKey) {
        this.client = AnthropicOkHttpClient.builder()
                .apiKey(apiKey)
                .build();
    }

    /**
     * Call Claude API with specified model.
     * useOpus=true for script writing (quality critical),
     * useOpus=false for research/review/translation (Sonnet is enough).
     */
    public String chat(String systemPrompt, String userMessage, String model, Integer maxTokens) {
        log.info("Calling Claude [{}] — input length: {} chars, max_tokens: {}", model, userMessage.length(), maxTokens);

        MessageCreateParams.Builder builder = MessageCreateParams.builder()
                .model(Model.of(model))
                .maxTokens(maxTokens)
                .addUserMessage(userMessage);

        if (systemPrompt != null && !systemPrompt.isBlank()) {
            builder.system(systemPrompt);
        }

        Message message = client.messages().create(builder.build());

        String stopReason = message.stopReason().map(Object::toString).orElse("unknown");
        if ("max_tokens".equals(stopReason)) {
            log.warn("Claude response TRUNCATED by max_tokens={} — output may be incomplete", maxTokens);
        }

        return extractText(message);
    }

    public String chatHaiku(String systemPrompt, String userMessage) {
        return chat(systemPrompt, userMessage, haikuModel, 2024);
    }

    /**
     * Convenience: Sonnet call with default max_tokens
     */
    public String chatSonnet(String systemPrompt, String userMessage) {
        return chat(systemPrompt, userMessage, sonnetModel, maxTokens);
    }

    /**
     * Sonnet call with explicit max_tokens — use for large JSON responses (research synthesis)
     */
    public String chatSonnet(String systemPrompt, String userMessage, int overrideMaxTokens) {
        return chat(systemPrompt, userMessage, sonnetModel, overrideMaxTokens);
    }

    /**
     * Convenience: Opus call
     */
    public String chatOpus(String systemPrompt, String userMessage) {
        return chat(systemPrompt, userMessage, opusModel, 12000);
    }

    /**
     * Extract text content from Claude API response
     */
    private String extractText(Message message) {
        StringBuilder sb = new StringBuilder();
        message.content().forEach(block ->
                block.text().ifPresent(textBlock -> sb.append(textBlock.text()))
        );
        String result = sb.toString();
        log.info("Claude response — output length: {} chars", result.length());
        return result;
    }
}

package com.hiddenstories.hiddenstoriespipeline.service.alias;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hiddenstories.hiddenstoriespipeline.service.claude.ClaudeClient;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class AliasService {

    private final ObjectMapper mapper;
    private final ClaudeClient claude;

    @Value("${assets.alias-map}")
    private String aliasMapPath;

    private final Map<String, String> aliasMap = new ConcurrentHashMap<>();

    @PostConstruct
    public void loadAliasMap() {
        Path path = Path.of(aliasMapPath);
        if (Files.exists(path)) {
            try {
                String json = Files.readString(path);
                Map<String, String> loaded = mapper.readValue(json,
                        new TypeReference<>() {});
                aliasMap.putAll(loaded);
                log.info("Loaded {} aliases from {}", aliasMap.size(), path);
            } catch (IOException e) {
                log.error("Failed to load alias map", e);
            }
        } else {
            log.info("No alias map found at {}, starting empty", path);
        }
    }

    /** Get alias for a destination, generate one if missing */
    public String getOrCreateAlias(String destination) {
        return aliasMap.computeIfAbsent(destination, this::generateAlias);
    }

    /** Apply alias replacements to script text */
    public String applyAliases(String scriptText) {
        String result = scriptText;
        for (var entry : aliasMap.entrySet()) {
            // Case-insensitive replace of real name with alias
            result = result.replaceAll(
                    "(?i)\\b" + Pattern.quote(entry.getKey()) + "\\b",
                    entry.getValue());
        }
        return result;
    }

    private String generateAlias(String destination) {
        String prompt = """
                Generate a creative alias for the tourist destination "%s".
                
                Rules:
                - Must sound similar enough that viewers can guess the real place
                - Must be different enough to avoid legal issues
                - Should be fun, slightly playful
                - One word or two words max
                
                Examples: Bali→"Baleena", Paris→"Parise", Phuket→"Fuket Isle"
                
                Respond with ONLY the alias, nothing else.
                """.formatted(destination);

        String alias = claude.chatHaiku(null, prompt).trim()
                .replaceAll("[\"']", ""); // remove any quotes

        // Save updated map
        persistMap();
        log.info("Generated alias: {} → {}", destination, alias);
        return alias;
    }

    private void persistMap() {
        try {
            Path path = Path.of(aliasMapPath);
            Files.createDirectories(path.getParent());
            Files.writeString(path, mapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(aliasMap));
        } catch (IOException e) {
            log.error("Failed to save alias map", e);
        }
    }

    // Need this import for Pattern.quote
    private static class Pattern {
        static String quote(String s) {
            return java.util.regex.Pattern.quote(s);
        }
    }
}

package com.hiddenstories.hiddenstoriespipeline.service.claude;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.Script;
import com.hiddenstories.hiddenstoriespipeline.model.VocabItem;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import com.hiddenstories.hiddenstoriespipeline.service.prompt.PromptService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class ScriptWriterService {

    private final ClaudeClient claude;
    private final ObjectMapper mapper;
    private final PipelineConfig config;
    private final PromptService prompts;
    private final EpisodeRepository repo;

    public Script writeScript(Episode episode) {
        log.info("=== STEP 2: Writing script for {} ===", episode.getAlias());

        // Resume support: check if script already on disk
        var existingRaw = repo.loadArtifact(episode, "script_raw.txt");
        if (existingRaw.isPresent()) {
            log.info("Script already exists on disk, loading...");
            return parseScript(existingRaw.get());
        }

        // Render prompt from template
        String systemPrompt = prompts.render("script_system", Map.of());
        String userPrompt = prompts.render("script_user", Map.of(
                "destination", episode.getDestination(),
                "alias", episode.getAlias(),
                "nextAlias", episode.getNextAlias(),
                "researchData", episode.getResearch().getRawJson(),
                "targetWords", config.getContent().getTargetWords(),
                "vocabCount", config.getContent().getVocabCount()
        ));

        // Opus call — quality critical
        String response = claude.chatOpus(systemPrompt, userPrompt);

        Script script = parseScript(response);

        // Persist everything to disk
        repo.saveArtifact(episode, "script_raw.txt", response);
        repo.saveArtifact(episode, "script_clean.txt", script.getCleanText());

        if (!script.getKeyVocab().isEmpty()) {
            try {
                repo.saveArtifact(episode, "vocab.json",
                        mapper.writerWithDefaultPrettyPrinter()
                                .writeValueAsString(script.getKeyVocab()));
            } catch (Exception e) {
                log.warn("Failed to save vocab JSON", e);
            }
        }

        repo.save(episode);

        log.info("Script complete — {} words, ~{} sec",
                script.getWordCount(), script.getEstimatedDurationSec());
        return script;
    }

    private Script parseScript(String response) {
        Script script = new Script();

        // Split script from KEY_VOCAB
        int vocabIdx = response.indexOf("KEY_VOCAB:");
        String rawText, vocabPart;
        if (vocabIdx > 0) {
            rawText = response.substring(0, vocabIdx).trim();
            vocabPart = response.substring(vocabIdx + "KEY_VOCAB:".length()).trim();
        } else {
            rawText = response.trim();
            vocabPart = "[]";
        }

        script.setRawText(rawText);

        String clean = rawText
                .replaceAll("\\[PAUSE]|\\[SLOW]|\\[/SLOW]|\\[MUSIC_SHIFT]", "")
                .replaceAll("\\s+", " ").trim();
        script.setCleanText(clean);

        int words = clean.split("\\s+").length;
        script.setWordCount(words);
        script.setEstimatedDurationSec((int) (words / 135.0 * 60));
        script.setKeyVocab(parseVocab(vocabPart));

        return script;
    }

    private List<VocabItem> parseVocab(String vocabJson) {
        try {
            String clean = extractJsonArray(vocabJson);
            return mapper.readValue(clean,
                    mapper.getTypeFactory()
                            .constructCollectionType(List.class, VocabItem.class));
        } catch (Exception e) {
            log.warn("Failed to parse vocab", e);
            return List.of();
        }
    }

    private String extractJsonArray(String response) {
        int start = response.indexOf('[');
        int end = response.lastIndexOf(']');
        if (start == -1 || end == -1 || end < start) return response.trim();
        return response.substring(start, end + 1);
    }
}

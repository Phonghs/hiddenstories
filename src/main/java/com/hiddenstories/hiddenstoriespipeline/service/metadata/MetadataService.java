package com.hiddenstories.hiddenstoriespipeline.service.metadata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.ResearchData;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import com.hiddenstories.hiddenstoriespipeline.service.claude.ClaudeClient;
import com.hiddenstories.hiddenstoriespipeline.service.prompt.PromptService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Generates YouTube title + thumbnail hooks + description teaser in a
 * single Sonnet call. Title + thumbnail are the highest-leverage assets
 * on YouTube (they drive CTR, which drives everything downstream), so
 * we spend the extra cents per episode on a smarter model. Cost ~$0.01/ep.
 *
 * Resume-safe: if metadata.json already exists on disk, parses and returns
 * without hitting the API.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MetadataService {

    private final ClaudeClient claude;
    private final ObjectMapper mapper;
    private final PromptService prompts;
    private final EpisodeRepository repo;

    public void generate(Episode episode) {
        log.info("=== STEP 7: Generating YouTube metadata for {} ===", episode.getAlias());

        // Resume: reuse cached metadata
        var cached = repo.loadArtifact(episode, "metadata.json");
        if (cached.isPresent()) {
            try {
                applyJson(episode, mapper.readTree(cached.get()));
                log.info("Metadata loaded from cache → {}", episode.getTitle());
                return;
            } catch (Exception e) {
                log.warn("Cached metadata corrupt, regenerating: {}", e.getMessage());
            }
        }

        String beats = summarizeBeats(episode.getResearch());
        String prompt = prompts.render("metadata_user", Map.of(
                "alias", episode.getAlias(),
                "beats", beats
        ));

        // Sonnet, not Haiku — title+thumbnail are the #1 CTR lever on YouTube.
        // Saving $0.008/ep by using Haiku isn't worth thin or generic titles.
        String response = claude.chatSonnet(null, prompt);
        JsonNode json = parseJson(response);
        applyJson(episode, json);

        repo.saveArtifact(episode, "metadata.json",
                json == null ? response : json.toPrettyString());
        log.info("Metadata generated → {}", episode.getTitle());
    }

    private void applyJson(Episode episode, JsonNode json) {
        if (json == null) return;
        episode.setTitle(text(json, "title"));
        episode.setThumbnailHookEn(text(json, "thumbHookEn"));
        episode.setThumbnailHookVi(text(json, "thumbHookVi"));
        episode.setDescriptionTeaser(text(json, "descriptionTeaser"));
    }

    private String text(JsonNode json, String field) {
        JsonNode n = json.get(field);
        return n == null || n.isNull() ? null : n.asText();
    }

    /** Top 5 dramaScore aspects — enough context for Haiku without bloat. */
    private String summarizeBeats(ResearchData research) {
        if (research == null || research.getAspects() == null) return "";
        List<ResearchData.DarkAspect> top = research.getAspects().stream()
                .sorted((a, b) -> Integer.compare(b.getDramaScore(), a.getDramaScore()))
                .limit(5)
                .toList();
        return top.stream()
                .map(a -> String.format("- [%d/10] %s — %s",
                        a.getDramaScore(),
                        a.getTitle() == null ? "" : a.getTitle(),
                        a.getDescription() == null
                                ? ""
                                : trim(a.getDescription(), 200)))
                .collect(Collectors.joining("\n"));
    }

    private JsonNode parseJson(String response) {
        try {
            int start = response.indexOf('{');
            int end = response.lastIndexOf('}');
            if (start < 0 || end < start) return null;
            return mapper.readTree(response.substring(start, end + 1));
        } catch (Exception e) {
            log.warn("Metadata JSON parse failed: {}", e.getMessage());
            return null;
        }
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}

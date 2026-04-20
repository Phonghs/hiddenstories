package com.hiddenstories.hiddenstoriespipeline.service.claude;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.ResearchData;
import com.hiddenstories.hiddenstoriespipeline.model.search.SearchBundle;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import com.hiddenstories.hiddenstoriespipeline.service.prompt.PromptService;
import com.hiddenstories.hiddenstoriespipeline.service.search.SearchOrchestrator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class ResearchService {

    private final SearchOrchestrator searchOrchestrator;
    private final ClaudeClient claude;
    private final ObjectMapper mapper;
    private final PromptService prompts;
    private final EpisodeRepository repo;
    private final DestinationPlannerService planner;

    @Value("${search.max-content-length:50000}")
    private int maxContentLength;

    // Matches characters unique to Vietnamese orthography
    private static final Pattern VN_UNICODE = Pattern.compile(
            "[ắằẳẵặấầẩẫậếềểễệốồổỗộớờởỡợứừửữựỷỹỵđ]",
            Pattern.CASE_INSENSITIVE);

    public ResearchData research(Episode episode) {
        log.info("=== STEP 1: Research — {} ===", episode.getDestination());

        // Resume check
        var existing = repo.loadArtifact(episode, "research.json");
        if (existing.isPresent()) {
            log.info("Research found on disk, loading...");
            return parseResearch(existing.get(), episode.getDestination());
        }

        // PHASE 1: Multi-layer search
        SearchBundle searchResults = searchOrchestrator.search(episode.getDestination());

        // Save raw search for debugging
        String rawPromptText = searchResults.toPromptText(maxContentLength);
        repo.saveArtifact(episode, "search_raw.txt", rawPromptText);

        // PHASE 2: Claude synthesize
        boolean isVN = isVietnameseDestination(episode);

        String systemTemplate = isVN
                ? "research_synthesize_vn_system"
                : "research_synthesize_system";
        String userTemplate = isVN
                ? "research_synthesize_vn_user"
                : "research_synthesize_user";

        String systemPrompt = prompts.render(systemTemplate, Map.of());
        String userPrompt = prompts.render(userTemplate, Map.of(
                "destination", episode.getDestination(),
                "searchResults", rawPromptText,
                "sourceCount", searchResults.getTotalSources()
        ));

        String rawResponse = claude.chatSonnet(systemPrompt, userPrompt);
        String response = extractJsonObject(rawResponse); // strip markdown fences if any

        ResearchData data = parseResearch(response, episode.getDestination());

        // Overwrite Claude's mediaAssets (which it hallucinates from text-only
        // context) with REAL image URLs returned by Tavily's include_images API.
        // Claude has no way to see actual <img> tags in the source HTML, so
        // anything it produces in mediaAssets is guessed and usually 404.
        List<String> realImages = searchResults.collectImageUrls(25);
        if (!realImages.isEmpty()) {
            List<ResearchData.MediaAsset> assets = new ArrayList<>();
            for (String url : realImages) {
                ResearchData.MediaAsset a = new ResearchData.MediaAsset();
                a.setUrl(url);
                a.setType("image");
                a.setCaption(null);
                a.setSourceUrl(null);
                a.setRelatedAspect(null);
                assets.add(a);
            }
            data.setMediaAssets(assets);
            log.info("Research mediaAssets populated from Tavily — {} real image URLs",
                    assets.size());
        } else {
            log.info("No images returned by search providers for this query");
        }

        // Persist AFTER overwriting so the JSON on disk reflects the real assets
        String finalJson;
        try {
            finalJson = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(data);
        } catch (Exception e) {
            finalJson = response;
        }
        repo.saveArtifact(episode, "research.json", finalJson);
        repo.save(episode);

        log.info("Research complete — {} aspects from {} sources | {}",
                data.getAspects().size(),
                searchResults.getTotalSources(),
                searchResults.getBudget().summary());

        return data;
    }

    private boolean isVietnameseDestination(Episode episode) {
        // 1. Topic bank is the source of truth — check region field
        String region = planner.getRegionFor(episode.getDestination());
        if (region != null && region.toLowerCase().contains("vietnam")) {
            return true;
        }
        // 2. Fallback for manual runs: Vietnamese diacritics or explicit keyword
        String dest = episode.getDestination().toLowerCase();
        return dest.contains("vietnam") || VN_UNICODE.matcher(dest).find();
    }

    private ResearchData parseResearch(String response, String destination) {
        try {
            String clean = extractJsonObject(response);
            ResearchData data = mapper.readValue(clean, ResearchData.class);
            data.setRawJson(response);
            data.setDestination(destination);
            return data;
        } catch (Exception e) {
            log.warn("Failed to parse research JSON (response length: {} chars): {}",
                    response.length(), e.getMessage());
            ResearchData fallback = new ResearchData();
            fallback.setDestination(destination);
            fallback.setRawJson(response);
            fallback.setAspects(List.of());
            return fallback;
        }
    }

    /** Extract the outermost JSON object from a response that may contain markdown fences or preamble. */
    private String extractJsonObject(String response) {
        int start = response.indexOf('{');
        int end = response.lastIndexOf('}');
        if (start == -1 || end == -1 || end < start) {
            return response.trim();
        }
        return response.substring(start, end + 1);
    }
}

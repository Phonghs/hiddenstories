package com.hiddenstories.hiddenstoriespipeline.service.search.layer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hiddenstories.hiddenstoriespipeline.config.SearchConfig;
import com.hiddenstories.hiddenstoriespipeline.model.search.SearchResult;
import com.hiddenstories.hiddenstoriespipeline.service.search.SearchBudgetTracker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class TavilySearchService {

    private final WebClient client;
    private final ObjectMapper mapper;
    private final SearchConfig searchConfig;
    private final String apiKey;

    public TavilySearchService(
            @Qualifier("tavilyClient") WebClient client,
            ObjectMapper mapper,
            SearchConfig searchConfig,
            @Value("${api.tavily.key}") String apiKey) {
        this.client = client;
        this.mapper = mapper;
        this.searchConfig = searchConfig;
        this.apiKey = apiKey;
    }

    public List<SearchResult> search(String destination, SearchBudgetTracker budget) {
        int maxQueries = searchConfig.getTavily().getMaxQueriesPerEpisode();
        double costPerQuery = searchConfig.getTavily().getAdvancedCost();

        log.info("[Layer 3] Tavily advanced — max {} queries @ ${}/each",
                maxQueries, costPerQuery);

        List<SearchResult> results = new ArrayList<>();
        List<QueryDef> queries = buildQueries(destination);
        int queryCount = 0;

        for (QueryDef qd : queries) {
            if (queryCount >= maxQueries) break;
            if (!budget.canAfford(costPerQuery)) {
                log.info("[Layer 3] Budget limit reached at {} queries", queryCount);
                break;
            }

            try {
                ObjectNode body = mapper.createObjectNode();
                body.put("api_key", apiKey);
                body.put("query", qd.query);
                body.put("search_depth", "advanced");
                body.put("include_raw_content", false);
                body.put("include_images", true);
                body.put("include_image_descriptions", true);
                body.put("max_results", 5);

                String resp = client.post()
                        .uri("/search")
                        .bodyValue(body)
                        .retrieve().bodyToMono(String.class).block();

                budget.recordTavilySearch(costPerQuery);
                queryCount++;

                JsonNode root = mapper.readTree(resp);

                // Tavily returns top-level `images` array applicable to the query —
                // attach them to the first result so they bubble up in SearchBundle.
                List<String> queryImages = new ArrayList<>();
                JsonNode images = root.path("images");
                for (JsonNode img : images) {
                    // API returns either strings or {url, description} objects depending on options
                    String url = img.isTextual() ? img.asText() : img.path("url").asText("");
                    if (!url.isBlank()) queryImages.add(url);
                }

                JsonNode hits = root.path("results");
                int hitIdx = 0;
                for (JsonNode hit : hits) {
                    String content = hit.path("content").asText("");
                    if (content.length() < 50) continue;

                    SearchResult.SearchResultBuilder b = SearchResult.builder()
                            .title(hit.path("title").asText(""))
                            .url(hit.path("url").asText(""))
                            .content(content)
                            .source("tavily")
                            .language(qd.language)
                            .query(qd.query)
                            .relevanceScore(hit.path("score").asDouble(0.5));
                    // Only attach the query-level image set to the FIRST accepted hit
                    // so it's not duplicated across every result of the same query.
                    if (hitIdx == 0) {
                        for (String u : queryImages) b.imageUrl(u);
                    }
                    results.add(b.build());
                    hitIdx++;
                }
            } catch (Exception e) {
                log.warn("[Layer 3] Failed '{}': {}", qd.query, e.getMessage());
            }
        }

        log.info("[Layer 3] {} results from {} queries (cost: ${})",
                results.size(), queryCount,
                String.format("%.3f", queryCount * costPerQuery));
        return results;
    }

    private List<QueryDef> buildQueries(String destination) {
        return List.of(
                new QueryDef(destination + " chặt chém du khách review thật", "vi"),
                new QueryDef(destination + " lừa đảo du lịch cò mồi bóc phốt", "vi"),
                new QueryDef(destination + " du lịch thất vọng kinh nghiệm xương máu", "vi"),
                new QueryDef(destination + " ô nhiễm rác quá tải du lịch", "vi"),
                new QueryDef(destination + " Vietnam tourist scam warning experience", "en"),
                new QueryDef(destination + " Vietnam tourism dark side problem honest review", "en"),
                new QueryDef(destination + " Vietnam overpriced rip off tourist trap", "en"),
                new QueryDef(destination + " Vietnam overtourism pollution damage", "en")
        );
    }

    record QueryDef(String query, String language) {}
}

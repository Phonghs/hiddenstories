package com.hiddenstories.hiddenstoriespipeline.service.search.layer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import java.util.stream.Collectors;

/**
 * LAYER 4 — Serper.dev Google Search + Tavily Extract
 *
 * Serper.dev: 2,500 free searches/month
 * API is simple — POST JSON, get Google results back.
 *
 * Phase A: Serper → Vietnamese Google search results (URLs + snippets)
 * Phase B: Tavily Extract → full article content from top URLs
 */
@Slf4j
@Service
public class SerperSearchService {

    private final WebClient serperClient;
    private final WebClient tavilyClient;
    private final ObjectMapper mapper;
    private final SearchConfig searchConfig;
    private final String tavilyKey;

    public SerperSearchService(
            @Qualifier("serperClient") WebClient serperClient,
            @Qualifier("tavilyClient") WebClient tavilyClient,
            ObjectMapper mapper,
            SearchConfig searchConfig,
            @Value("${api.tavily.key}") String tavilyKey) {
        this.serperClient = serperClient;
        this.tavilyClient = tavilyClient;
        this.mapper = mapper;
        this.searchConfig = searchConfig;
        this.tavilyKey = tavilyKey;
    }

    public List<SearchResult> search(String destination, SearchBudgetTracker budget) {
        log.info("[Layer 4] Serper.dev + Tavily Extract for: {}", destination);

        // Phase A: Serper Google Search (FREE)
        List<SerperHit> hits = searchViaSerper(destination, budget);

        // Phase B: Tavily Extract full content (PAID)
        List<SearchResult> results = extractContent(hits, budget);

        log.info("[Layer 4] {} results with full content", results.size());
        return results;
    }

    // =============================================
    // PHASE A: Serper.dev
    // =============================================

    private List<SerperHit> searchViaSerper(String destination, SearchBudgetTracker budget) {
        int maxQueries = searchConfig.getSerper().getMaxQueriesPerEpisode();
        double costPerQuery = searchConfig.getSerper().getQueryCost(); // 0.0 for free tier
        List<SerperHit> hits = new ArrayList<>();

        List<String> queries = List.of(
                destination + " du lịch chặt chém lừa đảo",
                destination + " review quán ăn tệ nhất",
                destination + " du lịch nguy hiểm tai nạn",
                destination + " bóc phốt khách sạn resort",
                destination + " ô nhiễm biển rác du lịch",
                destination + " kinh nghiệm du lịch bài học"
        );

        int queryCount = 0;
        for (String query : queries) {
            if (queryCount >= maxQueries) break;

            try {
                // Serper.dev uses POST with JSON body
                ObjectNode body = mapper.createObjectNode();
                body.put("q", query);
                body.put("gl", "vn");
                body.put("hl", "vi");
                body.put("num", 5);

                String resp = serperClient.post()
                        .uri("/search")
                        .bodyValue(body)
                        .retrieve().bodyToMono(String.class).block();

                if (costPerQuery > 0) {
                    budget.recordSerpQuery(costPerQuery);
                } else {
                    budget.recordFreeCall();
                }
                queryCount++;

                // Parse Serper response
                JsonNode organic = mapper.readTree(resp).path("organic");
                for (JsonNode result : organic) {
                    hits.add(new SerperHit(
                            result.path("title").asText(""),
                            result.path("link").asText(""),
                            result.path("snippet").asText(""),
                            query));
                }

            } catch (Exception e) {
                log.debug("[Layer 4] Serper failed '{}': {}", query, e.getMessage());
            }
        }

        log.info("[Layer 4] Phase A: {} URLs from {} Serper queries (FREE)", hits.size(), queryCount);
        return hits;
    }

    // =============================================
    // PHASE B: Tavily Extract
    // =============================================

    private List<SearchResult> extractContent(List<SerperHit> hits, SearchBudgetTracker budget) {
        int maxExtract = searchConfig.getTavily().getExtractMaxUrls();
        double costPerExtract = searchConfig.getTavily().getExtractCost();
        List<SearchResult> results = new ArrayList<>();

        // Dedup URLs
        List<SerperHit> uniqueHits = hits.stream()
                .collect(Collectors.toMap(SerperHit::url, h -> h, (a, b) -> a))
                .values().stream()
                .limit(maxExtract)
                .toList();

        if (uniqueHits.isEmpty()) return results;

        // Calculate affordable batch
        double batchCost = uniqueHits.size() * costPerExtract;
        List<String> urls;
        if (budget.canAfford(batchCost)) {
            urls = uniqueHits.stream().map(SerperHit::url).toList();
        } else {
            int affordable = (int) (budget.remaining() / costPerExtract);
            if (affordable <= 0) return results;
            urls = uniqueHits.stream().map(SerperHit::url).limit(affordable).toList();
            batchCost = urls.size() * costPerExtract;
        }

        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("api_key", tavilyKey);
            ArrayNode urlsNode = body.putArray("urls");
            urls.forEach(urlsNode::add);

            String resp = tavilyClient.post()
                    .uri("/extract")
                    .bodyValue(body)
                    .retrieve().bodyToMono(String.class).block();

            budget.recordTavilyExtract(batchCost);

            for (JsonNode extracted : mapper.readTree(resp).path("results")) {
                String url = extracted.path("url").asText("");
                String rawContent = extracted.path("raw_content").asText("");
                if (rawContent.length() < 100) continue;

                SerperHit original = uniqueHits.stream()
                        .filter(h -> h.url().equals(url))
                        .findFirst().orElse(null);

                results.add(SearchResult.builder()
                        .title("[Article] " + (original != null ? original.title() : url))
                        .url(url)
                        .content(rawContent.length() > 3000
                                ? rawContent.substring(0, 3000) + "..." : rawContent)
                        .source("article")
                        .language("vi")
                        .query(original != null ? original.query() : "")
                        .relevanceScore(0.7)
                        .build());
            }
        } catch (Exception e) {
            log.warn("[Layer 4] Tavily extract failed: {}", e.getMessage());
        }

        log.info("[Layer 4] Phase B: {} articles from {} URLs (cost: ${})",
                results.size(), urls.size(), String.format("%.3f", batchCost));
        return results;
    }

    record SerperHit(String title, String url, String snippet, String query) {}
}

package com.hiddenstories.hiddenstoriespipeline.service.search.layer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hiddenstories.hiddenstoriespipeline.config.SearchConfig;
import com.hiddenstories.hiddenstoriespipeline.model.search.SearchResult;
import com.hiddenstories.hiddenstoriespipeline.service.search.SearchBudgetTracker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.List;

/**
 * LAYER 1 — Serper.dev Google Maps Search (FREE, replaces Google Maps API)
 *
 * Uses Serper's /maps endpoint to search Google Maps places,
 * then /search with "reviews" queries to get review content.
 *
 * Not as detailed as Google Places API (no full review text via API),
 * but combined with review-targeted web search, gets similar quality.
 *
 * All within Serper's 2,500 free searches/month.
 */
@Slf4j
@Service
public class SerperReviewService {

    private final WebClient client;
    private final ObjectMapper mapper;
    private final SearchConfig searchConfig;

    public SerperReviewService(
            @Qualifier("serperClient") WebClient client,
            ObjectMapper mapper,
            SearchConfig searchConfig) {
        this.client = client;
        this.mapper = mapper;
        this.searchConfig = searchConfig;
    }

    public List<SearchResult> search(String destination, SearchBudgetTracker budget) {
        log.info("[Layer 1] Serper Maps + Reviews for: {}", destination);
        List<SearchResult> results = new ArrayList<>();

        // Phase A: Serper /maps — find places with ratings
        results.addAll(searchMapsPlaces(destination, budget));

        // Phase B: Serper /search — review-specific queries to get review content
        results.addAll(searchReviewContent(destination, budget));

        log.info("[Layer 1] {} total results (all FREE)", results.size());
        return results;
    }

    /**
     * Phase A: Use Serper /maps endpoint
     * Returns places with name, address, rating, review snippets
     */
    private List<SearchResult> searchMapsPlaces(String destination, SearchBudgetTracker budget) {
        List<SearchResult> results = new ArrayList<>();

        List<String> queries = List.of(
                destination + " quán ăn nhà hàng",
                destination + " khách sạn resort",
                destination + " địa điểm du lịch"
        );

        for (String query : queries) {
            try {
                ObjectNode body = mapper.createObjectNode();
                body.put("q", query);
                body.put("gl", "vn");
                body.put("hl", "vi");

                String resp = client.post()
                        .uri("/maps")
                        .bodyValue(body)
                        .retrieve().bodyToMono(String.class).block();

                budget.recordFreeCall();

                JsonNode places = mapper.readTree(resp).path("places");
                for (JsonNode place : places) {
                    double rating = place.path("rating").asDouble(5.0);
                    int reviewCount = place.path("reviews").asInt(0);
                    String title = place.path("title").asText("");
                    String address = place.path("address").asText("");

                    // Only interested in places that have reviews (potential bad ones)
                    if (reviewCount < 10) continue;

                    // Build content from available fields
                    StringBuilder content = new StringBuilder();
                    content.append("Place: ").append(title).append("\n");
                    content.append("Address: ").append(address).append("\n");
                    content.append("Rating: ").append(rating).append("/5 (")
                            .append(reviewCount).append(" reviews)\n");

                    // Serper maps sometimes includes review snippets
                    if (place.has("description")) {
                        content.append("Description: ")
                                .append(place.path("description").asText("")).append("\n");
                    }

                    // Lower rating = more interesting for our content
                    if (rating <= 3.5) {
                        results.add(SearchResult.builder()
                                .title("[Maps] " + title + " — " + rating + "★")
                                .url(place.path("link").asText(
                                        "https://maps.google.com/maps?q=" + title))
                                .content(content.toString())
                                .source("serper_maps")
                                .language("vi")
                                .query(query)
                                .relevanceScore(rating <= 2.5 ? 0.85 : rating <= 3.0 ? 0.7 : 0.5)
                                .build());
                    }
                }
            } catch (Exception e) {
                log.debug("[Layer 1] Maps search failed '{}': {}", query, e.getMessage());
            }
        }

        return results;
    }

    /**
     * Phase B: Search for actual review content about these places.
     * Google "review [destination] [place type]" in Vietnamese
     * → catches blog reviews, forum posts, Google Maps review screenshots, etc.
     */
    private List<SearchResult> searchReviewContent(String destination, SearchBudgetTracker budget) {
        int maxQueries = searchConfig.getSerper().getMaxQueriesPerEpisode();
        List<SearchResult> results = new ArrayList<>();

        List<String> queries = List.of(
                destination + " review 1 sao đánh giá tệ",
                destination + " quán ăn chặt chém bóc phốt review",
                destination + " khách sạn thất vọng review thật",
                destination + " du lịch trải nghiệm tệ nhất review"
        );

        int queryCount = 0;
        for (String query : queries) {
            if (queryCount >= maxQueries) break;

            try {
                ObjectNode body = mapper.createObjectNode();
                body.put("q", query);
                body.put("gl", "vn");
                body.put("hl", "vi");
                body.put("num", 10);

                String resp = client.post()
                        .uri("/search")
                        .bodyValue(body)
                        .retrieve().bodyToMono(String.class).block();

                budget.recordFreeCall();
                queryCount++;

                // Organic results — blog posts, news, forums
                for (JsonNode result : mapper.readTree(resp).path("organic")) {
                    String snippet = result.path("snippet").asText("");
                    if (snippet.length() < 30) continue;

                    results.add(SearchResult.builder()
                            .title("[Review] " + result.path("title").asText(""))
                            .url(result.path("link").asText(""))
                            .content(snippet)
                            .source("serper_review")
                            .language("vi")
                            .query(query)
                            .relevanceScore(0.65)
                            .build());
                }

                // People Also Ask — often has real user questions/concerns
                for (JsonNode paa : mapper.readTree(resp).path("peopleAlsoAsk")) {
                    String question = paa.path("question").asText("");
                    String answer = paa.path("snippet").asText("");
                    if (answer.length() < 30) continue;

                    results.add(SearchResult.builder()
                            .title("[PAA] " + question)
                            .url(paa.path("link").asText(""))
                            .content("Q: " + question + "\nA: " + answer)
                            .source("serper_paa")
                            .language("vi")
                            .query(query)
                            .relevanceScore(0.55)
                            .build());
                }

            } catch (Exception e) {
                log.debug("[Layer 1] Review search failed '{}': {}", query, e.getMessage());
            }
        }

        return results;
    }
}

package com.hiddenstories.hiddenstoriespipeline.service.search.layer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hiddenstories.hiddenstoriespipeline.model.search.SearchResult;
import com.hiddenstories.hiddenstoriespipeline.service.search.SearchBudgetTracker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * LAYER 2 — Reddit (FREE)
 * Public JSON API, no auth. Fetches posts + top comments.
 */
@Slf4j
@Service
public class RedditSearchService {

    private final ObjectMapper mapper;
    private final WebClient client;

    private static final List<String> SUBREDDITS = List.of(
            "VietNam", "vietnam", "travel", "solotravel",
            "TravelHorrorStories", "digitalnomad");

    public RedditSearchService(ObjectMapper mapper) {
        this.mapper = mapper;
        this.client = WebClient.builder()
                .baseUrl("https://www.reddit.com")
                .defaultHeader("User-Agent", "HiddenStories/1.0 (research)")
                .build();
    }

    public List<SearchResult> search(String destination, SearchBudgetTracker budget) {
        log.info("[Layer 2] Reddit search for: {}", destination);
        List<SearchResult> results = new ArrayList<>();

        List<String> queries = List.of(
                destination + " scam OR warning OR avoid OR terrible OR danger",
                destination + " tourist trap OR rip off OR overcharge OR nightmare",
                destination + " review OR experience OR honest OR truth"
        );

        for (String sub : SUBREDDITS) {
            for (String query : queries) {
                try {
                    String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
                    String resp = client.get()
                            .uri("/r/{sub}/search.json?q={q}&restrict_sr=1&sort=relevance&limit=5",
                                    sub, encoded)
                            .retrieve().bodyToMono(String.class).block();

                    JsonNode posts = mapper.readTree(resp).path("data").path("children");

                    for (JsonNode postWrapper : posts) {
                        JsonNode post = postWrapper.path("data");
                        String title = post.path("title").asText("");
                        String selftext = post.path("selftext").asText("");
                        String permalink = post.path("permalink").asText("");
                        int score = post.path("score").asInt(0);
                        int numComments = post.path("num_comments").asInt(0);

                        if (selftext.length() < 50 && numComments < 5) continue;

                        results.add(SearchResult.builder()
                                .title("[r/" + sub + "] " + title)
                                .url("https://reddit.com" + permalink)
                                .content(truncate(selftext, 2000))
                                .source("reddit")
                                .language("en")
                                .query(query)
                                .relevanceScore(Math.min(score / 200.0, 0.9))
                                .build());

                        if (numComments >= 5 && score >= 10) {
                            results.addAll(fetchTopComments(permalink, sub, title));
                        }

                        budget.recordFreeCall();
                    }

                    Thread.sleep(600);
                } catch (Exception e) {
                    log.debug("Reddit failed r/{} '{}': {}", sub, query, e.getMessage());
                }
            }
        }

        List<SearchResult> deduped = results.stream()
                .collect(Collectors.toMap(
                        SearchResult::getUrl, r -> r,
                        (a, b) -> a.getContent().length() > b.getContent().length() ? a : b))
                .values().stream().toList();

        log.info("[Layer 2] {} unique Reddit results", deduped.size());
        return deduped;
    }

    private List<SearchResult> fetchTopComments(String permalink, String sub, String postTitle) {
        List<SearchResult> comments = new ArrayList<>();
        try {
            String resp = client.get()
                    .uri(permalink + ".json?sort=top&limit=10")
                    .retrieve().bodyToMono(String.class).block();

            JsonNode root = mapper.readTree(resp);
            if (!root.isArray() || root.size() < 2) return comments;

            for (JsonNode cw : root.get(1).path("data").path("children")) {
                String body = cw.path("data").path("body").asText("");
                int score = cw.path("data").path("score").asInt(0);

                if (body.length() < 100 || score < 5) continue;

                comments.add(SearchResult.builder()
                        .title("[r/" + sub + " comment] Re: " + truncate(postTitle, 60))
                        .url("https://reddit.com" + permalink)
                        .content(truncate(body, 1500))
                        .source("reddit_comment")
                        .language("en")
                        .query(postTitle)
                        .relevanceScore(Math.min(score / 150.0, 0.85))
                        .build());

                if (comments.size() >= 3) break;
            }
            Thread.sleep(600);
        } catch (Exception e) {
            log.debug("Comments fetch failed: {}", e.getMessage());
        }
        return comments;
    }

    private String truncate(String text, int max) {
        return text.length() > max ? text.substring(0, max) + "..." : text;
    }
}

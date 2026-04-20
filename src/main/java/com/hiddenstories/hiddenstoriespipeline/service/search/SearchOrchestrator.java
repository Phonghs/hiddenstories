package com.hiddenstories.hiddenstoriespipeline.service.search;

import com.hiddenstories.hiddenstoriespipeline.config.SearchConfig;
import com.hiddenstories.hiddenstoriespipeline.model.search.SearchBundle;
import com.hiddenstories.hiddenstoriespipeline.model.search.SearchResult;
import com.hiddenstories.hiddenstoriespipeline.service.search.layer.RedditSearchService;
import com.hiddenstories.hiddenstoriespipeline.service.search.layer.SerperReviewService;
import com.hiddenstories.hiddenstoriespipeline.service.search.layer.SerperSearchService;
import com.hiddenstories.hiddenstoriespipeline.service.search.layer.TavilySearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SearchOrchestrator {

    private final SerperReviewService serperReviewLayer;   // Layer 1: Maps + Reviews (FREE)
    private final RedditSearchService redditLayer;          // Layer 2: Reddit (FREE)
    private final TavilySearchService tavilyLayer;          // Layer 3: Tavily ($0.04)
    private final SerperSearchService serperSearchLayer;    // Layer 4: Serper + Extract ($0.01)
    private final SearchConfig searchConfig;

    private final ExecutorService executor = Executors.newFixedThreadPool(4);

    public SearchBundle search(String destination) {
        double maxBudget = searchConfig.getMaxPerEpisodeUsd();
        int minSources = searchConfig.getMinSourcesThreshold();

        log.info("╔══════════════════════════════════════════════╗");
        log.info("║  SEARCH START: {}", destination);
        log.info("║  Budget: ${}", maxBudget);
        log.info("╚══════════════════════════════════════════════╝");

        SearchBudgetTracker budget = new SearchBudgetTracker(maxBudget);

        // All 4 layers in parallel
        Future<List<SearchResult>> reviewFuture =
                executor.submit(() -> serperReviewLayer.search(destination, budget));
        Future<List<SearchResult>> redditFuture =
                executor.submit(() -> redditLayer.search(destination, budget));
        Future<List<SearchResult>> tavilyFuture =
                executor.submit(() -> tavilyLayer.search(destination, budget));
        Future<List<SearchResult>> serperFuture =
                executor.submit(() -> serperSearchLayer.search(destination, budget));

        List<SearchResult> allResults = new ArrayList<>();
        allResults.addAll(collectSafe(reviewFuture, "Serper Reviews", 60));
        allResults.addAll(collectSafe(redditFuture, "Reddit", 60));
        allResults.addAll(collectSafe(tavilyFuture, "Tavily", 60));
        allResults.addAll(collectSafe(serperFuture, "Serper+Extract", 60));

        // Dedup by URL, keep longest content
        List<SearchResult> deduped = allResults.stream()
                .collect(Collectors.toMap(
                        SearchResult::getUrl, r -> r,
                        (a, b) -> {
                            String ac = a.getContent() != null ? a.getContent() : "";
                            String bc = b.getContent() != null ? b.getContent() : "";
                            return ac.length() > bc.length() ? a : b;
                        }))
                .values().stream()
                .sorted(Comparator.comparingDouble(SearchResult::qualityScore).reversed())
                .toList();

        if (deduped.size() < minSources) {
            log.warn("⚠ Only {} sources (threshold: {})", deduped.size(), minSources);
        }

        Map<String, Long> breakdown = deduped.stream()
                .collect(Collectors.groupingBy(SearchResult::getSource, Collectors.counting()));

        log.info("╔══════════════════════════════════════════════╗");
        log.info("║  SEARCH COMPLETE: {}", destination);
        log.info("║  Total: {} unique sources", deduped.size());
        breakdown.forEach((src, cnt) -> log.info("║    {}: {}", src, cnt));
        log.info("║  {}", budget.summary());
        log.info("╚══════════════════════════════════════════════╝");

        return SearchBundle.builder()
                .destination(destination)
                .results(deduped)
                .totalSources(deduped.size())
                .budget(budget)
                .build();
    }

    private List<SearchResult> collectSafe(
            Future<List<SearchResult>> future, String name, int timeoutSec) {
        try {
            List<SearchResult> results = future.get(timeoutSec, TimeUnit.SECONDS);
            log.info("  ✓ {} — {} results", name, results.size());
            return results;
        } catch (TimeoutException e) {
            log.warn("  ✗ {} timed out after {}s", name, timeoutSec);
            future.cancel(true);
            return List.of();
        } catch (Exception e) {
            log.warn("  ✗ {} failed: {}", name, e.getMessage());
            return List.of();
        }
    }
}

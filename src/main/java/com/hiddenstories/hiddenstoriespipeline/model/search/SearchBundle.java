package com.hiddenstories.hiddenstoriespipeline.model.search;

import com.hiddenstories.hiddenstoriespipeline.service.search.SearchBudgetTracker;
import lombok.Builder;
import lombok.Data;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Data
@Builder
public class SearchBundle {
    private String destination;
    private List<SearchResult> results;
    private int totalSources;
    private SearchBudgetTracker budget;

    /**
     * Collect all unique image URLs returned by the search providers.
     * Preserves order (higher-quality results first); de-duplicates.
     */
    public List<String> collectImageUrls(int max) {
        if (results == null) return List.of();
        Set<String> dedup = new LinkedHashSet<>();
        List<SearchResult> sorted = results.stream()
                .sorted(Comparator.comparingDouble(SearchResult::qualityScore).reversed())
                .toList();
        for (SearchResult r : sorted) {
            if (r.getImageUrls() == null) continue;
            for (String url : r.getImageUrls()) {
                if (url != null && !url.isBlank()) {
                    dedup.add(url.trim());
                    if (dedup.size() >= max) return new ArrayList<>(dedup);
                }
            }
        }
        return new ArrayList<>(dedup);
    }

    /** Format all results for Claude, sorted by quality, truncated to maxChars */
    public String toPromptText(int maxChars) {
        // Sort by quality, best first
        List<SearchResult> sorted = results.stream()
                .sorted(Comparator.comparingDouble(SearchResult::qualityScore).reversed())
                .toList();

        StringBuilder sb = new StringBuilder();
        sb.append("=== SEARCH RESULTS FOR: ").append(destination)
                .append(" (").append(sorted.size()).append(" sources) ===\n\n");

        int charCount = sb.length();
        int included = 0;

        for (SearchResult r : sorted) {
            String entry = formatEntry(r, included + 1);
            if (charCount + entry.length() > maxChars) {
                sb.append("\n[... truncated, ").append(sorted.size() - included)
                        .append(" more sources omitted for token limit ...]\n");
                break;
            }
            sb.append(entry);
            charCount += entry.length();
            included++;
        }

        sb.append("\n=== END (").append(included).append("/")
                .append(sorted.size()).append(" sources included) ===\n");

        if (budget != null) {
            sb.append("Search cost: ").append(budget.summary()).append("\n");
        }

        return sb.toString();
    }

    private String formatEntry(SearchResult r, int index) {
        return String.format(
                "--- SOURCE %d [%s | %s | quality: %.1f] ---\nTitle: %s\nURL: %s\n%s\n\n",
                index, r.getSource(), r.getLanguage(), r.qualityScore(),
                r.getTitle(), r.getUrl(),
                r.getContent() != null ? r.getContent() : "(no content)");
    }
}

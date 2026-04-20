package com.hiddenstories.hiddenstoriespipeline.model.search;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class SearchResult {
    private String title;
    private String url;
    private String content;
    private String source;         // "google_maps", "reddit", "tavily", "serp", "article"
    private String query;
    private String language;       // "vi" or "en"
    private double relevanceScore; // 0.0 - 1.0
    @lombok.Singular private java.util.List<String> imageUrls; // real images returned by search provider

    /**
     * Estimated content quality for sorting
     */
    public double qualityScore() {
        double score = relevanceScore;
        // Boost first-person experiences
        if (source.equals("google_maps") || source.equals("reddit")) score += 0.15;
        // Boost longer content (more detail)
        if (content != null && content.length() > 500) score += 0.1;
        if (content != null && content.length() > 1500) score += 0.1;
        return Math.min(score, 1.0);
    }
}

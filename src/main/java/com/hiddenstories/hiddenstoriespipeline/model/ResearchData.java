package com.hiddenstories.hiddenstoriespipeline.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ResearchData {
    private String destination;
    private List<DarkAspect> aspects;
    private List<MediaAsset> mediaAssets; // real image/video URLs extracted from sources
    private String rawJson;               // full LLM response for reference

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DarkAspect {
        private String category;        // "scam", "environment", "exploitation"...
        private String title;
        private String description;
        private String specificIncident; // real event if available
        private List<String> sources;
        private int dramaScore;         // 1-10, how compelling this is
    }

    /**
     * Real-world media asset harvested from search results — e.g. a
     * news photo, a Wikipedia commons image, a documented YouTube clip.
     * These are prioritized by the video assembler before falling back
     * to generic stock footage.
     */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MediaAsset {
        private String url;        // direct URL to the image or video file
        private String type;       // "image" | "video"
        private String caption;    // short description for logging / credits
        private String sourceUrl;  // the article/page where it was found
        private String relatedAspect; // optional: title of the aspect it illustrates
    }
}

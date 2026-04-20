package com.hiddenstories.hiddenstoriespipeline.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Single config class for all search-related settings.
 * Every field maps to a YAML key under "search:".
 * Injected into services that need search config.
 */
@Data
@Component
@ConfigurationProperties(prefix = "search")
public class SearchConfig {

    private double maxPerEpisodeUsd;
    private int minSourcesThreshold;
    private int maxContentLength;

    private TavilyConfig tavily = new TavilyConfig();
    private SerperConfig serper = new SerperConfig();

    @Data
    public static class TavilyConfig {
        private int maxQueriesPerEpisode;
        private int extractMaxUrls;
        private double advancedCost;
        private double extractCost;
    }

    @Data
    public static class SerperConfig {
        private int maxQueriesPerEpisode;
        private double queryCost;
    }

}

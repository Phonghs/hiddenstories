package com.hiddenstories.hiddenstoriespipeline.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "episode-crawler")
public class EpisodeCrawlerConfig {

    private boolean enabled = true;
    private int maxImagesPerEpisode = 15;
    private int maxVideosPerEpisode = 5;
    private int clipSecondsFromImage = 6;
    private int requestTimeoutSec = 20;
}

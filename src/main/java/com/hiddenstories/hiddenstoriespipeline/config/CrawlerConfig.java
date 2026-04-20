package com.hiddenstories.hiddenstoriespipeline.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

@Data
@Component
@ConfigurationProperties(prefix = "stock-crawler")
public class CrawlerConfig {

    private boolean enabled = true;
    private String cron = "0 0 */6 * * *";
    private int targetPerCategory = 12;
    private int perRunLimit = 3;
    private int minDurationSec = 5;
    private int maxDurationSec = 25;
    /** category -> search query */
    private Map<String, String> categories = new LinkedHashMap<>();
}

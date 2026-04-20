package com.hiddenstories.hiddenstoriespipeline.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Data
@Component
@ConfigurationProperties(prefix = "youtube")
public class YouTubeConfig {

    private boolean enabled = false;
    private String credentialsFile = "./config/youtube_client_secret.json";
    private String tokensDir = "./config/youtube_tokens";
    /** "private" | "unlisted" | "public" */
    private String privacy = "private";
    private String categoryId = "27";
    private boolean madeForKids = false;
    private List<String> defaultTags = new ArrayList<>();
}

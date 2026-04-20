package com.hiddenstories.hiddenstoriespipeline.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "pipeline")
public class PipelineConfig {
    private String workspace;

    private Voice voice = new Voice();
    private Subtitle subtitle = new Subtitle();
    private Video video = new Video();
    private Content content = new Content();

    @Data
    public static class Voice {
        private double stability;
        private double similarityBoost;
        private double style;
        private double speed;
        private int speakingRateWpm;
    }

    @Data
    public static class Subtitle {
        private String whisperModel;
        private String whisperPath;
        private String primaryLang;
        private String secondaryLang;
        private String primaryColor;
        private String secondaryColor;
    }

    @Data
    public static class Video {
        private String ffmpegPath;
        private String resolution;
        private int fps;
        private double musicVolume;
    }

    @Data
    public static class Content {
        private int targetWords;
        private int targetDurationMinutes;
        private int vocabCount;
    }
}

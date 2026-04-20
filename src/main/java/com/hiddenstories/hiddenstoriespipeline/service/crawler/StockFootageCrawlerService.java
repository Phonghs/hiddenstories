package com.hiddenstories.hiddenstoriespipeline.service.crawler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hiddenstories.hiddenstoriespipeline.config.CrawlerConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Periodically tops up the global footage library by pulling stock videos
 * from Pexels + Pixabay whenever a category has fewer than the target count.
 *
 * Off by default if no API keys are configured — the service simply logs and skips.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockFootageCrawlerService {

    private final CrawlerConfig cfg;
    private final ObjectMapper mapper;

    @Qualifier("pexelsClient")
    private final WebClient pexelsClient;

    @Qualifier("pixabayClient")
    private final WebClient pixabayClient;

    @Qualifier("downloadClient")
    private final WebClient downloadClient;

    @Value("${assets.footage-dir}")
    private String footageDir;

    @Value("${api.pexels.key:}")
    private String pexelsKey;

    @Value("${api.pixabay.key:}")
    private String pixabayKey;

    /** Run on app startup (after a short delay) so a fresh install gets clips. */
    @Scheduled(initialDelay = 30_000L, fixedDelay = Long.MAX_VALUE)
    public void runOnStartup() {
        if (!cfg.isEnabled()) return;
        log.info("StockFootageCrawler: initial run on startup");
        crawlAllCategories();
    }

    /** Scheduled recurring run. */
    @Scheduled(cron = "${stock-crawler.cron:0 0 */6 * * *}")
    public void runScheduled() {
        if (!cfg.isEnabled()) return;
        log.info("StockFootageCrawler: scheduled run triggered");
        crawlAllCategories();
    }

    public void crawlAllCategories() {
        if (cfg.getCategories().isEmpty()) {
            log.warn("No crawler categories configured, skipping");
            return;
        }
        if (isBlank(pexelsKey) && isBlank(pixabayKey)) {
            log.warn("No Pexels or Pixabay API key configured — crawler cannot run");
            return;
        }

        for (Map.Entry<String, String> e : cfg.getCategories().entrySet()) {
            String category = e.getKey();
            String query = e.getValue();
            try {
                topUpCategory(category, query);
            } catch (Exception ex) {
                log.warn("Crawler failed for category {}: {}", category, ex.getMessage());
            }
        }
    }

    private void topUpCategory(String category, String query) throws IOException {
        Path dir = Path.of(footageDir, category);
        Files.createDirectories(dir);
        long existing = countClips(dir);
        int needed = (int) (cfg.getTargetPerCategory() - existing);
        if (needed <= 0) {
            log.debug("Category '{}' has {} clips (target {}), skipping",
                    category, existing, cfg.getTargetPerCategory());
            return;
        }
        int perProvider = Math.min(cfg.getPerRunLimit(), needed);
        log.info("Topping up '{}' — have {}, need {} more (per-provider cap {})",
                category, existing, needed, perProvider);

        int added = 0;
        if (!isBlank(pexelsKey)) {
            added += fetchPexels(query, dir, perProvider);
        }
        if (added < needed && !isBlank(pixabayKey)) {
            added += fetchPixabay(query, dir, Math.min(perProvider, needed - added));
        }
        log.info("Category '{}' — added {} clip(s)", category, added);
    }

    // ---------- Pexels ----------

    private int fetchPexels(String query, Path dir, int limit) {
        try {
            String body = pexelsClient.get()
                    .uri(uri -> uri.path("/videos/search")
                            .queryParam("query", query)
                            .queryParam("per_page", Math.max(5, limit * 2))
                            .queryParam("orientation", "landscape")
                            .queryParam("size", "medium")
                            .build())
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(20));
            if (body == null) return 0;
            JsonNode root = mapper.readTree(body);
            JsonNode videos = root.path("videos");
            int saved = 0;
            for (JsonNode v : videos) {
                if (saved >= limit) break;
                int dur = v.path("duration").asInt();
                if (!durationOk(dur)) continue;
                String videoUrl = pickBestPexelsFile(v.path("video_files"));
                if (videoUrl == null) continue;
                String filename = "pexels_" + v.path("id").asText("") + ".mp4";
                if (downloadIfAbsent(videoUrl, dir.resolve(filename))) {
                    saved++;
                }
            }
            return saved;
        } catch (Exception e) {
            log.warn("Pexels fetch failed for '{}': {}", query, e.getMessage());
            return 0;
        }
    }

    private String pickBestPexelsFile(JsonNode files) {
        String hdUrl = null;
        String sdUrl = null;
        for (JsonNode f : files) {
            String type = f.path("file_type").asText("");
            if (!type.contains("mp4")) continue;
            int w = f.path("width").asInt(0);
            String quality = f.path("quality").asText("");
            String url = f.path("link").asText(null);
            if (url == null) continue;
            if ("hd".equals(quality) && w >= 1280 && w <= 1920) {
                hdUrl = url;
            } else if (sdUrl == null) {
                sdUrl = url;
            }
        }
        return hdUrl != null ? hdUrl : sdUrl;
    }

    // ---------- Pixabay ----------

    private int fetchPixabay(String query, Path dir, int limit) {
        try {
            String body = pixabayClient.get()
                    .uri(uri -> uri.path("/videos/")
                            .queryParam("key", pixabayKey)
                            .queryParam("q", query)
                            .queryParam("per_page", Math.max(3, Math.min(50, limit * 2)))
                            .queryParam("video_type", "film")
                            .build())
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(20));
            if (body == null) return 0;
            JsonNode root = mapper.readTree(body);
            JsonNode hits = root.path("hits");
            int saved = 0;
            for (JsonNode h : hits) {
                if (saved >= limit) break;
                int dur = h.path("duration").asInt();
                if (!durationOk(dur)) continue;
                JsonNode videos = h.path("videos");
                String url = firstNonBlank(
                        videos.path("medium").path("url").asText(null),
                        videos.path("large").path("url").asText(null),
                        videos.path("small").path("url").asText(null));
                if (url == null) continue;
                String filename = "pixabay_" + h.path("id").asText("") + ".mp4";
                if (downloadIfAbsent(url, dir.resolve(filename))) {
                    saved++;
                }
            }
            return saved;
        } catch (Exception e) {
            log.warn("Pixabay fetch failed for '{}': {}", query, e.getMessage());
            return 0;
        }
    }

    // ---------- Download ----------

    private boolean downloadIfAbsent(String url, Path target) {
        if (Files.exists(target)) return false;
        Path tmp = target.resolveSibling(target.getFileName() + ".part");
        try {
            Files.deleteIfExists(tmp);
            Flux<DataBuffer> body = downloadClient.get()
                    .uri(URI.create(url))
                    .retrieve()
                    .bodyToFlux(DataBuffer.class);
            DataBufferUtils.write(body, tmp,
                            StandardOpenOption.CREATE, StandardOpenOption.WRITE)
                    .block(Duration.ofMinutes(5));
            if (!Files.exists(tmp) || Files.size(tmp) < 10_000) {
                Files.deleteIfExists(tmp);
                return false;
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            log.info("Downloaded {} ({} KB)", target.getFileName(), Files.size(target) / 1024);
            return true;
        } catch (Exception e) {
            log.warn("Download failed {} → {}: {}", url, target, e.getMessage());
            try { Files.deleteIfExists(tmp); } catch (IOException ignore) {}
            return false;
        }
    }

    // ---------- helpers ----------

    private long countClips(Path dir) {
        if (!Files.isDirectory(dir)) return 0;
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.toString().toLowerCase().matches(".*\\.(mp4|mov|avi|webm)$"))
                    .count();
        } catch (IOException e) {
            return 0;
        }
    }

    private boolean durationOk(int dur) {
        return dur >= cfg.getMinDurationSec() && dur <= cfg.getMaxDurationSec();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String firstNonBlank(String... v) {
        for (String s : v) if (!isBlank(s)) return s;
        return null;
    }
}

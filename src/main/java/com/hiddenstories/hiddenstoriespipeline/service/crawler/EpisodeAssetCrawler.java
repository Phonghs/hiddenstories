package com.hiddenstories.hiddenstoriespipeline.service.crawler;

import com.hiddenstories.hiddenstoriespipeline.config.EpisodeCrawlerConfig;
import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.ResearchData;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.zeroturnaround.exec.ProcessExecutor;
import org.zeroturnaround.exec.ProcessResult;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Downloads real-world media URLs found during research into the episode's
 * private asset folder, converting still images to short MP4 clips so they
 * slot into the same footage pipeline as stock video clips.
 *
 * Output: {episode.workDir}/assets/{name}.mp4
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EpisodeAssetCrawler {

    private final EpisodeCrawlerConfig cfg;
    private final PipelineConfig pipelineConfig;

    @Qualifier("downloadClient")
    private final WebClient downloadClient;

    private static final String IMAGE_EXTS = "jpg|jpeg|png|webp|gif";
    private static final String VIDEO_EXTS = "mp4|mov|webm";

    /**
     * Crawl every mediaAsset from the episode's research.
     * Safe to call repeatedly — skips anything already on disk.
     */
    public void crawl(Episode episode) {
        if (!cfg.isEnabled()) {
            log.debug("EpisodeAssetCrawler disabled, skipping");
            return;
        }
        ResearchData research = episode.getResearch();
        if (research == null || research.getMediaAssets() == null
                || research.getMediaAssets().isEmpty()) {
            log.info("No mediaAssets in research for {} — skipping episode crawl",
                    episode.getId());
            return;
        }

        Path assetDir = episode.getWorkDir().resolve("assets");
        try {
            Files.createDirectories(assetDir);
        } catch (IOException e) {
            log.error("Cannot create asset dir {}", assetDir, e);
            return;
        }

        int imgCount = 0, vidCount = 0;
        int idx = 0;
        for (ResearchData.MediaAsset a : research.getMediaAssets()) {
            if (imgCount >= cfg.getMaxImagesPerEpisode()
                    && vidCount >= cfg.getMaxVideosPerEpisode()) break;

            String type = inferType(a);
            if ("image".equals(type) && imgCount >= cfg.getMaxImagesPerEpisode()) continue;
            if ("video".equals(type) && vidCount >= cfg.getMaxVideosPerEpisode()) continue;

            idx++;
            try {
                boolean ok = downloadOne(a, type, assetDir, idx);
                if (ok) {
                    if ("image".equals(type)) imgCount++; else vidCount++;
                }
            } catch (Exception e) {
                log.warn("Asset download failed for {}: {}", a.getUrl(), e.getMessage());
            }
        }
        log.info("Episode {} assets crawled — {} image(s), {} video(s)",
                episode.getId(), imgCount, vidCount);
    }

    private boolean downloadOne(ResearchData.MediaAsset a, String type, Path assetDir, int idx)
            throws Exception {
        String base = String.format("research_%02d", idx);
        Path target = assetDir.resolve(base + ".mp4");
        if (Files.exists(target)) return false;

        // We no longer trust the URL extension or Claude's `type` field.
        // Download the URL to temp and let the Content-Type header tell us
        // what it actually is. This handles redirects, query strings, and
        // CDN URLs that don't include a file extension.
        String ext = extensionOf(a.getUrl(), "bin");
        Path tmp = assetDir.resolve(base + "_raw." + ext);
        try {
            DownloadMeta meta = downloadWithMeta(a.getUrl(), tmp);
            if (meta == null || meta.size() < 5_000) {
                return false;
            }

            boolean isVideo = looksLikeVideo(meta.contentType(), a.getUrl());
            boolean isImage = looksLikeImage(meta.contentType(), a.getUrl());

            if (isVideo) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                log.info("Asset #{} saved as video → {}", idx, target.getFileName());
                return true;
            }
            if (isImage) {
                if (!convertImageToClip(tmp, target)) return false;
                log.info("Asset #{} image → clip → {}", idx, target.getFileName());
                return true;
            }
            log.debug("Skipping asset #{} — unsupported content-type {} for {}",
                    idx, meta.contentType(), a.getUrl());
            return false;
        } finally {
            try { Files.deleteIfExists(tmp); } catch (IOException ignore) {}
        }
    }

    private record DownloadMeta(long size, String contentType) {}

    private DownloadMeta downloadWithMeta(String url, Path target) {
        Path tmpPart = target.resolveSibling(target.getFileName() + ".part");
        try {
            Files.deleteIfExists(tmpPart);
            Flux<DataBuffer> body = downloadClient.get()
                    .uri(URI.create(url))
                    .retrieve()
                    .bodyToFlux(DataBuffer.class);
            DataBufferUtils.write(body, tmpPart,
                            StandardOpenOption.CREATE, StandardOpenOption.WRITE)
                    .block(Duration.ofSeconds(cfg.getRequestTimeoutSec()));
            if (!Files.exists(tmpPart) || Files.size(tmpPart) < 5_000) {
                Files.deleteIfExists(tmpPart);
                return null;
            }
            Files.move(tmpPart, target, StandardCopyOption.REPLACE_EXISTING);
            return new DownloadMeta(Files.size(target), probeContentType(target));
        } catch (Exception e) {
            log.debug("Download failed {}: {}", url, e.getMessage());
            try { Files.deleteIfExists(tmpPart); } catch (IOException ignore) {}
            return null;
        }
    }

    /** Sniff content type from first bytes — more reliable than URL extension. */
    private String probeContentType(Path file) {
        try {
            String guess = Files.probeContentType(file);
            if (guess != null) return guess;
        } catch (IOException ignored) {}
        // Magic-number sniff as last resort
        try (var in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(12);
            if (head.length >= 4) {
                if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) return "image/jpeg";
                if (head[0] == (byte) 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G')
                    return "image/png";
                if (head[0] == 'G' && head[1] == 'I' && head[2] == 'F') return "image/gif";
                if (head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F')
                    return "image/webp";
                if (head.length >= 8 && head[4] == 'f' && head[5] == 't' && head[6] == 'y'
                        && head[7] == 'p') return "video/mp4";
            }
        } catch (IOException ignored) {}
        return "";
    }

    private boolean looksLikeImage(String contentType, String url) {
        if (contentType != null && contentType.startsWith("image/")) return true;
        String ext = extensionOf(url, "").toLowerCase(Locale.ROOT);
        return ext.matches(IMAGE_EXTS);
    }

    private boolean looksLikeVideo(String contentType, String url) {
        if (contentType != null && contentType.startsWith("video/")) return true;
        String ext = extensionOf(url, "").toLowerCase(Locale.ROOT);
        return ext.matches(VIDEO_EXTS);
    }

    /** Convert a still image into a short 1920x1080 MP4 clip. */
    private boolean convertImageToClip(Path image, Path outputMp4) {
        String ffmpeg = pipelineConfig.getVideo().getFfmpegPath();
        int seconds = cfg.getClipSecondsFromImage();
        List<String> cmd = List.of(
                ffmpeg,
                "-loop", "1",
                "-i", image.toString(),
                "-t", String.valueOf(seconds),
                "-vf",
                "scale=1920:1080:force_original_aspect_ratio=decrease,"
                        + "pad=1920:1080:(ow-iw)/2:(oh-ih)/2:color=black,"
                        + "format=yuv420p",
                "-c:v", "libx264",
                "-preset", "medium",
                "-crf", "22",
                "-r", "30",
                "-y",
                outputMp4.toString()
        );
        try {
            ProcessResult r = new ProcessExecutor()
                    .command(cmd)
                    .timeout(2, TimeUnit.MINUTES)
                    .readOutput(true)
                    .redirectErrorStream(true)
                    .execute();
            if (r.getExitValue() != 0) {
                log.warn("ffmpeg image→clip failed for {} (exit {}):\n{}",
                        image.getFileName(), r.getExitValue(),
                        tail(r.outputUTF8(), 600));
                return false;
            }
            return Files.exists(outputMp4) && Files.size(outputMp4) > 10_000;
        } catch (Exception e) {
            log.warn("ffmpeg invocation failed: {}", e.getMessage());
            return false;
        }
    }

    private String inferType(ResearchData.MediaAsset a) {
        String declared = a.getType() == null ? "" : a.getType().toLowerCase(Locale.ROOT);
        if (declared.equals("image") || declared.equals("video")) return declared;
        String ext = extensionOf(a.getUrl(), "");
        if (ext.matches(IMAGE_EXTS)) return "image";
        if (ext.matches(VIDEO_EXTS)) return "video";
        return null;
    }

    private static String extensionOf(String url, String fallback) {
        if (url == null) return fallback;
        String clean = url.split("\\?")[0].split("#")[0];
        int dot = clean.lastIndexOf('.');
        if (dot < 0 || dot == clean.length() - 1) return fallback;
        String ext = clean.substring(dot + 1).toLowerCase(Locale.ROOT);
        return ext.length() > 5 ? fallback : ext;
    }

    private static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }
}

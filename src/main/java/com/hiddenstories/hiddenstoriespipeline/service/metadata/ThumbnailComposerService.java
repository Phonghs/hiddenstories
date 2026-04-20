package com.hiddenstories.hiddenstoriespipeline.service.metadata;

import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.zeroturnaround.exec.ProcessExecutor;
import org.zeroturnaround.exec.ProcessResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Composes a 1280x720 PNG thumbnail entirely with FFmpeg — no cloud calls,
 * no paid APIs, no ImageMagick dependency.
 *
 * Layout (dark-moody "Unpacked Frame"):
 *   - Hero image: cover-scaled to 1280x720, darkened + desaturated
 *   - Bottom-half dark gradient block for text readability
 *   - EN hook: ALL CAPS, big, white with rust-red stroke, centered
 *   - VI subtext: cream color, small, centered under EN hook
 *   - Brand mark: "TRAVEL UNPACKED" top-left, subtle
 *   - Accent bar: 10px rust-red at very bottom edge
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ThumbnailComposerService {

    private final PipelineConfig config;

    @Value("${assets.fonts-dir}")
    private String fontsDir;

    private static final int W = 1280;
    private static final int H = 720;
    private static final int EN_FONT_SIZE = 130;
    private static final int VI_FONT_SIZE = 44;
    private static final int BRAND_FONT_SIZE = 24;
    /** Bright red accent, matches brand palette. */
    private static final String RED = "#C14A3A";
    /** Cream for secondary text. */
    private static final String CREAM = "#F0E6D2";

    public Path compose(Episode episode) {
        log.info("=== STEP 7b: Composing thumbnail for {} ===", episode.getAlias());

        Path workDir = episode.getWorkDir();
        Path output = workDir.resolve("thumbnail.png");
        String ffmpeg = config.getVideo().getFfmpegPath();

        try {
            Path hero = resolveHeroImage(episode, ffmpeg);
            if (hero == null) {
                log.warn("No source image for thumbnail — skipping compose for {}",
                        episode.getId());
                return null;
            }

            FontFiles fonts = resolveFonts();
            String hookEn = safe(episode.getThumbnailHookEn(), "UNPACKED").toUpperCase(Locale.ROOT);
            String hookVi = safe(episode.getThumbnailHookVi(), "");
            String filter = buildFilter(fonts, hookEn, hookVi);

            List<String> cmd = List.of(
                    ffmpeg,
                    "-i", hero.toString(),
                    "-vf", filter,
                    "-frames:v", "1",
                    "-y",
                    output.toString()
            );

            ProcessResult r = new ProcessExecutor()
                    .command(cmd)
                    .timeout(2, TimeUnit.MINUTES)
                    .readOutput(true)
                    .redirectErrorStream(true)
                    .execute();

            if (r.getExitValue() != 0) {
                log.error("Thumbnail compose failed (exit {}):\n{}",
                        r.getExitValue(), tail(r.outputUTF8(), 800));
                return null;
            }
            log.info("Thumbnail → {} ({} KB)",
                    output, Files.size(output) / 1024);
            episode.setThumbnail(output);
            return output;

        } catch (Exception e) {
            log.error("Thumbnail compose errored", e);
            return null;
        }
    }

    // ---------- hero image selection ----------

    /**
     * Priority cascade:
     *   1. research-sourced image (workDir/assets/research_*.mp4 → extract keyframe)
     *   2. first normalized segment (workDir/_segments/seg_000.mp4 → extract keyframe)
     *   3. any mp4 under workDir/assets/ or workDir/_segments/
     *   Returns null if nothing usable.
     */
    private Path resolveHeroImage(Episode episode, String ffmpeg) throws IOException {
        Path workDir = episode.getWorkDir();
        Path cached = workDir.resolve("thumbnail_source.jpg");
        if (Files.exists(cached) && Files.size(cached) > 5_000) return cached;

        Path sourceClip = pickSourceClip(workDir);
        if (sourceClip == null) return null;

        if (!extractKeyframe(sourceClip, cached, ffmpeg)) return null;
        return cached;
    }

    private Path pickSourceClip(Path workDir) {
        // research assets preferred — they're real-world images-turned-clips
        Path researchClip = firstMatch(workDir.resolve("assets"), "research_");
        if (researchClip != null) return researchClip;

        // first normalized segment
        Path seg0 = workDir.resolve("_segments").resolve("seg_000.mp4");
        if (Files.isRegularFile(seg0)) return seg0;

        // anything reasonable
        Path anyAsset = firstMatch(workDir.resolve("assets"), "");
        if (anyAsset != null) return anyAsset;
        return firstMatch(workDir.resolve("_segments"), "");
    }

    private Path firstMatch(Path dir, String prefix) {
        if (!Files.isDirectory(dir)) return null;
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".mp4"))
                    .filter(p -> prefix.isEmpty() || p.getFileName().toString().startsWith(prefix))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private boolean extractKeyframe(Path src, Path dst, String ffmpeg) {
        List<String> cmd = List.of(
                ffmpeg,
                "-ss", "2",
                "-i", src.toString(),
                "-frames:v", "1",
                "-q:v", "2",
                "-y",
                dst.toString()
        );
        try {
            ProcessResult r = new ProcessExecutor()
                    .command(cmd)
                    .timeout(30, TimeUnit.SECONDS)
                    .readOutput(true)
                    .redirectErrorStream(true)
                    .execute();
            return r.getExitValue() == 0 && Files.exists(dst) && Files.size(dst) > 5_000;
        } catch (Exception e) {
            log.warn("Keyframe extract failed for {}: {}", src.getFileName(), e.getMessage());
            return false;
        }
    }

    // ---------- filter construction ----------

    private String buildFilter(FontFiles fonts, String hookEn, String hookVi) {
        List<String> parts = new ArrayList<>();
        parts.add(String.format(Locale.ROOT,
                "scale=%d:%d:force_original_aspect_ratio=increase,crop=%d:%d", W, H, W, H));
        parts.add("eq=brightness=-0.20:saturation=0.55:contrast=1.10");
        // Dark gradient block covering bottom half to improve text contrast
        parts.add(String.format(Locale.ROOT,
                "drawbox=x=0:y=%d:w=%d:h=%d:color=black@0.55:t=fill", H / 2, W, H / 2));
        // Subtle top vignette for depth
        parts.add(String.format(Locale.ROOT,
                "drawbox=x=0:y=0:w=%d:h=90:color=black@0.35:t=fill", W));
        // Accent bar at the very bottom
        parts.add(String.format(Locale.ROOT,
                "drawbox=x=0:y=%d:w=%d:h=8:color=%s:t=fill", H - 8, W, RED));

        parts.add(drawText(fonts.display, hookEn, EN_FONT_SIZE, "white", RED, 6,
                "(w-text_w)/2", String.valueOf(H / 2 + 40)));
        if (!hookVi.isBlank()) {
            parts.add(drawText(fonts.body, hookVi, VI_FONT_SIZE, CREAM, null, 0,
                    "(w-text_w)/2", String.valueOf(H / 2 + 40 + EN_FONT_SIZE + 20)));
        }
        // Brand stamp top-left
        parts.add(drawText(fonts.body, "TRAVEL UNPACKED", BRAND_FONT_SIZE,
                "white@0.75", null, 0, "30", "30"));

        return String.join(",", parts);
    }

    private String drawText(String fontFile, String text, int size,
                            String color, String borderColor, int borderW,
                            String x, String y) {
        StringBuilder sb = new StringBuilder("drawtext=");
        if (fontFile != null) sb.append("fontfile='").append(escapeFontPath(fontFile)).append("':");
        sb.append("text='").append(escapeText(text)).append("':");
        sb.append("fontsize=").append(size).append(":");
        sb.append("fontcolor=").append(color).append(":");
        if (borderColor != null && borderW > 0) {
            sb.append("bordercolor=").append(borderColor).append(":");
            sb.append("borderw=").append(borderW).append(":");
        }
        sb.append("x=").append(x).append(":y=").append(y);
        return sb.toString();
    }

    private static String escapeText(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace(":", "\\:")
                .replace("'", "\\\\'")
                .replace(",", "\\,");
    }

    private static String escapeFontPath(String path) {
        // FFmpeg Windows path: forward slashes + escaped colon
        return path.replace("\\", "/").replace(":", "\\:");
    }

    // ---------- font resolution ----------

    private record FontFiles(String display, String body) {}

    private FontFiles resolveFonts() {
        Path dir = Path.of(fontsDir);
        String display = findFont(dir,
                // legacy naming
                "PlayfairDisplay-Bold.ttf", "Playfair-Bold.ttf",
                // Google Fonts opsz variants (larger = better for big display text)
                "PlayfairDisplay_144pt-Bold.ttf", "PlayfairDisplay_72pt-Bold.ttf",
                "PlayfairDisplay_36pt-Bold.ttf",
                // alternates
                "DMSerifDisplay-Regular.ttf", "Cormorant-Bold.ttf",
                "Anton-Regular.ttf");
        String body = findFont(dir,
                // legacy naming
                "Inter-Bold.ttf", "Inter-Regular.ttf",
                // Google Fonts opsz variants (28pt preferred — covers 40-50pt display fine)
                "Inter_28pt-Bold.ttf", "Inter_24pt-Bold.ttf", "Inter_18pt-Bold.ttf",
                "Inter_28pt-Regular.ttf", "Inter_24pt-Regular.ttf",
                // alternates
                "Roboto-Bold.ttf", "Roboto-Regular.ttf");
        if (display == null) {
            log.warn("No display font in {} — using FFmpeg default (may mangle Vietnamese diacritics)", fontsDir);
        }
        return new FontFiles(display, body != null ? body : display);
    }

    private String findFont(Path dir, String... candidates) {
        if (!Files.isDirectory(dir)) return null;
        for (String name : candidates) {
            Path p = dir.resolve(name);
            if (Files.isRegularFile(p)) return p.toAbsolutePath().toString();
        }
        // fallback: any .ttf in the dir
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.toString().toLowerCase().endsWith(".ttf"))
                    .findFirst().map(p -> p.toAbsolutePath().toString()).orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    // ---------- misc ----------

    private static String safe(String s, String fallback) {
        return (s == null || s.isBlank()) ? fallback : s;
    }

    private static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }
}

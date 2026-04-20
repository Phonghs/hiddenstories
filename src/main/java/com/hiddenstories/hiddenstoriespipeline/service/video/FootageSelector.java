package com.hiddenstories.hiddenstoriespipeline.service.video;

import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Assigns footage clips to sections of the script.
 *
 * Previously used an LLM call to classify segments; now uses keyword matching
 * — deterministic, free, <10ms, and produces equivalent results because:
 *  - only ~7 footage categories exist
 *  - clip pick within a category is already random
 *
 * Per-episode crawled assets (in {workDir}/assets/) are preferred over the
 * global footage library.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FootageSelector {

    @Value("${assets.footage-dir}")
    private String footageDir;

    private static final String VIDEO_REGEX = ".*\\.(mp4|mov|avi|webm)$";
    private static final Random RNG = new Random();

    /** Approx seconds per footage segment — one clip roughly covers this window. */
    private static final int TARGET_SEGMENT_SEC = 18;
    private static final int MIN_SEGMENTS = 10;
    private static final int MAX_SEGMENTS = 25;

    /** category -> lowercase keywords that signal that category. */
    private static final Map<String, List<String>> CATEGORY_KEYWORDS = Map.of(
            "beach",     List.of("beach", "ocean", "sea", "shore", "coast", "sand", "wave", "island", "lagoon"),
            "city",      List.of("city", "urban", "street", "building", "downtown", "skyline", "traffic", "road"),
            "crowd",     List.of("crowd", "people", "tourist", "visitor", "market", "festival", "gather", "queue"),
            "nature",    List.of("forest", "mountain", "jungle", "river", "nature", "tree", "wildlife", "waterfall", "valley", "lake"),
            "nightlife", List.of("night", "bar", "club", "neon", "dark", "late", "evening", "lantern", "rooftop"),
            "temple",    List.of("temple", "pagoda", "shrine", "monastery", "ruin", "ancient", "sacred", "buddha", "statue", "colonial", "war", "memorial")
    );

    /** Cap how many times a single episode-specific asset can appear in one video. */
    private static final int MAX_EPISODE_CLIP_USAGE = 2;

    public List<FootageSegment> selectFootage(Episode episode, String scriptText, int totalDurationSec) {
        Path episodeAssetDir = episode != null && episode.getWorkDir() != null
                ? episode.getWorkDir().resolve("assets")
                : null;

        List<String> chunks = chunkScript(scriptText, totalDurationSec);
        int perSegment = Math.max(5, totalDurationSec / chunks.size());

        // Usage tracker — episode assets are precious (only a handful), stock
        // clips are plentiful. Track both but only cap the episode ones.
        java.util.Map<Path, Integer> usageCount = new java.util.HashMap<>();
        Path lastPicked = null;

        // Pre-list episode flat assets in shuffled order for fair rotation
        List<Path> episodePool = listClipsShuffled(episodeAssetDir);
        int epPoolCursor = 0;

        List<FootageSegment> segments = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = chunks.get(i);
            String category = classify(chunk);

            Path clip = pickDistributed(category, episodePool, episodeAssetDir,
                    usageCount, lastPicked);
            if (clip == null) continue;
            usageCount.merge(clip, 1, Integer::sum);
            lastPicked = clip;
            epPoolCursor++;

            int duration = (i == chunks.size() - 1)
                    ? totalDurationSec - perSegment * (chunks.size() - 1)
                    : perSegment;
            String label = chunk.length() > 60 ? chunk.substring(0, 57) + "..." : chunk;
            segments.add(new FootageSegment(label, category, clip, Math.max(3, duration)));
        }

        if (segments.isEmpty()) {
            Path fallback = randomClipIn(Path.of(footageDir, "generic"));
            if (fallback == null) fallback = pickFromAnyCategory();
            if (fallback == null) {
                throw new RuntimeException(
                        "No usable footage found anywhere under " + footageDir);
            }
            segments.add(new FootageSegment("full", "generic", fallback, totalDurationSec));
        }

        long epUsed = segments.stream()
                .map(FootageSegment::filePath)
                .distinct()
                .filter(p -> episodeAssetDir != null && p.startsWith(episodeAssetDir))
                .count();
        long stockUsed = segments.stream()
                .map(FootageSegment::filePath)
                .distinct()
                .filter(p -> !(episodeAssetDir != null && p.startsWith(episodeAssetDir)))
                .count();
        log.info("Footage plan: {} segments → {} unique episode clips + {} unique stock clips "
                        + "({} distinct categories)",
                segments.size(), epUsed, stockUsed,
                segments.stream().map(FootageSegment::category).distinct().count());
        return segments;
    }

    /**
     * Pick a clip honoring the distribution policy:
     *  1. Prefer an episode asset (from workDir/assets/) that hasn't hit the
     *     per-video cap and isn't the clip we JUST used (avoid back-to-back).
     *  2. Fall back to a stock clip in the right category that we haven't
     *     used yet — fresh visual per segment.
     *  3. Fall back to a stock clip in the right category (even if reused).
     *  4. Last resort: any non-empty folder.
     */
    private Path pickDistributed(String category, List<Path> episodePool,
                                 Path episodeAssetDir,
                                 java.util.Map<Path, Integer> usageCount,
                                 Path lastPicked) {
        // Step 1 — episode asset with usage budget
        if (!episodePool.isEmpty()) {
            // Rotate through the pool in shuffled order, re-shuffle when exhausted
            List<Path> rotated = new ArrayList<>(episodePool);
            Collections.shuffle(rotated, RNG);
            for (Path p : rotated) {
                int used = usageCount.getOrDefault(p, 0);
                if (used < MAX_EPISODE_CLIP_USAGE && !p.equals(lastPicked)) {
                    return p;
                }
            }
        }

        // Step 2 — fresh stock clip in category
        Path freshCategoryClip = randomClipIn(Path.of(footageDir, category),
                p -> !usageCount.containsKey(p) && !p.equals(lastPicked));
        if (freshCategoryClip != null) return freshCategoryClip;

        // Step 3 — any category clip (may be reused)
        Path anyCategoryClip = randomClipIn(Path.of(footageDir, category),
                p -> !p.equals(lastPicked));
        if (anyCategoryClip != null) return anyCategoryClip;

        // Step 4 — anywhere under footageDir
        Path anywhere = pickFromAnyCategory();
        return anywhere != null ? anywhere : randomClipIn(Path.of(footageDir, category));
    }

    private List<Path> listClipsShuffled(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> clips = new ArrayList<>(files
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().toLowerCase().matches(VIDEO_REGEX))
                    .toList());
            Collections.shuffle(clips, RNG);
            return clips;
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Backwards-compatible overload (no episode context). */
    public List<FootageSegment> selectFootage(String scriptText, int totalDurationSec) {
        return selectFootage(null, scriptText, totalDurationSec);
    }

    // ---------- chunking ----------

    /**
     * Break script into ~N chunks sized so each chunk maps to one footage clip
     * of roughly TARGET_SEGMENT_SEC seconds.
     */
    private List<String> chunkScript(String script, int totalDurationSec) {
        int target = Math.max(MIN_SEGMENTS,
                Math.min(MAX_SEGMENTS, totalDurationSec / TARGET_SEGMENT_SEC));

        // Prefer paragraph breaks; fall back to sentence splitting if too few.
        String[] paragraphs = script.split("\\n\\s*\\n+");
        List<String> units = new ArrayList<>();
        for (String p : paragraphs) {
            String t = p.trim();
            if (!t.isEmpty()) units.add(t);
        }
        if (units.size() < target) {
            units = new ArrayList<>();
            for (String sent : script.split("(?<=[.!?])\\s+")) {
                String t = sent.trim();
                if (!t.isEmpty()) units.add(t);
            }
        }

        if (units.isEmpty()) return List.of(script);
        if (units.size() <= target) return units;

        // Merge adjacent units into `target` bins of roughly equal length.
        int per = (int) Math.ceil(units.size() / (double) target);
        List<String> merged = new ArrayList<>(target);
        StringBuilder cur = new StringBuilder();
        int count = 0;
        for (String u : units) {
            if (cur.length() > 0) cur.append(' ');
            cur.append(u);
            count++;
            if (count >= per) {
                merged.add(cur.toString());
                cur.setLength(0);
                count = 0;
            }
        }
        if (cur.length() > 0) merged.add(cur.toString());
        return merged;
    }

    // ---------- classification ----------

    private String classify(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        String best = "generic";
        int bestScore = 0;
        for (Map.Entry<String, List<String>> e : CATEGORY_KEYWORDS.entrySet()) {
            int score = 0;
            for (String kw : e.getValue()) {
                int idx = 0;
                while ((idx = lower.indexOf(kw, idx)) != -1) {
                    score++;
                    idx += kw.length();
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = e.getKey();
            }
        }
        return best;
    }

    // ---------- clip picking ----------

    private Path pickFromAnyCategory() {
        Path root = Path.of(footageDir);
        if (!Files.isDirectory(root)) return null;
        try (Stream<Path> dirs = Files.list(root)) {
            List<Path> cats = dirs.filter(Files::isDirectory).toList();
            List<Path> shuffled = new ArrayList<>(cats);
            Collections.shuffle(shuffled, RNG);
            for (Path c : shuffled) {
                Path p = randomClipIn(c);
                if (p != null) return p;
            }
        } catch (IOException e) {
            log.error("Failed scanning {}", root, e);
        }
        return null;
    }

    private Path randomClipIn(Path dir) {
        return randomClipIn(dir, null);
    }

    private Path randomClipIn(Path dir, java.util.function.Predicate<Path> filter) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> clips = new ArrayList<>(files
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().toLowerCase().matches(VIDEO_REGEX))
                    .filter(p -> filter == null || filter.test(p))
                    .toList());
            if (clips.isEmpty()) return null;
            return clips.get(RNG.nextInt(clips.size()));
        } catch (IOException e) {
            log.warn("Failed listing clips in {}", dir, e);
            return null;
        }
    }

    public record FootageSegment(
            String section, String category, Path filePath, int durationSec) {}
}

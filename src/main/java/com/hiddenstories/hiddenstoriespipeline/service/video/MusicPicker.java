package com.hiddenstories.hiddenstoriespipeline.service.video;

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
 * Picks a background music track based on the dominant mood of the script.
 *
 * Layout expected:
 *   assets/music/
 *     ├── tension/      suspense, climax, danger
 *     ├── mystery/      hidden, unknown, secret
 *     ├── reflective/   sad, lost, memorial, historical
 *     ├── dramatic/     reveal, scandal, shock
 *     ├── ambient/      neutral build-up, wandering
 *     └── *.mp3         (flat files = legacy fallback, used if no subfolder matches)
 */
@Slf4j
@Service
public class MusicPicker {

    @Value("${assets.music-dir}")
    private String musicDir;

    private static final Random RNG = new Random();
    private static final String AUDIO_REGEX = ".*\\.(mp3|wav|m4a|flac|ogg)$";

    /** Mood → keyword list. Ordered from most specific to most generic. */
    private static final Map<String, List<String>> MOOD_KEYWORDS = new LinkedHashMap<>();
    static {
        MOOD_KEYWORDS.put("tension", List.of(
                "danger", "risk", "violence", "attack", "crime", "threat", "killed",
                "died", "death", "murder", "blood", "fire", "explosion", "escape",
                "fear", "terror", "climax", "crisis"));
        MOOD_KEYWORDS.put("mystery", List.of(
                "mystery", "hidden", "secret", "unknown", "strange", "unexplained",
                "disappear", "vanish", "legend", "rumor", "whisper", "ghost",
                "haunted", "curse", "forbidden"));
        MOOD_KEYWORDS.put("reflective", List.of(
                "history", "memory", "past", "lost", "forgotten", "memorial", "war",
                "colonial", "ancient", "ruin", "generation", "ancestor", "tragedy",
                "loss", "abandoned"));
        MOOD_KEYWORDS.put("dramatic", List.of(
                "scandal", "expose", "cover up", "corruption", "truth", "reveal",
                "shocking", "betrayed", "lie", "deception", "trap", "scheme"));
        MOOD_KEYWORDS.put("ambient", List.of(
                "journey", "explore", "travel", "walk", "discover", "adventure",
                "sunrise", "landscape", "peaceful"));
    }

    /**
     * Pick a track that fits the script's dominant mood.
     * Returns null if no music files exist anywhere.
     */
    public Path pickFor(String scriptText) {
        String mood = classifyMood(scriptText);
        log.info("Music mood for this episode → {}", mood);

        Path track = randomIn(Path.of(musicDir, mood));
        if (track != null) return track;

        // fallback 1: try other moods in priority order
        for (String other : MOOD_KEYWORDS.keySet()) {
            if (other.equals(mood)) continue;
            track = randomIn(Path.of(musicDir, other));
            if (track != null) {
                log.info("No '{}' music available, using '{}' track", mood, other);
                return track;
            }
        }

        // fallback 2: flat files directly under music-dir (legacy layout)
        track = randomIn(Path.of(musicDir));
        if (track != null) {
            log.info("Using flat music-dir fallback");
            return track;
        }
        return null;
    }

    public String classifyMood(String scriptText) {
        if (scriptText == null || scriptText.isBlank()) return "ambient";
        String lower = scriptText.toLowerCase(Locale.ROOT);
        String best = "ambient";
        int bestScore = 0;
        for (Map.Entry<String, List<String>> e : MOOD_KEYWORDS.entrySet()) {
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

    private Path randomIn(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> tracks = new ArrayList<>(files
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().toLowerCase().matches(AUDIO_REGEX))
                    .toList());
            if (tracks.isEmpty()) return null;
            Collections.shuffle(tracks, RNG);
            return tracks.get(0);
        } catch (IOException e) {
            log.warn("Failed listing music dir {}: {}", dir, e.getMessage());
            return null;
        }
    }
}

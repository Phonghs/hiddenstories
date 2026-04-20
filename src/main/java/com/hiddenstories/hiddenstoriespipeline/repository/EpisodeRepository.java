package com.hiddenstories.hiddenstoriespipeline.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.PipelineStatus;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * File-based episode persistence.
 *
 * Each episode is stored as:
 *   workspace/EP001_baleena/
 *     ├── episode.json        ← metadata + status (this file)
 *     ├── research.json       ← raw research data
 *     ├── script_raw.txt      ← script before review
 *     ├── script_reviewed.txt ← script after review + alias
 *     ├── script_ssml.txt     ← SSML for ElevenLabs
 *     ├── vocab.json          ← key vocabulary
 *     ├── review_flags.json   ← flagged issues
 *     ├── audio.mp3
 *     ├── subtitle_en.srt
 *     ├── subtitle_vi.srt
 *     ├── subtitle_dual.ass
 *     ├── video_final.mp4
 *     └── thumbnail.png
 *
 * On startup, scans workspace and reloads all episodes.
 * No in-memory state that can't be rebuilt from disk.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class EpisodeRepository {

    private final PipelineConfig config;

    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private static final String META_FILE = "episode.json";

    @PostConstruct
    public void init() {
        try {
            Files.createDirectories(Path.of(config.getWorkspace()));
            int count = findAll().size();
            log.info("Episode repository initialized — {} existing episodes found", count);
        } catch (IOException e) {
            log.error("Failed to init workspace", e);
        }
    }

    // =============================================
    // CRUD
    // =============================================

    /** Save episode metadata to disk */
    public void save(Episode episode) {
        try {
            Path workDir = episode.getWorkDir();
            Files.createDirectories(workDir);

            Path metaFile = workDir.resolve(META_FILE);
            mapper.writeValue(metaFile.toFile(), episode);

            log.debug("Saved episode {} → {}", episode.getId(), metaFile);
        } catch (IOException e) {
            log.error("Failed to save episode {}", episode.getId(), e);
            throw new RuntimeException("Episode save failed", e);
        }
    }

    /** Load episode by ID — scans workspace folders */
    public Optional<Episode> findById(String episodeId) {
        try (Stream<Path> dirs = Files.list(Path.of(config.getWorkspace()))) {
            return dirs
                    .filter(Files::isDirectory)
                    .filter(d -> d.getFileName().toString().startsWith(episodeId + "_"))
                    .findFirst()
                    .flatMap(this::loadFromDir);
        } catch (IOException e) {
            log.error("Failed to find episode {}", episodeId, e);
            return Optional.empty();
        }
    }

    /** Load all episodes from workspace */
    public List<Episode> findAll() {
        try (Stream<Path> dirs = Files.list(Path.of(config.getWorkspace()))) {
            return dirs
                    .filter(Files::isDirectory)
                    .map(this::loadFromDir)
                    .filter(Optional::isPresent)
                    .map(Optional::get)
                    .sorted(Comparator.comparing(Episode::getId))
                    .toList();
        } catch (IOException e) {
            log.error("Failed to list episodes", e);
            return List.of();
        }
    }

    /** Find all completed episodes */
    public List<Episode> findByStatus(PipelineStatus status) {
        return findAll().stream()
                .filter(ep -> ep.getStatus() == status)
                .toList();
    }

    /** Get the next episode ID: EP001, EP002, EP003... */
    public String nextEpisodeId() {
        List<Episode> all = findAll();
        if (all.isEmpty()) return "EP001";

        int maxNum = all.stream()
                .map(ep -> ep.getId().replaceAll("\\D", ""))
                .mapToInt(Integer::parseInt)
                .max().orElse(0);

        return String.format("EP%03d", maxNum + 1);
    }

    // =============================================
    // Artifact file helpers
    // =============================================

    /** Save a text artifact to episode's work dir */
    public void saveArtifact(Episode episode, String filename, String content) {
        try {
            Path file = episode.getWorkDir().resolve(filename);
            Files.writeString(file, content);
            log.debug("Saved artifact {} → {}", filename, file);
        } catch (IOException e) {
            log.error("Failed to save artifact {} for {}", filename, episode.getId(), e);
        }
    }

    /** Read a text artifact from episode's work dir */
    public Optional<String> loadArtifact(Episode episode, String filename) {
        try {
            Path file = episode.getWorkDir().resolve(filename);
            if (Files.exists(file)) {
                return Optional.of(Files.readString(file));
            }
            return Optional.empty();
        } catch (IOException e) {
            log.error("Failed to load artifact {}", filename, e);
            return Optional.empty();
        }
    }

    /** Check if an artifact file exists */
    public boolean artifactExists(Episode episode, String filename) {
        return Files.exists(episode.getWorkDir().resolve(filename));
    }

    // =============================================
    // Internal
    // =============================================

    private Optional<Episode> loadFromDir(Path dir) {
        Path metaFile = dir.resolve(META_FILE);
        if (!Files.exists(metaFile)) return Optional.empty();

        try {
            Episode ep = mapper.readValue(metaFile.toFile(), Episode.class);
            // Ensure workDir is correct (in case workspace moved)
            ep.setWorkDir(dir);
            return Optional.of(ep);
        } catch (IOException e) {
            log.warn("Failed to load episode from {}", dir, e);
            return Optional.empty();
        }
    }
}

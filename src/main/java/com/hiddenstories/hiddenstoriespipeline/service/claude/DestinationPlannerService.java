package com.hiddenstories.hiddenstoriespipeline.service.claude;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Manages the topic bank — a list of destinations to cover.
 *
 * Persisted to: config/topic_bank.json
 *
 * Can auto-generate new topics using Claude when bank runs low.
 * Tracks which destinations have been used to avoid repeats.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DestinationPlannerService {

    private final ClaudeClient claude;
    private final EpisodeRepository episodeRepo;
    private final ObjectMapper mapper;

    @Value("${assets.topic-bank:./config/topic_bank.json}")
    private String topicBankPath;

    private List<TopicEntry> topicBank = new ArrayList<>();

    @Data
    public static class TopicEntry {
        private String destination;
        private String region;         // "Southeast Asia", "Europe", etc.
        private int estimatedDrama;    // 1-10
        private String hook;           // one-line teaser
        private boolean used;
    }

    @PostConstruct
    public void init() {
        loadBank();
        if (topicBank.isEmpty()) {
            log.info("Topic bank is empty — generating initial batch");
            generateTopics(30);
        }
    }

    /**
     * Pick the next destination to produce.
     * Strategy:
     *   - Skip already-used destinations
     *   - Alternate regions for variety
     *   - Prefer higher drama scores
     *   - Auto-refill bank when running low
     */
    public TopicEntry pickNext() {
        // Get already-covered destinations
        Set<String> covered = episodeRepo.findAll().stream()
                .map(Episode::getDestination)
                .map(String::toLowerCase)
                .collect(Collectors.toSet());

        // Find unused topics
        List<TopicEntry> available = topicBank.stream()
                .filter(t -> !t.isUsed())
                .filter(t -> !covered.contains(t.getDestination().toLowerCase()))
                .toList();

        // Refill if running low
        if (available.size() < 5) {
            log.info("Topic bank running low ({} left), generating more", available.size());
            generateTopics(20);
            available = topicBank.stream()
                    .filter(t -> !t.isUsed())
                    .filter(t -> !covered.contains(t.getDestination().toLowerCase()))
                    .toList();
        }

        if (available.isEmpty()) {
            throw new RuntimeException("No available topics — all destinations used");
        }

        // Pick: try to alternate region from last episode
        String lastRegion = getLastRegion();
        TopicEntry pick = available.stream()
                .filter(t -> !t.getRegion().equals(lastRegion))
                .max(Comparator.comparingInt(TopicEntry::getEstimatedDrama))
                .orElse(available.stream()
                        .max(Comparator.comparingInt(TopicEntry::getEstimatedDrama))
                        .orElse(available.get(0)));

        // Mark as used
        pick.setUsed(true);
        saveBank();

        log.info("Next destination: {} (region: {}, drama: {})",
                pick.getDestination(), pick.getRegion(), pick.getEstimatedDrama());
        return pick;
    }

    /**
     * Peek at what's coming next (for CTA in current episode)
     */
    public TopicEntry peekNext() {
        Set<String> covered = episodeRepo.findAll().stream()
                .map(Episode::getDestination)
                .map(String::toLowerCase)
                .collect(Collectors.toSet());

        return topicBank.stream()
                .filter(t -> !t.isUsed())
                .filter(t -> !covered.contains(t.getDestination().toLowerCase()))
                .max(Comparator.comparingInt(TopicEntry::getEstimatedDrama))
                .orElse(null);
    }

    /**
     * Look up the region for a destination from the topic bank.
     * Returns null if destination is not in the bank (e.g., manual runs).
     */
    public String getRegionFor(String destination) {
        return topicBank.stream()
                .filter(t -> t.getDestination().equalsIgnoreCase(destination))
                .map(TopicEntry::getRegion)
                .findFirst()
                .orElse(null);
    }

    /**
     * Use Claude to generate a batch of destination ideas.
     */
    private void generateTopics(int count) {
        Set<String> existing = topicBank.stream()
                .map(t -> t.getDestination().toLowerCase())
                .collect(Collectors.toSet());

        String prompt = """
                Generate %d tourist destinations that have dark, hidden, or controversial sides 
                worth making a YouTube storytelling video about at Vietnam.
                
                Already covered (DO NOT repeat): %s
                
                Requirements:
                - Mix regions: Southeast Asia, Europe, Americas, Middle East, Africa, East Asia, Oceania
                - Mix types: beach resorts, cities, historical sites, party destinations, islands, temples
                - Prefer destinations that have SPECIFIC real incidents, scams, or controversies
                - Each should have enough material for a 10-minute story
                
                Respond ONLY as a JSON array, no markdown:
                [{"destination":"Bali","region":"Southeast Asia","estimatedDrama":9,
                  "hook":"Paradise has a price — and the locals are paying it","used":false}]
                """.formatted(count, existing);

        String response = claude.chatSonnet(null, prompt);

        try {
            String clean = extractJsonArray(response);
            List<TopicEntry> newTopics = mapper.readValue(clean,
                    new TypeReference<List<TopicEntry>>() {});

            // Deduplicate against existing
            newTopics.stream()
                    .filter(t -> !existing.contains(t.getDestination().toLowerCase()))
                    .forEach(topicBank::add);

            saveBank();
            log.info("Generated {} new topics, bank now has {} total",
                    newTopics.size(), topicBank.size());

        } catch (Exception e) {
            log.error("Failed to parse generated topics", e);
        }
    }

    private String getLastRegion() {
        List<Episode> all = episodeRepo.findAll();
        if (all.isEmpty()) return "";

        Episode last = all.get(all.size() - 1);
        return topicBank.stream()
                .filter(t -> t.getDestination().equalsIgnoreCase(last.getDestination()))
                .map(TopicEntry::getRegion)
                .findFirst().orElse("");
    }

    // =============================================
    // Persistence
    // =============================================

    private void loadBank() {
        Path path = Path.of(topicBankPath);
        if (Files.exists(path)) {
            try {
                topicBank = mapper.readValue(path.toFile(),
                        new TypeReference<List<TopicEntry>>() {});
                log.info("Loaded topic bank: {} destinations", topicBank.size());
            } catch (IOException e) {
                log.error("Failed to load topic bank", e);
                topicBank = new ArrayList<>();
            }
        }
    }

    private void saveBank() {
        try {
            Path path = Path.of(topicBankPath);
            Files.createDirectories(path.getParent());
            mapper.writerWithDefaultPrettyPrinter()
                    .writeValue(path.toFile(), topicBank);
        } catch (IOException e) {
            log.error("Failed to save topic bank", e);
        }
    }

    private String extractJsonArray(String response) {
        int start = response.indexOf('[');
        int end = response.lastIndexOf(']');
        if (start == -1 || end == -1 || end < start) return response.trim();
        return response.substring(start, end + 1);
    }
}

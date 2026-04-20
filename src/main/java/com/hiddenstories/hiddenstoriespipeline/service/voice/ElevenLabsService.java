package com.hiddenstories.hiddenstoriespipeline.service.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ElevenLabsService {

    public record VoiceResult(Path audioPath, Path srtPath) {}

    private final WebClient client;
    private final ObjectMapper mapper;
    private final PipelineConfig config;

    @Value("${api.elevenlabs.voice-id}")
    private String voiceId;

    @Value("${api.elevenlabs.model-id}")
    private String modelId;

    public ElevenLabsService(
            @Qualifier("elevenLabsClient") WebClient client,
            ObjectMapper mapper,
            PipelineConfig config) {
        this.client = client;
        this.mapper = mapper;
        this.config = config;
    }

    /**
     * Generate voice audio from script SSML, with character-level timestamps.
     * Uses the /with-timestamps endpoint to get both audio and alignment data,
     * then generates an SRT subtitle file directly — no Whisper needed.
     */
    public VoiceResult generateVoice(Episode episode) {
        log.info("=== STEP 4: Generating voice + subtitles for {} ===", episode.getAlias());

        String ssml = episode.getScript().getSsmlText();
        Path audioPath = episode.getWorkDir().resolve("audio.mp3");
        Path srtPath = episode.getWorkDir().resolve("subtitle_en.srt");

        // Build request body
        ObjectNode body = mapper.createObjectNode();
        body.put("text", ssml);
        body.put("model_id", modelId);
        body.put("speed", config.getVoice().getSpeed());

        ObjectNode voiceSettings = body.putObject("voice_settings");
        voiceSettings.put("stability", config.getVoice().getStability());
        voiceSettings.put("similarity_boost", config.getVoice().getSimilarityBoost());
        voiceSettings.put("style", config.getVoice().getStyle());
        voiceSettings.put("use_speaker_boost", true);

        try {
            Files.createDirectories(audioPath.getParent());

            String response = client.post()
                    .uri("/text-to-speech/{voiceId}/with-timestamps", voiceId)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(String.class)
                    .blockOptional()
                    .orElseThrow(() -> new RuntimeException("ElevenLabs returned empty response"));

            JsonNode root = mapper.readTree(response);

            // Generate SRT from alignment data
            JsonNode alignment = root.get("alignment");
            String srtContent = generateSrtFromAlignment(alignment);
            Files.writeString(srtPath, srtContent);
            log.info("EN subtitles generated from ElevenLabs alignment → {}", srtPath);

            // Decode base64 audio and save (written after SRT so resume check on audio.mp3 is safe)
            byte[] audioBytes = Base64.getDecoder().decode(root.get("audio_base64").asText());
            Files.write(audioPath, audioBytes);
            log.info("Voice generated — {} bytes → {}", audioBytes.length, audioPath);

            return new VoiceResult(audioPath, srtPath);

        } catch (Exception e) {
            log.error("Voice generation failed", e);
            throw new RuntimeException("ElevenLabs TTS failed", e);
        }
    }

    /**
     * Build SRT subtitle content from ElevenLabs character-level alignment.
     * Groups words into segments of ~10 words, preferring sentence-boundary splits.
     */
    private String generateSrtFromAlignment(JsonNode alignment) {
        JsonNode characters = alignment.get("characters");
        JsonNode startTimes = alignment.get("character_start_times_seconds");
        JsonNode endTimes = alignment.get("character_end_times_seconds");

        // Reconstruct words with timing (WordTiming is class-level record)
        List<WordTiming> words = new ArrayList<>();
        StringBuilder currentWord = new StringBuilder();
        double wordStart = -1;
        double wordEnd = -1;

        for (int i = 0; i < characters.size(); i++) {
            String ch = characters.get(i).asText();
            if (ch.equals(" ") || ch.equals("\n")) {
                if (!currentWord.isEmpty()) {
                    String w = currentWord.toString();
                    if (hasLetterOrDigit(w)) {
                        words.add(new WordTiming(w, wordStart, wordEnd));
                    }
                    currentWord = new StringBuilder();
                    wordStart = -1;
                }
            } else {
                if (wordStart < 0) {
                    wordStart = startTimes.get(i).asDouble();
                }
                wordEnd = endTimes.get(i).asDouble();
                currentWord.append(ch);
            }
        }
        if (!currentWord.isEmpty()) {
            String w = currentWord.toString();
            if (hasLetterOrDigit(w)) {
                words.add(new WordTiming(w, wordStart, wordEnd));
            }
        }

        // Group words into subtitle segments with sentence-aware chunking.
        // Strategy: walk forward, tracking the last sentence-end and clause-end
        // seen. When we hit the soft char target, prefer to cut at a sentence
        // boundary; if we hit the hard cap, fall back to a clause boundary or
        // (worst case) the current word.
        record Segment(double start, double end, String text) {}
        List<Segment> segments = new ArrayList<>();
        int cursor = 0;
        while (cursor < words.size()) {
            int end = findSegmentEnd(words, cursor);
            var slice = words.subList(cursor, end + 1);
            segments.add(new Segment(
                    slice.getFirst().start,
                    slice.getLast().end,
                    slice.stream().map(WordTiming::text).collect(Collectors.joining(" "))));
            cursor = end + 1;
        }

        // Format as SRT
        StringBuilder srt = new StringBuilder();
        for (int n = 0; n < segments.size(); n++) {
            Segment seg = segments.get(n);
            srt.append(n + 1).append("\n")
               .append(formatSrtTime(seg.start)).append(" --> ").append(formatSrtTime(seg.end)).append("\n")
               .append(seg.text).append("\n\n");
        }
        return srt.toString().trim();
    }

    /** Target/max chars per subtitle line — tuned for 1920 width at 58pt EN. */
    private static final int TARGET_CHARS = 60;
    private static final int MAX_CHARS = 90;
    private static final double MAX_SEG_DURATION_SEC = 5.5;
    private static final int MIN_WORDS_PER_SEG = 2;

    private record WordTiming(String text, double start, double end) {}

    /**
     * Walk forward from startIdx, find the best index to end a subtitle
     * segment: prefer sentence end near TARGET_CHARS, fall back to clause
     * end, and if forced over MAX_CHARS / MAX_DURATION, use the best
     * remembered boundary — never cut mid-clause unless we truly have to.
     */
    private int findSegmentEnd(java.util.List<WordTiming> words, int startIdx) {
        int chars = 0;
        int lastSentence = -1;
        int lastClause = -1;
        double startTime = words.get(startIdx).start();

        for (int j = startIdx; j < words.size(); j++) {
            WordTiming w = words.get(j);
            int add = w.text().length() + (j > startIdx ? 1 : 0);
            chars += add;
            int inBuffer = j - startIdx + 1;
            double dur = w.end() - startTime;

            boolean sentenceEnd = endsWithAny(w.text(), ".!?");
            boolean clauseEnd = endsWithAny(w.text(), ",;:—–-");

            if (inBuffer >= MIN_WORDS_PER_SEG) {
                if (sentenceEnd) {
                    lastSentence = j;
                    if (chars >= TARGET_CHARS / 2) return j;
                }
                if (clauseEnd) lastClause = j;
            }

            boolean mustBreak = chars >= MAX_CHARS || dur >= MAX_SEG_DURATION_SEC;
            if (mustBreak) {
                if (lastSentence >= startIdx + MIN_WORDS_PER_SEG - 1) return lastSentence;
                if (lastClause >= startIdx + MIN_WORDS_PER_SEG - 1) return lastClause;
                return j;
            }
        }
        return words.size() - 1;
    }

    private boolean endsWithAny(String s, String chars) {
        if (s == null || s.isEmpty()) return false;
        char last = s.charAt(s.length() - 1);
        return chars.indexOf(last) >= 0;
    }

    /**
     * Defensive guard against punctuation-only "words" in the alignment —
     * "##", "---", "...", "—", etc. shouldn't exist if ReviewService cleaned
     * the text properly, but skipping them here means a regression in text
     * cleaning won't leak garbage into subtitles.
     */
    private boolean hasLetterOrDigit(String word) {
        for (int i = 0; i < word.length(); i++) {
            if (Character.isLetterOrDigit(word.codePointAt(i))) return true;
        }
        return false;
    }

    private String formatSrtTime(double seconds) {
        int h = (int) (seconds / 3600);
        int m = (int) ((seconds % 3600) / 60);
        int s = (int) (seconds % 60);
        int ms = (int) ((seconds * 1000) % 1000);
        return String.format("%02d:%02d:%02d,%03d", h, m, s, ms);
    }

    /**
     * Check remaining character quota.
     * Useful to warn before hitting limits.
     */
    public int getRemainingCharacters() {
        try {
            String response = client.get()
                    .uri("/user/subscription")
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();

            var root = mapper.readTree(response);
            int limit = root.get("character_limit").asInt();
            int used = root.get("character_count").asInt();
            int remaining = limit - used;

            log.info("ElevenLabs quota: {}/{} chars used, {} remaining",
                    used, limit, remaining);
            return remaining;

        } catch (Exception e) {
            log.warn("Failed to check ElevenLabs quota", e);
            return -1;
        }
    }
}

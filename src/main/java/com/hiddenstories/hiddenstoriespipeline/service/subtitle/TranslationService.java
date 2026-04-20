package com.hiddenstories.hiddenstoriespipeline.service.subtitle;

import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.service.claude.ClaudeClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class TranslationService {

    private final ClaudeClient claude;

    private static final String TRANSLATE_SYSTEM = """
            You are a subtitle translator. Translate English subtitles to Vietnamese.

            Rules:
            - Keep translations natural and conversational (not formal/literary)
            - Match the emotional tone of each line
            - Keep translations concise — subtitles must be readable quickly
            - Preserve all SRT formatting (numbers, timestamps) exactly
            - Only translate the text lines, keep everything else identical
            - Keep proper nouns and place names consistent throughout
            """;

    /** Rough char budget per chunk — targets ~4000 input tokens for English SRT. */
    private static final int TARGET_CHARS_PER_CHUNK = 14_000;

    /** Output budget for Vietnamese translation — Vietnamese has more chars per word. */
    private static final int TRANSLATION_MAX_TOKENS = 16_000;

    /**
     * Translate EN .srt to VI .srt, then merge into dual-language .ass
     */
    public SubtitleResult translateAndMerge(Episode episode) {
        log.info("=== STEP 5b: Translating subtitles EN → VI ===");

        Path enSrt = episode.getSubtitleEn();

        try {
            String enContent = Files.readString(enSrt);

            List<String> chunks = splitSrt(enContent);
            log.info("Translating {} chars of SRT in {} chunk(s) (max_tokens={})",
                    enContent.length(), chunks.size(), TRANSLATION_MAX_TOKENS);

            StringBuilder viContent = new StringBuilder();
            for (int i = 0; i < chunks.size(); i++) {
                if (chunks.size() > 1) log.info("Translating chunk {}/{}", i + 1, chunks.size());
                String translated = claude.chatSonnet(
                        TRANSLATE_SYSTEM,
                        "Translate these subtitles to Vietnamese. " +
                                "Return ONLY the translated SRT, no commentary:\n\n" +
                                chunks.get(i),
                        TRANSLATION_MAX_TOKENS);
                viContent.append(translated).append("\n\n");
            }

            // Save Vietnamese SRT
            Path viSrt = episode.getWorkDir().resolve("subtitle_vi.srt");
            Files.writeString(viSrt, viContent.toString().trim());

            // Generate dual-language ASS file
            Path dualAss = episode.getWorkDir().resolve("subtitle_dual.ass");
            List<String> vocab = episode.getScript() == null
                    || episode.getScript().getKeyVocab() == null
                        ? List.of()
                        : episode.getScript().getKeyVocab().stream()
                                .map(v -> v == null ? null : v.getWord())
                                .filter(w -> w != null && !w.isBlank())
                                .toList();
            generateDualAss(enContent, viContent.toString(), dualAss, vocab);

            log.info("Subtitles complete → {} and {}", viSrt, dualAss);
            return new SubtitleResult(viSrt, dualAss);

        } catch (IOException e) {
            throw new RuntimeException("Subtitle translation failed", e);
        }
    }

    /** ASS inline color override for vocab words (BGR: orange-gold #FFB200). */
    private static final String VOCAB_COLOR_OPEN = "{\\c&H00B2FF&\\b1}";
    /** Reset to the line's default style. */
    private static final String VOCAB_COLOR_CLOSE = "{\\r}";

    /**
     * Generate ASS subtitle file with dual language:
     * English (white, larger) on top, Vietnamese (yellow, smaller) below.
     * Key vocabulary words are highlighted inline with a warm gold accent
     * so learners can spot them without breaking the read-flow.
     */
    private void generateDualAss(String enSrt, String viSrt, Path output, List<String> vocab)
            throws IOException {

        String header = """
                [Script Info]
                Title: Travel Unpacked Dual Subtitles
                ScriptType: v4.00+
                PlayResX: 1920
                PlayResY: 1080

                [V4+ Styles]
                Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
                Style: English,Arial,58,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,-1,0,0,0,100,100,0,0,1,3,1,2,30,30,60,1
                Style: Vietnamese,Arial,42,&H0000FFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,2,1,2,30,30,20,1

                [Events]
                Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
                """;

        List<SrtEntry> enEntries = parseSrt(enSrt);
        List<SrtEntry> viEntries = parseSrt(viSrt);

        List<Pattern> vocabPatterns = buildVocabPatterns(vocab);

        StringBuilder events = new StringBuilder(header);

        for (int i = 0; i < enEntries.size(); i++) {
            SrtEntry en = enEntries.get(i);
            String assStart = srtTimeToAss(en.start);
            String assEnd = srtTimeToAss(en.end);

            String enHighlighted = highlightVocab(en.text, vocabPatterns);
            events.append(String.format(
                    "Dialogue: 0,%s,%s,English,,0,0,0,,%s%n",
                    assStart, assEnd, enHighlighted));

            if (i < viEntries.size()) {
                events.append(String.format(
                        "Dialogue: 1,%s,%s,Vietnamese,,0,0,0,,%s%n",
                        assStart, assEnd, viEntries.get(i).text));
            }
        }

        Files.writeString(output, events.toString());
    }

    private List<Pattern> buildVocabPatterns(List<String> vocab) {
        if (vocab == null || vocab.isEmpty()) return List.of();
        List<Pattern> out = new ArrayList<>();
        for (String w : vocab) {
            if (w == null || w.isBlank()) continue;
            // word boundaries + case-insensitive; Pattern.quote guards against regex chars in vocab
            out.add(Pattern.compile("\\b" + Pattern.quote(w.trim()) + "\\b", Pattern.CASE_INSENSITIVE));
        }
        return out;
    }

    private String highlightVocab(String line, List<Pattern> patterns) {
        if (patterns.isEmpty()) return line;
        String open = Matcher.quoteReplacement(VOCAB_COLOR_OPEN);
        String close = Matcher.quoteReplacement(VOCAB_COLOR_CLOSE);
        String result = line;
        for (Pattern p : patterns) {
            result = p.matcher(result).replaceAll(open + "$0" + close);
        }
        return result;
    }

    // --- SRT parsing helpers ---

    private static final Pattern SRT_BLOCK = Pattern.compile(
            "(\\d+)\\s*\\n(\\d{2}:\\d{2}:\\d{2},\\d{3})\\s*-->\\s*(\\d{2}:\\d{2}:\\d{2},\\d{3})\\s*\\n(.+?)(?=\\n\\n|$)",
            Pattern.DOTALL);

    record SrtEntry(int index, String start, String end, String text) {}

    private List<SrtEntry> parseSrt(String srt) {
        List<SrtEntry> entries = new ArrayList<>();
        Matcher m = SRT_BLOCK.matcher(srt.trim());
        while (m.find()) {
            entries.add(new SrtEntry(
                    Integer.parseInt(m.group(1)),
                    m.group(2),
                    m.group(3),
                    m.group(4).replace("\n", " ").trim()));
        }
        return entries;
    }

    /** Convert SRT time (00:01:23,456) to ASS time (0:01:23.46) */
    private String srtTimeToAss(String srtTime) {
        return srtTime
                .replaceFirst("^0", "")
                .replace(",", ".")
                .replaceAll("(\\d{2})$", ""); // truncate ms to 2 digits
    }

    /**
     * Split SRT by char budget so we pack each chunk close to the model's
     * useful input size. Videos ≤ ~10 min produce a single chunk — one API
     * call, maximum translation context for consistent proper nouns.
     */
    private List<String> splitSrt(String srt) {
        String trimmed = srt.trim();
        if (trimmed.length() <= TARGET_CHARS_PER_CHUNK) {
            return List.of(trimmed);
        }
        String[] blocks = trimmed.split("\\n\\n");
        List<String> chunks = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();

        for (String block : blocks) {
            if (chunk.length() > 0 && chunk.length() + block.length() > TARGET_CHARS_PER_CHUNK) {
                chunks.add(chunk.toString().trim());
                chunk.setLength(0);
            }
            chunk.append(block).append("\n\n");
        }
        if (chunk.length() > 0) {
            chunks.add(chunk.toString().trim());
        }
        return chunks;
    }

    public record SubtitleResult(Path viSrt, Path dualAss) {}
}

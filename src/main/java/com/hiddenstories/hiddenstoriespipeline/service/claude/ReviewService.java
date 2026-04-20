package com.hiddenstories.hiddenstoriespipeline.service.claude;

import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.Script;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import com.hiddenstories.hiddenstoriespipeline.service.alias.AliasService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    private final AliasService aliasService;
    private final EpisodeRepository repo;

    public Script reviewAndFix(Episode episode) {
        log.info("=== STEP 3: Alias + SSML for {} ===", episode.getAlias());
        Script script = episode.getScript();

        // Resume: check if reviewed script already on disk
        var existingReviewed = repo.loadArtifact(episode, "script_reviewed.txt");
        var existingSsml = repo.loadArtifact(episode, "script_ssml.txt");
        boolean legacySsml = existingSsml.isPresent()
                && (existingSsml.get().contains("<speak>")
                        || existingSsml.get().contains("<break")
                        || existingSsml.get().contains("<prosody"));
        if (existingReviewed.isPresent() && existingSsml.isPresent() && !legacySsml) {
            log.info("Reviewed script found on disk, loading...");
            script.setRawText(existingReviewed.get());
            script.setSsmlText(existingSsml.get());
            script.setCleanText(stripMarkers(existingReviewed.get()));
            return script;
        }
        if (legacySsml) {
            log.warn("Legacy SSML detected on disk — regenerating TTS text without tags");
        }

        // Apply alias substitutions
        String aliasedText = aliasService.applyAliases(script.getRawText());
        script.setRawText(aliasedText);
        script.setCleanText(stripMarkers(aliasedText));

        // Convert markers to SSML for ElevenLabs
        script.setSsmlText(convertToSsml(script.getRawText()));

        // Persist
        repo.saveArtifact(episode, "script_reviewed.txt", script.getRawText());
        repo.saveArtifact(episode, "script_ssml.txt", script.getSsmlText());
        repo.saveArtifact(episode, "script_clean.txt", script.getCleanText());
        repo.save(episode);

        log.info("Alias + SSML complete");
        return script;
    }

    /**
     * Produce plain text suitable for ElevenLabs eleven_multilingual_v2.
     * The model pronounces EVERYTHING you send it, so we have to strip:
     *  - our custom markers ([PAUSE], [SLOW], [MUSIC_SHIFT])
     *  - Markdown structure Claude sometimes outputs (`##`, `---`, `**`, bullets)
     *  - bare section labels ("HOOK:", "CONTEXT:", "STORY 1:", etc.)
     *
     * Pause handling: [PAUSE] becomes `...` attached to the preceding token
     * (not `... ` with surrounding spaces) so it never becomes a standalone
     * subtitle word like ". . ." in the SRT.
     */
    private String convertToSsml(String raw) {
        String text = raw;

        // Custom markers — attach ellipsis to the PRECEDING word to avoid
        // showing up as a separate subtitle line.
        text = text.replaceAll("\\s*\\[PAUSE]\\s*", "... ");
        text = text.replace("[SLOW]", "");
        text = text.replace("[/SLOW]", "");
        text = text.replaceAll("\\[MUSIC_SHIFT]", "");

        // Markdown headings (## HOOK, ### etc.) — remove the ENTIRE line
        text = text.replaceAll("(?m)^\\s*#{1,6}\\s+.*$", "");
        // Horizontal rules
        text = text.replaceAll("(?m)^\\s*[-*_=]{3,}\\s*$", "");
        // Bold / italic / underline markers — keep inner text
        text = text.replaceAll("\\*\\*([^*]+)\\*\\*", "$1");
        text = text.replaceAll("__([^_]+)__", "$1");
        text = text.replaceAll("(?<![\\w*])\\*([^*\\n]+)\\*(?![\\w*])", "$1");
        // Inline code ticks
        text = text.replaceAll("`([^`]+)`", "$1");
        // Leading bullet / list markers (preserve the content after)
        text = text.replaceAll("(?m)^\\s*[-*•]\\s+", "");
        text = text.replaceAll("(?m)^\\s*\\d+\\.\\s+", "");

        // Bare section labels Claude emits even without Markdown —
        // e.g. "HOOK (30 sec / ~70 words):", "STORY 1:", "CTA:", "SIGN-OFF:"
        // Remove the entire line when it's only a structural label.
        text = text.replaceAll(
                "(?mi)^\\s*(HOOK|CONTEXT|STORY\\s*\\d+|REFLECTION|CTA|SIGN[\\s-]?OFF|INTRO|OUTRO)"
                        + "\\s*(\\([^)]*\\))?\\s*:?\\s*$\\n?", "");

        // Collapse whitespace noise introduced by removals
        text = text.replaceAll("[ \\t]+", " ");
        text = text.replaceAll(" *\\n *", "\n");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    private String stripMarkers(String text) {
        return text.replaceAll("\\[PAUSE]|\\[SLOW]|\\[/SLOW]|\\[MUSIC_SHIFT]", "")
                .replaceAll("\\s+", " ").trim();
    }
}
package com.hiddenstories.hiddenstoriespipeline.service.youtube;

import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.VocabItem;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the full YouTube description and tag list for an episode.
 * Deterministic, template-based — NO Claude call needed. Reuses the
 * teaser line + vocab list already generated upstream.
 */
@Component
public class YouTubeDescriptionBuilder {

    public String buildDescription(Episode episode) {
        StringBuilder sb = new StringBuilder();

        String teaser = episode.getDescriptionTeaser();
        if (teaser != null && !teaser.isBlank()) {
            sb.append(teaser.trim()).append("\n\n");
        }

        sb.append("🎧 Listen with dual English–Vietnamese subtitles.\n");
        sb.append("📚 Luyện nghe tiếng Anh trình độ B1–B2 qua câu chuyện du lịch thực tế.\n\n");

        List<VocabItem> vocab = episode.getScript() == null ? null : episode.getScript().getKeyVocab();
        if (vocab != null && !vocab.isEmpty()) {
            sb.append("🔑 Key vocabulary in this episode:\n");
            for (VocabItem v : vocab) {
                if (v.getWord() == null) continue;
                sb.append("  • ").append(v.getWord().trim());
                if (v.getDefinition() != null && !v.getDefinition().isBlank()) {
                    sb.append(" — ").append(v.getDefinition().trim());
                }
                sb.append('\n');
            }
            sb.append('\n');
        }

        if (episode.getNextAlias() != null && !episode.getNextAlias().isBlank()) {
            sb.append("📺 Next episode: we unpack ")
                    .append(episode.getNextAlias().trim())
                    .append(". Subscribe so you don't miss it.\n\n");
        }

        sb.append("—\n");
        sb.append("Travel Unpacked • Real travel. Real stories. Real English.\n");
        sb.append("Every destination has layers — we unpack the parts brochures skip.\n\n");

        sb.append("#TravelUnpacked #DarkTourism #LuyệnNgheTiếngAnh ");
        sb.append("#EnglishListeningPractice #LearnEnglishB1B2");

        return sb.toString();
    }

    public List<String> buildTags(Episode episode, List<String> defaultTags) {
        List<String> tags = new ArrayList<>();
        if (defaultTags != null) tags.addAll(defaultTags);
        if (episode.getAlias() != null) tags.add(episode.getAlias().toLowerCase());
        if (episode.getDestination() != null) {
            tags.add(episode.getDestination().toLowerCase());
        }
        // YouTube caps total tag characters at 500 — we stay well under.
        return tags.size() > 15 ? tags.subList(0, 15) : tags;
    }
}

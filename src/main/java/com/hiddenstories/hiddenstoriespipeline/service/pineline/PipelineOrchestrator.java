package com.hiddenstories.hiddenstoriespipeline.service.pineline;

import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.model.PipelineStatus;
import com.hiddenstories.hiddenstoriespipeline.model.ResearchData;
import com.hiddenstories.hiddenstoriespipeline.model.Script;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import com.hiddenstories.hiddenstoriespipeline.service.alias.AliasService;
import com.hiddenstories.hiddenstoriespipeline.service.claude.DestinationPlannerService;
import com.hiddenstories.hiddenstoriespipeline.service.claude.ResearchService;
import com.hiddenstories.hiddenstoriespipeline.service.claude.ReviewService;
import com.hiddenstories.hiddenstoriespipeline.service.claude.ScriptWriterService;
import com.hiddenstories.hiddenstoriespipeline.service.crawler.EpisodeAssetCrawler;
import com.hiddenstories.hiddenstoriespipeline.service.metadata.MetadataService;
import com.hiddenstories.hiddenstoriespipeline.service.metadata.ThumbnailComposerService;
import com.hiddenstories.hiddenstoriespipeline.service.subtitle.TranslationService;
import com.hiddenstories.hiddenstoriespipeline.service.youtube.YouTubeUploadService;
import com.hiddenstories.hiddenstoriespipeline.service.video.FFmpegService;
import com.hiddenstories.hiddenstoriespipeline.service.voice.ElevenLabsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineOrchestrator {

    private final ResearchService researchService;
    private final ScriptWriterService scriptWriterService;
    private final ReviewService reviewService;
    private final ElevenLabsService elevenLabsService;
    private final TranslationService translationService;
    private final FFmpegService ffmpegService;
    private final AliasService aliasService;
    private final DestinationPlannerService planner;
    private final EpisodeAssetCrawler episodeAssetCrawler;
    private final MetadataService metadataService;
    private final ThumbnailComposerService thumbnailComposer;
    private final YouTubeUploadService youtubeUploadService;
    private final EpisodeRepository repo;
    private final PipelineConfig config;

    /**
     * FULLY AUTOMATIC — picks destination, creates episode, runs everything.
     * Just call this and walk away.
     */
    @Async
    public void runAutomatic() {
        // Pick destination from topic bank
        DestinationPlannerService.TopicEntry topic = planner.pickNext();
        DestinationPlannerService.TopicEntry nextTopic = planner.peekNext();

        String episodeId = repo.nextEpisodeId();
        String nextAlias = nextTopic != null
                ? aliasService.getOrCreateAlias(nextTopic.getDestination())
                : "a place you'd never expect";

        log.info("AUTO-PIPELINE: {} → {} (next: {})",
                episodeId, topic.getDestination(),
                nextTopic != null ? nextTopic.getDestination() : "TBD");

        runPipeline(episodeId, topic.getDestination(), nextAlias);
    }

    /**
     * Run pipeline for a specific destination.
     * Supports RESUME — if service crashed mid-pipeline,
     * each step checks disk before re-doing work.
     */
    @Async
    public void runPipeline(String episodeId, String destination, String nextAlias) {
        log.info("========================================");
        log.info("PIPELINE START: {} → {}", episodeId, destination);
        log.info("========================================");

        // Load existing or create new
        Episode episode = repo.findById(episodeId).orElseGet(() -> {
            String alias = aliasService.getOrCreateAlias(destination);
            Path workDir = Path.of(config.getWorkspace(),
                    episodeId + "_" + alias.toLowerCase().replace(" ", "_"));

            return Episode.builder()
                    .id(episodeId)
                    .destination(destination)
                    .alias(alias)
                    .nextAlias(nextAlias)
                    .workDir(workDir)
                    .status(PipelineStatus.CREATED)
                    .createdAt(LocalDateTime.now())
                    .build();
        });

        try {
            // STEP 1: Research
            if (needsStep(episode, PipelineStatus.RESEARCHING)) {
                episode.setStatus(PipelineStatus.RESEARCHING);
                repo.save(episode);
                ResearchData research = researchService.research(episode);
                episode.setResearch(research);
                repo.save(episode);
            }

            // Download real media assets referenced in research into the episode's
            // asset folder. Non-blocking in spirit: failures here must not break
            // the pipeline — we'll just fall back to stock footage at assembly time.
            try {
//                episodeAssetCrawler.crawl(episode);
            } catch (Exception e) {
                log.warn("Episode asset crawl failed for {}: {}", episodeId, e.getMessage());
            }

            // STEP 2: Script
            if (needsStep(episode, PipelineStatus.WRITING_SCRIPT)) {
                episode.setStatus(PipelineStatus.WRITING_SCRIPT);
                repo.save(episode);
                Script script = scriptWriterService.writeScript(episode);
                episode.setScript(script);
                repo.save(episode);
            }

            // STEP 3: Review + alias
            if (needsStep(episode, PipelineStatus.REVIEWING)) {
                episode.setStatus(PipelineStatus.REVIEWING);
                repo.save(episode);
                Script reviewed = reviewService.reviewAndFix(episode);
                episode.setScript(reviewed);
                repo.save(episode);
            }

            // STEP 4: Voice + EN subtitles (ElevenLabs with-timestamps)
            if (needsStep(episode, PipelineStatus.GENERATING_VOICE)) {
                episode.setStatus(PipelineStatus.GENERATING_VOICE);
                repo.save(episode);
                var voiceResult = elevenLabsService.generateVoice(episode);
                episode.setAudioFile(voiceResult.audioPath());
                episode.setSubtitleEn(voiceResult.srtPath());
                repo.save(episode);
            }

            // STEP 5: Translate subtitles (EN SRT already generated in Step 4)
            if (needsStep(episode, PipelineStatus.GENERATING_SUBTITLES)) {
                episode.setStatus(PipelineStatus.GENERATING_SUBTITLES);
                repo.save(episode);

                // On resume, subtitleEn path may not be loaded — resolve from workDir
                if (episode.getSubtitleEn() == null) {
                    episode.setSubtitleEn(episode.getWorkDir().resolve("subtitle_en.srt"));
                }

                var subResult = translationService.translateAndMerge(episode);
                episode.setSubtitleVi(subResult.viSrt());
                episode.setSubtitleDual(subResult.dualAss());
                repo.save(episode);
            }

            // STEP 6: Video
            if (needsStep(episode, PipelineStatus.ASSEMBLING_VIDEO)) {
                episode.setStatus(PipelineStatus.ASSEMBLING_VIDEO);
                repo.save(episode);
                Path video = ffmpegService.assembleVideo(episode);
                episode.setVideoFile(video);
                repo.save(episode);
            }

            // STEP 7: YouTube metadata — title, thumbnail hooks, description teaser,
            // and the composed thumbnail PNG. Isolated so a compose failure does NOT
            // mark the whole episode as FAILED — the video is already done.
            if (needsStep(episode, PipelineStatus.GENERATING_METADATA)) {
                episode.setStatus(PipelineStatus.GENERATING_METADATA);
                repo.save(episode);
                try {
                    metadataService.generate(episode);
                    thumbnailComposer.compose(episode);
                    repo.save(episode);
                } catch (Exception e) {
                    log.warn("Metadata step failed for {}: {}", episodeId, e.getMessage());
                }
            }

            // STEP 8: YouTube upload (optional — gated by youtube.enabled config flag).
            // Default privacy=private so you can review inside YT Studio before publishing.
            if (needsStep(episode, PipelineStatus.UPLOADING_YOUTUBE)) {
                episode.setStatus(PipelineStatus.UPLOADING_YOUTUBE);
                repo.save(episode);
                try {
                    var result = youtubeUploadService.upload(episode);
                    if ("success".equals(result.status())) {
                        episode.setYoutubeVideoId(result.videoId());
                        repo.save(episode);
                    }
                } catch (Exception e) {
                    log.warn("YouTube upload failed for {}: {}", episodeId, e.getMessage());
                }
            }

            // Done
            episode.setStatus(PipelineStatus.COMPLETED);
            episode.setCompletedAt(LocalDateTime.now());
            repo.save(episode);

            long mins = java.time.Duration.between(
                    episode.getCreatedAt(), episode.getCompletedAt()).toMinutes();
            log.info("========================================");
            log.info("PIPELINE COMPLETE: {} in {} min → {}",
                    episodeId, mins, episode.getVideoFile());
            log.info("========================================");

        } catch (Exception e) {
            episode.setStatus(PipelineStatus.FAILED);
            repo.save(episode);
            log.error("PIPELINE FAILED at {}: {}", episode.getStatus(), e.getMessage(), e);
        }
    }

    /**
     * Batch mode: generate N episodes automatically.
     */
    @Async
    public void runBatch(int count) {
        log.info("BATCH MODE: generating {} episodes", count);
        for (int i = 0; i < count; i++) {
            try {
                // Run synchronously within batch (one at a time)
                DestinationPlannerService.TopicEntry topic = planner.pickNext();
                DestinationPlannerService.TopicEntry next = planner.peekNext();
                String epId = repo.nextEpisodeId();
                String nextAlias = next != null
                        ? aliasService.getOrCreateAlias(next.getDestination())
                        : "somewhere unexpected";

                // Call non-async version directly
                runPipelineSync(epId, topic.getDestination(), nextAlias);

                log.info("BATCH: {}/{} complete", i + 1, count);
            } catch (Exception e) {
                log.error("BATCH: episode {}/{} failed, continuing", i + 1, count, e);
            }
        }
        log.info("BATCH COMPLETE: {} episodes processed", count);
    }

    /**
     * Synchronous version for batch use
     */
    private void runPipelineSync(String episodeId, String destination, String nextAlias) {
        // Same logic as runPipeline but called directly (not @Async)
        runPipeline(episodeId, destination, nextAlias);
    }

    /**
     * Resume a failed/interrupted episode.
     * Reads status from disk, continues from where it stopped.
     */
    public void resume(String episodeId) {
        Episode ep = repo.findById(episodeId)
                .orElseThrow(() -> new RuntimeException("Episode not found: " + episodeId));

        log.info("Resuming {} from status {}", episodeId, ep.getStatus());
        runPipeline(ep.getId(), ep.getDestination(), ep.getNextAlias());
    }

    /**
     * Determine if a step needs to run.
     * Checks both status progression and file existence on disk.
     */
    private boolean needsStep(Episode episode, PipelineStatus step) {
        // File existence is the authoritative check — status in episode.json can be stale
        return switch (step) {
            case RESEARCHING -> !repo.artifactExists(episode, "research.json");
            case WRITING_SCRIPT -> !repo.artifactExists(episode, "script_raw.txt");
            case REVIEWING -> !repo.artifactExists(episode, "script_reviewed.txt");
            case GENERATING_VOICE -> !repo.artifactExists(episode, "audio.mp3");
            case GENERATING_SUBTITLES -> !repo.artifactExists(episode, "subtitle_dual.ass");
            case ASSEMBLING_VIDEO -> !repo.artifactExists(episode, "video_final.mp4");
            case GENERATING_METADATA -> !repo.artifactExists(episode, "thumbnail.png");
            case UPLOADING_YOUTUBE -> !repo.artifactExists(episode, "youtube_video_id.txt");
            default -> true;
        };
    }

    // --- Delegates for controller ---

    public Optional<Episode> getEpisode(String id) {
        return repo.findById(id);
    }

    public List<Episode> getAllEpisodes() {
        return repo.findAll();
    }
}

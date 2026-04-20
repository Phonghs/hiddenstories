package com.hiddenstories.hiddenstoriespipeline.service.youtube;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.InputStreamContent;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.youtube.YouTube;
import com.google.api.services.youtube.model.Video;
import com.google.api.services.youtube.model.VideoSnippet;
import com.google.api.services.youtube.model.VideoStatus;
import com.hiddenstories.hiddenstoriespipeline.config.YouTubeConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Slf4j
@Service
@RequiredArgsConstructor
public class YouTubeUploadService {

    private static final String APP_NAME = "travel-unpacked-pipeline";
    private static final GsonFactory JSON = GsonFactory.getDefaultInstance();

    private final YouTubeConfig cfg;
    private final YouTubeAuthService auth;
    private final YouTubeDescriptionBuilder descriptionBuilder;
    private final EpisodeRepository repo;

    /**
     * Upload final video + thumbnail + metadata to YouTube.
     * Privacy is controlled by config (default: private).
     * Safe to call repeatedly — skips if episode already uploaded.
     */
    public UploadResult upload(Episode episode) {
        if (!cfg.isEnabled()) {
            log.info("YouTube upload disabled in config, skipping {}", episode.getId());
            return UploadResult.skipped("disabled in config");
        }

        // Resume check
        var existing = repo.loadArtifact(episode, "youtube_video_id.txt");
        if (existing.isPresent()) {
            String id = existing.get().trim();
            log.info("Episode {} already uploaded → https://youtu.be/{}", episode.getId(), id);
            return UploadResult.success(id);
        }

        Path video = episode.getVideoFile();
        if (video == null || !Files.isRegularFile(video)) {
            throw new IllegalStateException("video_final.mp4 missing for " + episode.getId());
        }

        String title = episode.getTitle();
        if (title == null || title.isBlank()) {
            throw new IllegalStateException("Missing metadata.title for " + episode.getId()
                    + " — run metadata step first");
        }

        try {
            Credential credential = auth.authorize();
            NetHttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
            YouTube youtube = new YouTube.Builder(httpTransport, JSON, credential)
                    .setApplicationName(APP_NAME)
                    .build();

            Video body = buildVideoBody(episode);
            long fileSize = Files.size(video);

            log.info("Uploading {} ({} MB) to YouTube as '{}'...",
                    video.getFileName(), fileSize / 1024 / 1024, cfg.getPrivacy());

            try (var in = new BufferedInputStream(Files.newInputStream(video))) {
                InputStreamContent content = new InputStreamContent("video/*", in);
                content.setLength(fileSize);

                YouTube.Videos.Insert request = youtube.videos()
                        .insert(java.util.List.of("snippet", "status"), body, content);

                // Resumable upload with progress logging
                var uploader = request.getMediaHttpUploader();
                uploader.setDirectUploadEnabled(false);
                uploader.setProgressListener(up -> {
                    switch (up.getUploadState()) {
                        case INITIATION_STARTED -> log.info("  upload: initializing");
                        case MEDIA_IN_PROGRESS ->
                                log.info("  upload: {}%", (int) (up.getProgress() * 100));
                        case MEDIA_COMPLETE -> log.info("  upload: complete, finalizing");
                        case NOT_STARTED, INITIATION_COMPLETE -> {}
                    }
                });

                Video uploaded = request.execute();
                String videoId = uploaded.getId();
                log.info("Uploaded → https://youtu.be/{}", videoId);

                // Thumbnail (best-effort, don't fail the whole upload if thumb fails)
                Path thumb = episode.getThumbnail();
                if (thumb != null && Files.isRegularFile(thumb)) {
                    try {
                        uploadThumbnail(youtube, videoId, thumb);
                    } catch (Exception te) {
                        log.warn("Thumbnail upload failed for {}: {}", videoId, te.getMessage());
                    }
                }

                repo.saveArtifact(episode, "youtube_video_id.txt", videoId);
                return UploadResult.success(videoId);
            }

        } catch (Exception e) {
            log.error("YouTube upload failed for {}", episode.getId(), e);
            return UploadResult.failure(e.getMessage());
        }
    }

    private Video buildVideoBody(Episode episode) {
        VideoSnippet snippet = new VideoSnippet();
        snippet.setTitle(trim(episode.getTitle(), 100));
        snippet.setDescription(trim(descriptionBuilder.buildDescription(episode), 5000));
        snippet.setTags(descriptionBuilder.buildTags(episode, cfg.getDefaultTags()));
        snippet.setCategoryId(cfg.getCategoryId());
        snippet.setDefaultLanguage("en");
        snippet.setDefaultAudioLanguage("en");

        VideoStatus status = new VideoStatus();
        status.setPrivacyStatus(cfg.getPrivacy());
        status.setSelfDeclaredMadeForKids(cfg.isMadeForKids());
        status.setEmbeddable(true);

        Video video = new Video();
        video.setSnippet(snippet);
        video.setStatus(status);
        return video;
    }

    private void uploadThumbnail(YouTube youtube, String videoId, Path thumb) throws IOException {
        long size = Files.size(thumb);
        try (var in = new BufferedInputStream(Files.newInputStream(thumb))) {
            InputStreamContent content = new InputStreamContent("image/png", in);
            content.setLength(size);
            youtube.thumbnails().set(videoId, content).execute();
            log.info("Thumbnail set for {}", videoId);
        }
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1);
    }

    public record UploadResult(String videoId, String status, String message) {
        public static UploadResult success(String id) {
            return new UploadResult(id, "success", null);
        }
        public static UploadResult skipped(String why) {
            return new UploadResult(null, "skipped", why);
        }
        public static UploadResult failure(String why) {
            return new UploadResult(null, "failed", why);
        }
    }
}

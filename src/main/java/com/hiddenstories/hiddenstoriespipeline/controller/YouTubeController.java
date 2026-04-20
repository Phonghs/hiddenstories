package com.hiddenstories.hiddenstoriespipeline.controller;

import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import com.hiddenstories.hiddenstoriespipeline.repository.EpisodeRepository;
import com.hiddenstories.hiddenstoriespipeline.service.youtube.YouTubeAuthService;
import com.hiddenstories.hiddenstoriespipeline.service.youtube.YouTubeUploadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/youtube")
@RequiredArgsConstructor
public class YouTubeController {

    private final YouTubeAuthService authService;
    private final YouTubeUploadService uploadService;
    private final EpisodeRepository repo;

    /**
     * One-time OAuth bootstrap. Hit this ONCE from a browser on the same
     * machine that runs the app — the browser consent redirects back to
     * localhost and the refresh token is saved to disk.
     *
     * All subsequent uploads happen silently.
     */
    @GetMapping("/authorize")
    public ResponseEntity<Map<String, String>> authorize() {
        try {
            authService.authorize();
            return ResponseEntity.ok(Map.of(
                    "status", "ok",
                    "message", "OAuth complete — tokens cached. Uploads are now automated."
            ));
        } catch (Exception e) {
            log.error("OAuth failed", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "status", "error",
                    "message", e.getMessage()
            ));
        }
    }

    /**
     * Manually upload a specific episode. Useful when youtube.enabled=false
     * (default) and you want to ship episodes one at a time after review.
     */
    @PostMapping("/upload/{episodeId}")
    public ResponseEntity<?> upload(@PathVariable String episodeId) {
        Episode episode = repo.findById(episodeId)
                .orElseThrow(() -> new RuntimeException("Episode not found: " + episodeId));
        var result = uploadService.upload(episode);
        if ("success".equals(result.status())) {
            episode.setYoutubeVideoId(result.videoId());
            repo.save(episode);
        }
        return ResponseEntity.ok(Map.of(
                "episodeId", episodeId,
                "status", result.status(),
                "videoId", result.videoId() == null ? "" : result.videoId(),
                "message", result.message() == null ? "" : result.message(),
                "url", result.videoId() == null ? "" : "https://youtu.be/" + result.videoId()
        ));
    }
}

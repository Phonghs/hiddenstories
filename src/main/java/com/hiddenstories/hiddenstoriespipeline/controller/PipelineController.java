package com.hiddenstories.hiddenstoriespipeline.controller;

import com.hiddenstories.hiddenstoriespipeline.service.claude.DestinationPlannerService;
import com.hiddenstories.hiddenstoriespipeline.service.pineline.PipelineOrchestrator;
import com.hiddenstories.hiddenstoriespipeline.service.voice.ElevenLabsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/pipeline")
@RequiredArgsConstructor
public class PipelineController {

    private final PipelineOrchestrator orchestrator;
    private final DestinationPlannerService planner;
    private final ElevenLabsService elevenLabs;

    /**
     * FULL AUTO — one button, everything happens.
     * Picks destination, generates episode, outputs video.
     *
     * POST /api/pipeline/auto
     */
    @PostMapping("/auto")
    public ResponseEntity<?> runAutomatic() {
        orchestrator.runAutomatic();
        return ResponseEntity.accepted().body(Map.of(
                "status", "started",
                "message", "Auto-picking destination and running full pipeline",
                "checkProgress", "/api/pipeline/episodes"
        ));
    }

    /**
     * BATCH — generate multiple episodes.
     *
     * POST /api/pipeline/batch?count=5
     */
    @PostMapping("/batch")
    public ResponseEntity<?> runBatch(@RequestParam(defaultValue = "3") int count) {
        orchestrator.runBatch(count);
        return ResponseEntity.accepted().body(Map.of(
                "status", "started",
                "message", "Generating " + count + " episodes",
                "checkProgress", "/api/pipeline/episodes"
        ));
    }

    /**
     * MANUAL — specify destination yourself.
     *
     * POST /api/pipeline/run
     * {"destination": "Bali", "nextDestination": "Phuket"}
     */
    @PostMapping("/run")
    public ResponseEntity<?> runManual(@RequestBody ManualRequest req) {
        if (req.destination() == null || req.destination().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "destination is required"
            ));
        }

        String episodeId = req.episodeId() != null
                ? req.episodeId()
                : "EP" + System.currentTimeMillis();

        orchestrator.runPipeline(episodeId, req.destination(), req.nextDestination());
        return ResponseEntity.accepted().body(Map.of(
                "status", "started",
                "episodeId", episodeId,
                "destination", req.destination()
        ));
    }

    /**
     * RESUME — continue a failed/interrupted episode.
     *
     * POST /api/pipeline/resume/EP001
     */
    @PostMapping("/resume/{episodeId}")
    public ResponseEntity<?> resume(@PathVariable String episodeId) {
        orchestrator.resume(episodeId);
        return ResponseEntity.accepted().body(Map.of(
                "status", "resuming",
                "episodeId", episodeId
        ));
    }

    /** Get one episode's full status + artifacts */
    @GetMapping("/episodes/{episodeId}")
    public ResponseEntity<?> getEpisode(@PathVariable String episodeId) {
        return orchestrator.getEpisode(episodeId)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /** List all episodes */
    @GetMapping("/episodes")
    public ResponseEntity<?> listEpisodes() {
        return ResponseEntity.ok(orchestrator.getAllEpisodes());
    }

    /** Preview upcoming destinations from topic bank */
    @GetMapping("/upcoming")
    public ResponseEntity<?> upcoming() {
        var next = planner.peekNext();
        return ResponseEntity.ok(Map.of(
                "next", next != null ? next.getDestination() : "empty",
                "hook", next != null ? next.getHook() : ""
        ));
    }

    /** ElevenLabs character quota */
    @GetMapping("/quota")
    public ResponseEntity<?> quota() {
        return ResponseEntity.ok(Map.of(
                "remainingCharacters", elevenLabs.getRemainingCharacters()
        ));
    }

    record ManualRequest(String episodeId, String destination, String nextDestination) {}
}

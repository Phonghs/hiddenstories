package com.hiddenstories.hiddenstoriespipeline.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.file.Path;
import java.time.LocalDateTime;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class Episode {
    private String id;                  // e.g., "EP001"
    private String destination;         // real name: "Bali"
    private String alias;               // display name: "Baleena"
    private String nextAlias;           // for CTA: "next episode alias"
    private Path workDir;               // workspace/EP001_baleena/

    private ResearchData research;
    private Script script;
    private Path audioFile;             // audio.mp3
    private Path subtitleEn;            // subtitle_en.srt
    private Path subtitleVi;            // subtitle_vi.srt
    private Path subtitleDual;          // subtitle_dual.ass
    private Path videoFile;             // video_final.mp4
    private Path thumbnail;             // thumbnail.png

    // YouTube metadata (generated after video assembly)
    private String title;               // "English Hook | Luyện Nghe Tiếng Anh B1-B2"
    private String thumbnailHookEn;     // 3-word English hook burned into thumbnail
    private String thumbnailHookVi;     // short Vietnamese subtext
    private String descriptionTeaser;   // first line of YouTube description
    private String youtubeVideoId;      // set after successful upload

    private PipelineStatus status;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}

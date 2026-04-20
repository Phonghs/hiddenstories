# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

**Hidden Stories Pipeline** is a Spring Boot 3.3.5 / Java 21 application that automates YouTube dark tourism video production. It orchestrates Claude (research + scripting), ElevenLabs (voice + subtitle timestamps), and FFmpeg (video assembly) into a sequential 6-step pipeline.

## Build & Run Commands

```bash
./mvnw clean package          # Full build (produces JAR)
./mvnw compile                # Compile only
./mvnw spring-boot:run        # Run locally on http://localhost:8080
./mvnw test                   # Run tests
```

The app requires API keys configured in `src/main/resources/application.yml` (Claude, ElevenLabs) and `ffmpeg` on PATH.

## REST API Endpoints

All endpoints are under `/api/pipeline/`:

| Endpoint | Description |
|---|---|
| `POST /auto` | Fully automatic: pick destination → generate episode → output video |
| `POST /batch?count=N` | Batch generate N episodes sequentially |
| `POST /run` | Manual mode with custom destination in request body |
| `POST /resume/{episodeId}` | Resume a failed/interrupted episode |
| `GET /episodes` | List all episodes |
| `GET /episodes/{episodeId}` | Get single episode status |
| `GET /upcoming` | Preview next destination from topic bank |
| `GET /quota` | Check ElevenLabs character quota |

## Architecture

### Pipeline Flow

`PipelineOrchestrator` runs six sequential steps asynchronously (`@Async`):

1. **RESEARCHING** — `ResearchService` calls Claude Sonnet with web search to gather dark/historical aspects of the destination
2. **WRITING_SCRIPT** — `ScriptWriterService` calls Claude Opus to write a storytelling script (~1800 words) with `[PAUSE]`/`[SLOW]`/`[MUSIC_SHIFT]` markers and a vocabulary list
3. **REVIEWING** — `ReviewService` calls Claude to quality-check and fix the script
4. **GENERATING_VOICE** — `ElevenLabsService` calls ElevenLabs `/with-timestamps` endpoint → returns MP3 audio + character-level alignment → generates EN SRT directly from timestamps (no Whisper needed)
5. **GENERATING_SUBTITLES** — `TranslationService` calls Claude to translate EN SRT → Vietnamese SRT; merges into dual-language `.ass` subtitle file
6. **ASSEMBLING_VIDEO** — `FFmpegService` applies Ken Burns zoom to footage clips, mixes voice + background music, burns subtitles

### Key Design Patterns

- **Resume-safe:** Every step checks disk for existing artifacts before re-running. Crash recovery by calling `/resume/{episodeId}`.
- **File-based persistence:** No database. Episodes stored under `workspace/EP001_destination_name/` with `episode.json`, `script_raw.txt`, `script_ssml.txt`, `audio.mp3`, subtitle files, and `video_final.mp4`.
- **Prompt templating:** Thymeleaf TEXT-mode templates in `src/main/resources/prompts/*.txt` — modify prompts without touching Java code.
- **Two Claude models:** Opus for quality-critical tasks (script writing), Sonnet for faster tasks (research, translation). Both routed through `ClaudeClient`.

### Service Map

| Service | Responsibility |
|---|---|
| `PipelineOrchestrator` | Step sequencing, error handling, status transitions |
| `ClaudeClient` | Unified Claude API wrapper (supports web search tool use) |
| `ElevenLabsService` | TTS via `/with-timestamps` endpoint; returns `VoiceResult(audioPath, srtPath)` — generates both MP3 and EN SRT in one API call |
| `TranslationService` | Translates EN SRT → VI SRT (Claude Sonnet, chunked), generates dual-language `.ass` file |
| `DestinationPlannerService` | Manages `config/topic_bank.json`; auto-generates new topics when empty |
| `AliasService` | Maps real place names to creative channel aliases |
| `PromptService` | Thymeleaf template rendering with variable substitution |
| `FootageSelector` | Picks relevant video clips from `assets/footage/` based on script content |
| `EpisodeRepository` | File-based CRUD for episode JSON + artifact paths |

### Configuration

All pipeline tuning lives in `src/main/resources/application.yml`:
- API keys and ElevenLabs voice ID
- Target content metrics (word count, duration, vocab count)
- Video output settings (1920×1080, 30fps)
- Subtitle language settings (English + Vietnamese), font colors, ASS styles (EN: 58pt white bottom, VI: 42pt yellow above)
- Asset directory paths (footage, music, fonts)

### Directory Layout

```
assets/footage/     # Stock video clips organized by category
assets/music/       # Background ambient tracks
config/topic_bank.json  # Topic queue (auto-filled when empty)
workspace/          # Runtime-generated episode directories
src/main/resources/prompts/  # Thymeleaf prompt templates
```

### Package Structure

```
com.hiddenstories.hiddenstoriespipeline
├── controller/       # REST layer
├── service/
│   ├── pineline/     # PipelineOrchestrator (note: typo in package name)
│   ├── claude/       # Research, script writing, review, destination planning
│   ├── voice/        # ElevenLabs TTS
│   ├── subtitle/     # Translation + dual-language ASS generation (WhisperService deprecated, kept as backup)
│   ├── video/        # FFmpeg assembly, footage selection
│   ├── alias/        # Destination aliasing
│   └── prompt/       # Template rendering
├── model/            # Episode, Script, ResearchData, VocabItem, PipelineStatus
├── repository/       # File-based EpisodeRepository
└── config/           # @ConfigurationProperties beans
```
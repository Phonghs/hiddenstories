# Hidden Stories Pipeline

A Spring Boot 3.3.5 / Java 21 application that automates YouTube dark tourism video production. Orchestrates Claude (research + scripting), ElevenLabs (TTS + subtitle timestamps), and FFmpeg (video assembly) into a sequential 6-step pipeline.

## How It Works

```
Destination → Research → Script → Review → Voice + EN SRT → VI Translation + ASS → Video
```

1. **RESEARCHING** — Claude Sonnet with web search gathers dark/historical aspects of the destination
2. **WRITING_SCRIPT** — Claude Opus writes a ~1800-word storytelling script with `[PAUSE]`/`[SLOW]`/`[MUSIC_SHIFT]` markers
3. **REVIEWING** — Claude quality-checks and fixes the script
4. **GENERATING_VOICE** — ElevenLabs `/with-timestamps` produces MP3 + character-level alignment → EN SRT
5. **GENERATING_SUBTITLES** — Claude translates EN → Vietnamese SRT; merges into dual-language `.ass` file
6. **ASSEMBLING_VIDEO** — FFmpeg applies Ken Burns zoom, mixes voice + background music, burns subtitles

Episodes are crash-safe: every step checks disk for existing artifacts. Resume interrupted runs via `/resume/{episodeId}`.

---

## Prerequisites

| Dependency | Version | Notes |
|---|---|---|
| Java | 21+ | |
| Maven | 3.9+ | or use `./mvnw` (bundled wrapper) |
| FFmpeg | any recent | must be on `PATH` |
| Claude API key | — | Anthropic Console |
| ElevenLabs API key | — | For TTS |
| Tavily or Serper key | — | For research web search |

---

## Quick Start

### 1. Clone & configure

```bash
git clone https://github.com/YOUR_USERNAME/hiddenstories.git
cd hiddenstories
cp .env.example .env
# Edit .env and fill in your API keys
```

### 2. Set environment variables

**Linux / macOS:**
```bash
export $(grep -v '^#' .env | xargs)
```

**Windows PowerShell:**
```powershell
Get-Content .env | ForEach-Object {
  if ($_ -notmatch '^#' -and $_) {
    $k,$v = $_ -split '=',2
    [System.Environment]::SetEnvironmentVariable($k,$v)
  }
}
```

### 3. Add assets

```
assets/
├── footage/          # Stock video clips (.mp4), organized by category subfolder
│   ├── beach/
│   ├── city/
│   └── ...
├── music/            # Ambient background tracks (.mp3)
└── fonts/            # TTF/OTF fonts for subtitle rendering
```

Or enable the stock footage crawler (requires Pexels/Pixabay keys) — it auto-fills `assets/footage/` every 6 hours.

### 4. Build & run

```bash
./mvnw clean package
./mvnw spring-boot:run
```

The API is available at `http://localhost:8080`.

---

## API Reference

All endpoints are under `/api/pipeline/`:

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/auto` | Fully automatic: pick destination → generate episode → output video |
| `POST` | `/batch?count=N` | Batch generate N episodes sequentially |
| `POST` | `/run` | Manual mode — provide destination in request body |
| `POST` | `/resume/{episodeId}` | Resume a failed or interrupted episode |
| `GET` | `/episodes` | List all episodes |
| `GET` | `/episodes/{episodeId}` | Get single episode status |
| `GET` | `/upcoming` | Preview next destination from topic bank |
| `GET` | `/quota` | Check ElevenLabs character quota |

### Example: run a manual episode

```bash
curl -X POST http://localhost:8080/api/pipeline/run \
  -H "Content-Type: application/json" \
  -d '{"destination": "Hoi An"}'
```

### Example: fully automatic

```bash
curl -X POST http://localhost:8080/api/pipeline/auto
```

---

## Configuration

All tuning lives in `src/main/resources/application.yml`. Key sections:

| Section | What it controls |
|---|---|
| `api.*` | API keys (loaded from env vars), model IDs, voice settings |
| `pipeline.content` | Target word count, duration, vocabulary count |
| `pipeline.voice` | ElevenLabs stability, similarity-boost, speed |
| `pipeline.video` | FFmpeg path, resolution (default 1920×1080), FPS, music volume |
| `pipeline.subtitle` | Primary/secondary language, Whisper fallback settings |
| `stock-crawler` | Auto-footage download schedule and per-category limits |
| `youtube` | Upload privacy (`private`/`unlisted`/`public`), category, tags |
| `assets.*` | Paths to footage, music, fonts, topic bank |

### Subtitle layout (`.ass` output)

- English: 58pt white, bottom-center
- Vietnamese: 42pt yellow, above English line

---

## YouTube Upload Setup

YouTube upload uses Google OAuth 2.0 (not a simple API key).

1. Go to [Google Cloud Console](https://console.cloud.google.com/) → Create a project
2. Enable **YouTube Data API v3**
3. Create OAuth 2.0 credentials → type: **Desktop app**
4. Download the JSON file and save it to `config/youtube_client_secret.json`
5. On first run the app will open a browser for authorization; tokens are saved to `config/youtube_tokens/` (both paths are git-ignored)

> **Security note:** `config/youtube_client_secret.json` and `config/youtube_tokens/` are in `.gitignore` — never commit them.

Set `youtube.privacy: private` (default) until you have verified the pipeline produces quality output end-to-end.

---

## Project Structure

```
src/main/java/com/hiddenstories/hiddenstoriespipeline/
├── controller/           # REST endpoints
├── service/
│   ├── pineline/         # PipelineOrchestrator — step sequencing
│   ├── claude/           # Research, script writing, review, destination planner
│   ├── voice/            # ElevenLabs TTS
│   ├── subtitle/         # Translation + dual-language ASS generation
│   ├── video/            # FFmpeg assembly, footage selection, music picking
│   ├── crawler/          # Stock footage + episode asset crawlers
│   ├── youtube/          # Upload, auth, description building
│   ├── metadata/         # Thumbnail composer, video metadata
│   ├── search/           # Tavily, Serper, Google Maps, Reddit search layers
│   ├── alias/            # Maps real place names to creative channel aliases
│   └── prompt/           # Thymeleaf template rendering
├── model/                # Episode, Script, ResearchData, VocabItem, PipelineStatus
├── repository/           # File-based EpisodeRepository (no database)
└── config/               # @ConfigurationProperties beans

src/main/resources/
├── application.yml       # All configuration
└── prompts/              # Thymeleaf TEXT-mode prompt templates (*.md)

assets/                   # Stock footage, music, fonts (not committed)
config/                   # Runtime files: topic bank, alias map, YouTube OAuth (not committed)
workspace/                # Generated episode directories (not committed)
```

### Episode directory layout

```
workspace/EP001_hoi_an/
├── episode.json          # Status + metadata
├── research.json         # Raw research data
├── script_raw.txt        # First-draft script
├── script_final.txt      # Reviewed script
├── audio.mp3             # ElevenLabs output
├── subtitles_en.srt      # English SRT
├── subtitles_vi.srt      # Vietnamese SRT
├── subtitles.ass         # Merged dual-language ASS
└── video_final.mp4       # Final assembled video
```

---

## Prompt Templates

All Claude prompts are Thymeleaf TEXT-mode templates in `src/main/resources/prompts/`. Edit them directly to tune the voice, style, or structure of the generated content — no Java code changes needed.

---

## Cost Estimate (per episode)

| Service | Usage | Approx. cost |
|---|---|---|
| Claude Opus (script) | ~3000 tokens in + ~2500 out | ~$0.06 |
| Claude Sonnet (research, review, translation) | ~15k tokens total | ~$0.05 |
| ElevenLabs (voice) | ~1800 words ≈ 10k chars | ~$0.10–$0.30 |
| Tavily search | 6–8 queries | ~$0.03–$0.05 |
| **Total** | | **~$0.25–$0.45** |

Costs vary by script length and number of search queries. Configure `search.max-per-episode-usd` to cap spending.

---

## License

MIT

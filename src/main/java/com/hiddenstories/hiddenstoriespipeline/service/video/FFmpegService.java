package com.hiddenstories.hiddenstoriespipeline.service.video;

import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.zeroturnaround.exec.ProcessExecutor;
import org.zeroturnaround.exec.ProcessResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class FFmpegService {

    private final PipelineConfig config;
    private final FootageSelector footageSelector;
    private final MusicPicker musicPicker;

    @Value("${assets.music-dir}")
    private String musicDir;

    private static final int FADE_IN_SEC = 2;
    private static final int FADE_OUT_SEC = 3;

    /** Target rendering spec — every segment is normalized to this before concat. */
    private static final int TARGET_W = 1920;
    private static final int TARGET_H = 1080;
    private static final int TARGET_FPS = 30;

    /**
     * Assemble final video in 2 passes for reliable duration + mixed-source handling:
     *   Pass 1 — per-segment: re-encode each clip to exact target duration,
     *            1920x1080, 30fps, yuv420p, with Ken Burns baked in.
     *            Loops short sources and trims long ones. Robust against
     *            mixed Pexels 60fps/4K + image-to-clip conversions.
     *   Pass 2 — concat: simple concat of normalized clips + voice + music
     *            with sidechain ducking, burn subtitles.
     */
    public Path assembleVideo(Episode episode) {
        log.info("=== STEP 6: Assembling video for {} ===", episode.getAlias());

        Path workDir = episode.getWorkDir();
        Path audioFile = episode.getAudioFile();
        Path subtitleFile = episode.getSubtitleDual();
        String ffmpeg = config.getVideo().getFfmpegPath();

        try {
            int audioDuration = getAudioDuration(audioFile);

            List<FootageSelector.FootageSegment> segments =
                    footageSelector.selectFootage(
                            episode, episode.getScript().getCleanText(), audioDuration);

            int segTotal = segments.stream().mapToInt(FootageSelector.FootageSegment::durationSec).sum();
            log.info("Footage plan: {} segments, target total {}s (audio is {}s)",
                    segments.size(), segTotal, audioDuration);

            // PASS 1: normalize each clip to exact duration + common codec/fps/resolution
            Path segDir = workDir.resolve("_segments");
            Files.createDirectories(segDir);
            List<Path> normalized = normalizeSegments(segments, segDir, ffmpeg);

            if (normalized.isEmpty()) {
                throw new RuntimeException("No segments were successfully normalized");
            }

            Path concatFile = writeConcatFile(workDir, normalized);

            // PASS 2: mix voice + music, burn subs, concat video
            Path bgMusic = musicPicker.pickFor(episode.getScript().getCleanText());
            if (bgMusic == null) {
                log.warn("No background music available in {} — building with voice only",
                        musicDir);
            }

            Path outputFile = workDir.resolve("video_final.mp4");
            String subtitleEscaped = subtitleFile.toString().replace("\\", "/")
                    .replace(":", "\\:");
            int fadeOutStart = Math.max(0, audioDuration - FADE_OUT_SEC);

            // Voice chain — tuned to PRESERVE expressive dynamics.
            //   highpass 80Hz — remove sub-sonic rumble, no tonal impact
            //   acompressor 2:1 — GENTLE leveling. Strong enough to catch
            //       whispered passages, weak enough to keep dramatic peaks.
            //       Earlier 3:1 with -20dB threshold crushed emotion flat.
            //   equalizer +2.5dB @ 3kHz — slight consonant clarity boost
            //       (was +3dB, dialed back to avoid harshness)
            //   loudnorm LRA=11 — the key "un-flattening" knob. Previous
            //       LRA=7 forced everything to similar perceived volume
            //       (= monotone feel). 11 is the EBU R128 broadcast default,
            //       keeps climax beats genuinely louder than reflective beats.
            String voiceChain = "highpass=f=80,"
                    + "acompressor=threshold=-22dB:ratio=2:attack=10:release=120:makeup=1.5,"
                    + "equalizer=f=3000:width_type=q:width=1:g=2.5,"
                    + "loudnorm=I=-16:LRA=11:TP=-1.5,"
                    + "volume=1.0";

            String filter;
            if (bgMusic != null) {
                // Sidechain threshold lowered 0.04 → 0.025 so even quiet
                // passages duck the music — user reported "sometimes loses
                // audio". This guarantees voice always has its own space.
                filter = String.format(Locale.ROOT,
                        "[0:v]fps=%d,format=yuv420p[vraw];"
                                + "[1:a]%s,asplit=2[voice][voice_sc];"
                                + "[2:a]volume=%.2f,afade=t=in:st=0:d=%d,"
                                + "afade=t=out:st=%d:d=%d[music_base];"
                                + "[music_base][voice_sc]sidechaincompress="
                                + "threshold=0.025:ratio=10:attack=5:release=300"
                                + ":makeup=1[music_duck];"
                                + "[voice][music_duck]amix=inputs=2:duration=first"
                                + ":normalize=0,alimiter=limit=0.98[audio];"
                                + "[vraw]ass='%s'[final]",
                        TARGET_FPS,
                        voiceChain,
                        config.getVideo().getMusicVolume(),
                        FADE_IN_SEC,
                        fadeOutStart,
                        FADE_OUT_SEC,
                        subtitleEscaped);
            } else {
                filter = String.format(Locale.ROOT,
                        "[0:v]fps=%d,format=yuv420p[vraw];"
                                + "[1:a]%s,alimiter=limit=0.98[audio];"
                                + "[vraw]ass='%s'[final]",
                        TARGET_FPS,
                        voiceChain,
                        subtitleEscaped);
            }

            List<String> cmd = new ArrayList<>();
            cmd.add(ffmpeg);
            cmd.add("-f"); cmd.add("concat");
            cmd.add("-safe"); cmd.add("0");
            cmd.add("-i"); cmd.add(concatFile.toString());
            cmd.add("-i"); cmd.add(audioFile.toString());
            if (bgMusic != null) {
                cmd.add("-stream_loop"); cmd.add("-1");
                cmd.add("-t"); cmd.add(String.valueOf(audioDuration));
                cmd.add("-i"); cmd.add(bgMusic.toString());
            }
            cmd.add("-filter_complex"); cmd.add(filter);
            cmd.add("-map"); cmd.add("[final]");
            cmd.add("-map"); cmd.add("[audio]");
            cmd.add("-c:v"); cmd.add("libx264");
            cmd.add("-preset"); cmd.add("medium");
            cmd.add("-crf"); cmd.add("20");
            cmd.add("-c:a"); cmd.add("aac");
            cmd.add("-b:a"); cmd.add("192k");
            // Cap output to audio duration. We don't use -shortest because if
            // footage somehow sums to less, we'd silently truncate voice.
            cmd.add("-t"); cmd.add(String.valueOf(audioDuration));
            cmd.add("-y");
            cmd.add(outputFile.toString());

            log.info("Running FFmpeg final pass...");
            ProcessResult result = new ProcessExecutor()
                    .command(cmd)
                    .timeout(60, TimeUnit.MINUTES)
                    .readOutput(true)
                    .redirectErrorStream(true)
                    .execute();

            if (result.getExitValue() != 0) {
                log.error("FFmpeg failed:\n{}", tail(result.outputUTF8(), 3000));
                throw new RuntimeException("FFmpeg exited with " + result.getExitValue());
            }

            log.info("Video assembled → {} ({}MB)",
                    outputFile, Files.size(outputFile) / 1024 / 1024);
            return outputFile;

        } catch (Exception e) {
            log.error("Video assembly failed", e);
            throw new RuntimeException("FFmpeg assembly failed", e);
        }
    }

    // ---------- PASS 1: segment normalization ----------

    private List<Path> normalizeSegments(
            List<FootageSelector.FootageSegment> segments, Path segDir, String ffmpeg) {
        List<Path> out = new ArrayList<>();
        for (int i = 0; i < segments.size(); i++) {
            FootageSelector.FootageSegment seg = segments.get(i);
            Path dst = segDir.resolve(String.format("seg_%03d.mp4", i));
            try {
                if (Files.exists(dst) && Files.size(dst) > 10_000) {
                    out.add(dst);
                    continue;
                }
                if (normalizeOne(seg.filePath(), seg.durationSec(), dst, ffmpeg)) {
                    out.add(dst);
                } else {
                    log.warn("Skipping segment #{} — normalization failed for {}",
                            i, seg.filePath().getFileName());
                }
            } catch (Exception e) {
                log.warn("Segment #{} normalization error: {}", i, e.getMessage());
            }
        }
        log.info("Normalized {}/{} segments → {}", out.size(), segments.size(), segDir);
        return out;
    }

    /**
     * Encode one source clip to a normalized segment:
     *  - loops short sources to reach target duration
     *  - trims long sources
     *  - applies Ken Burns slow zoom
     *  - standardizes to 1920x1080 @ 30fps yuv420p H.264
     */
    private boolean normalizeOne(Path src, int targetDur, Path dst, String ffmpeg) {
        // Build filter: scale to oversized canvas (for zoompan headroom) → zoompan
        // to 1920x1080 @ 30fps with slow Ken Burns → yuv420p.
        String vf = String.format(Locale.ROOT,
                "scale=2048:1152:force_original_aspect_ratio=decrease,"
                        + "pad=2048:1152:(ow-iw)/2:(oh-ih)/2:color=black,"
                        + "fps=%d,"
                        + "zoompan=z='min(zoom+0.0005,1.3)'"
                        + ":x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)'"
                        + ":d=1:s=%dx%d:fps=%d,"
                        + "format=yuv420p",
                TARGET_FPS, TARGET_W, TARGET_H, TARGET_FPS);

        List<String> cmd = List.of(
                ffmpeg,
                "-stream_loop", "-1",
                "-i", src.toString(),
                "-t", String.valueOf(targetDur),
                "-vf", vf,
                "-an",
                "-c:v", "libx264",
                "-preset", "fast",
                "-crf", "20",
                "-pix_fmt", "yuv420p",
                "-r", String.valueOf(TARGET_FPS),
                "-y",
                dst.toString()
        );
        try {
            ProcessResult r = new ProcessExecutor()
                    .command(cmd)
                    .timeout(5, TimeUnit.MINUTES)
                    .readOutput(true)
                    .redirectErrorStream(true)
                    .execute();
            if (r.getExitValue() != 0) {
                log.warn("Segment normalize exit {} for {}:\n{}",
                        r.getExitValue(), src.getFileName(), tail(r.outputUTF8(), 600));
                return false;
            }
            return Files.exists(dst) && Files.size(dst) > 10_000;
        } catch (Exception e) {
            log.warn("Segment normalize invocation failed for {}: {}",
                    src.getFileName(), e.getMessage());
            return false;
        }
    }

    // ---------- helpers ----------

    private int getAudioDuration(Path audioFile) throws Exception {
        ProcessResult r = new ProcessExecutor()
                .command(config.getVideo().getFfmpegPath().replace("ffmpeg", "ffprobe"),
                        "-v", "error",
                        "-show_entries", "format=duration",
                        "-of", "default=noprint_wrappers=1:nokey=1",
                        audioFile.toString())
                .readOutput(true).execute();
        return (int) Double.parseDouble(r.outputUTF8().trim());
    }

    private Path writeConcatFile(Path workDir, List<Path> clips) throws IOException {
        Path concatFile = workDir.resolve("concat.txt");
        StringBuilder sb = new StringBuilder();
        for (Path clip : clips) {
            // All clips are normalized to identical format; no `duration` directive
            // needed — the demuxer plays each clip's actual full length, which is
            // exactly the target because we pre-encoded them.
            sb.append("file '").append(clip.toAbsolutePath()).append("'\n");
        }
        Files.writeString(concatFile, sb.toString());
        return concatFile;
    }

    private static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }
}

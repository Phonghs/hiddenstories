package com.hiddenstories.hiddenstoriespipeline.service.subtitle;

import com.hiddenstories.hiddenstoriespipeline.config.PipelineConfig;
import com.hiddenstories.hiddenstoriespipeline.model.Episode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.zeroturnaround.exec.ProcessExecutor;
import org.zeroturnaround.exec.ProcessResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class WhisperService {

    private final PipelineConfig config;

    /**
     * Run Whisper locally to generate accurate English subtitles
     * with timestamps from the actual audio.
     *
     * Prerequisites: Install whisper CLI
     *   pip install openai-whisper
     */
    public Path generateSubtitles(Episode episode) {
        log.info("=== STEP 5a: Generating EN subtitles with Whisper ===");

        Path audioFile = episode.getAudioFile();
        Path outputDir = episode.getWorkDir();
        String whisperPath = config.getSubtitle().getWhisperPath();
        String model = config.getSubtitle().getWhisperModel();

        try {
            // whisper audio.mp3 --model large-v3 --language en
            //   --output_format srt --output_dir ./workspace/EP001/
            ProcessResult result = new ProcessExecutor()
                    .command(
                            whisperPath,
                            audioFile.toString(),
                            "--model", model,
                            "--language", "en",
                            "--output_format", "srt",
                            "--output_dir", outputDir.toString(),
                            "--word_timestamps", "True"
                    )
                    .timeout(30, TimeUnit.MINUTES)
                    .readOutput(true)
                    .execute();

            if (result.getExitValue() != 0) {
                log.error("Whisper failed: {}", result.outputUTF8());
                throw new RuntimeException("Whisper exited with code " + result.getExitValue());
            }

            // Whisper outputs: audio.srt in the output dir
            Path srtFile = outputDir.resolve(
                    audioFile.getFileName().toString()
                            .replaceAll("\\.[^.]+$", ".srt"));

            // Rename to subtitle_en.srt
            Path enSrt = outputDir.resolve("subtitle_en.srt");
            if (Files.exists(srtFile)) {
                Files.move(srtFile, enSrt,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            log.info("EN subtitles generated → {}", enSrt);
            return enSrt;

        } catch (Exception e) {
            log.error("Whisper subtitle generation failed", e);
            throw new RuntimeException("Whisper failed", e);
        }
    }
}

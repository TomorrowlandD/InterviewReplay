package com.interviewreplay.integration.media;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Service
public class FfmpegAudioPreprocessor implements AudioPreprocessor {
    private static final String FORMATS = "mp3,mov,wav,aac,flac,ogg";
    private final ObjectMapper json;
    private final String ffprobe;
    private final String ffmpeg;
    private final Path tempDirectory;

    @Autowired
    public FfmpegAudioPreprocessor(ObjectMapper json) {
        this(json, "ffprobe", "ffmpeg", Path.of(System.getProperty("java.io.tmpdir")));
    }

    FfmpegAudioPreprocessor(ObjectMapper json, String ffprobe, String ffmpeg, Path tempDirectory) {
        this.json = json;
        this.ffprobe = ffprobe;
        this.ffmpeg = ffmpeg;
        this.tempDirectory = tempDirectory;
    }

    @Override
    public AudioProcessResult normalizeToMono16kMp3(Path inputFile) {
        String input = inputFile.toAbsolutePath().toString();
        try {
            var audio = probe(input);
            if (audio.standard()) {
                return new AudioProcessResult(inputFile, audio.durationMs(), audio.channels(), false);
            }
            Path output = Files.createTempFile(tempDirectory, "interview-normalized-", ".mp3");
            boolean complete = false;
            try {
                run(List.of(ffmpeg, "-nostdin", "-v", "error", "-xerror", "-y", "-protocol_whitelist", "file",
                        "-format_whitelist", FORMATS, "-i", input, "-map", "0:a:0", "-map_metadata", "-1",
                        "-ac", "1", "-ar", "16000", "-c:a", "libmp3lame", output.toString()),
                        ProcessBuilder.Redirect.DISCARD, Duration.ofMinutes(30));
                if (Files.size(output) == 0) {
                    throw new IOException("FFmpeg 输出文件为空");
                }
                complete = true;
                return new AudioProcessResult(output, audio.durationMs(), audio.channels(), true);
            } finally {
                if (!complete) {
                    Files.deleteIfExists(output);
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("音频预处理失败", ex);
        }
    }

    private AudioInfo probe(String input) throws IOException {
        Path metadata = Files.createTempFile(tempDirectory, "interview-probe-", ".json");
        try {
            run(List.of(ffprobe, "-v", "error", "-protocol_whitelist", "file", "-format_whitelist", FORMATS,
                    "-select_streams", "a:0", "-show_entries",
                    "stream=codec_name,channels,sample_rate:format=format_name,duration", "-of", "json", input),
                    ProcessBuilder.Redirect.to(metadata.toFile()), Duration.ofMinutes(1));
            var result = json.readTree(metadata.toFile());
            var stream = result.path("streams").path(0);
            var format = result.path("format");
            int channels = stream.path("channels").asInt();
            long duration = new BigDecimal(format.path("duration").asText()).movePointRight(3)
                    .setScale(0, RoundingMode.HALF_UP).longValueExact();
            if (channels < 1 || duration <= 0) {
                throw new IOException("无有效音频流或时长");
            }
            boolean standard = channels == 1 && stream.path("sample_rate").asInt() == 16000
                    && "mp3".equals(stream.path("codec_name").asText()) && "mp3".equals(format.path("format_name").asText());
            return new AudioInfo(duration, channels, standard);
        } finally {
            Files.deleteIfExists(metadata);
        }
    }

    private static void run(List<String> command, ProcessBuilder.Redirect stdout, Duration timeout) throws IOException {
        Process process = new ProcessBuilder(command).redirectOutput(stdout)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IOException(command.getFirst() + " 超时");
            }
            if (process.exitValue() != 0) {
                throw new IOException(command.getFirst() + " 退出码 " + process.exitValue());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("音频处理被中断", ex);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
        }
    }

    private record AudioInfo(long durationMs, int channels, boolean standard) {}
}

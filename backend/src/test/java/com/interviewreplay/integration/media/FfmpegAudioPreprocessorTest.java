package com.interviewreplay.integration.media;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;

class FfmpegAudioPreprocessorTest {
    @TempDir Path directory;

    private Path wave(int channels) throws Exception {
        var format = new AudioFormat(44100, 16, channels, true, false);
        byte[] samples = new byte[44100 * format.getFrameSize()];
        Path input = directory.resolve("synthetic recording.wav");
        try (var audio = new AudioInputStream(new ByteArrayInputStream(samples), format, 44100)) {
            AudioSystem.write(audio, AudioFileFormat.Type.WAVE, input.toFile());
        }
        return input;
    }

    private FfmpegAudioPreprocessor processor(String ffmpeg) {
        return new FfmpegAudioPreprocessor(new ObjectMapper(), "ffprobe", ffmpeg, directory);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void normalizesWaveAndReusesAlreadyNormalizedAudio(int channels) throws Exception {
        Path input = wave(channels);
        var media = processor("ffmpeg");
        var result = media.normalizeToMono16kMp3(input);
        assertThat(result.transcoded()).isTrue();
        assertThat(result.originalChannels()).isEqualTo(channels);
        assertThat(result.durationMs()).isEqualTo(1000);
        assertThat(result.outputFile()).isNotEqualTo(input);
        var next = processor("unused-ffmpeg").normalizeToMono16kMp3(result.outputFile());
        assertThat(next.outputFile()).isEqualTo(result.outputFile());
        assertThat(next.originalChannels()).isOne();
        assertThat(next.transcoded()).isFalse();
        Files.delete(result.outputFile());
        assertOnlyInputRemains(input);
    }

    @Test
    void probeFailureCleansMetadataAndPreservesInput() throws Exception {
        Path input = Files.writeString(directory.resolve("invalid.mp3"), "invalid audio");
        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(input))
                .isInstanceOf(UncheckedIOException.class);
        assertOnlyInputRemains(input);
    }

    @Test
    void damagedLastAudioFrameCleansPartialMp3AndProbeMetadata() throws Exception {
        Path input = wave(2);
        // The valid header lets probing succeed; decoding fails after the encoder has started.
        try (var channel = java.nio.channels.FileChannel.open(input, java.nio.file.StandardOpenOption.WRITE)) {
            channel.truncate(channel.size() - 1);
        }
        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(input))
                .isInstanceOf(UncheckedIOException.class).rootCause().hasMessageMatching("ffmpeg 退出码 [1-9][0-9]*");
        assertOnlyInputRemains(input);
    }

    @ParameterizedTest
    @ValueSource(strings = {"m4a", "mp3", "flac", "aac", "ogg"})
    void acceptsSupportedContainersAndNormalizesNonstandardAudio(String extension) throws Exception {
        Path source = wave(2);
        Path encoded = directory.resolve("recording." + extension);
        var encoder = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error", "-i", source.toString(),
                encoded.toString()).inheritIO().start();
        assertThat(encoder.waitFor()).isZero();
        Files.delete(source);
        var result = processor("ffmpeg").normalizeToMono16kMp3(encoded);
        assertThat(result.transcoded()).isTrue();
        assertThat(result.originalChannels()).isEqualTo(2);
        Files.delete(result.outputFile());
        assertOnlyInputRemains(encoded);
    }

    private void assertOnlyInputRemains(Path input) throws Exception {
        try (var files = Files.list(directory)) {
            assertThat(files).containsExactly(input);
        }
    }
}

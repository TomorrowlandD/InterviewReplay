package com.interviewreplay.integration.asr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.config.DashScopeProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

@Service
public class DashScopeParaformerClient implements AsrClient {
    private final DashScopeProperties properties;
    private final ObjectMapper json;
    private final RestClient http;

    @Autowired
    public DashScopeParaformerClient(DashScopeProperties properties, ObjectMapper json) {
        this(properties, json, builder(properties));
    }

    private static RestClient.Builder builder(DashScopeProperties properties) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofMinutes(1));
        return RestClient.builder().requestFactory(factory).baseUrl(properties.getBaseUrl());
    }

    DashScopeParaformerClient(DashScopeProperties properties, ObjectMapper json, RestClient.Builder builder) {
        this.properties = properties;
        this.json = json;
        this.http = builder.build();
    }

    @Override
    public String submitTask(String audioPresignedUrl) {
        var body = Map.of("model", properties.getModel(), "input", Map.of("file_urls", List.of(audioPresignedUrl)),
                "parameters", Map.of("channel_id", List.of(0), "diarization_enabled", true,
                        "speaker_count", 2, "language_hints", List.of("zh", "en")));
        var request = http.post().uri("/services/audio/asr/transcription")
                .headers(headers -> headers.setBearerAuth(properties.getApiKey()))
                .header("X-DashScope-Async", "enable").contentType(MediaType.APPLICATION_JSON).body(body);
        return requiredText(fetch(request).path("output"), "task_id");
    }

    @Override
    public AsrTaskResult queryTask(String externalTaskId) {
        var request = http.get().uri("/tasks/{id}", externalTaskId)
                .headers(headers -> headers.setBearerAuth(properties.getApiKey()));
        var output = fetch(request).path("output");
        return switch (requiredText(output, "task_status")) {
            case "PENDING", "RUNNING" -> new AsrTaskResult(AsrTaskStatus.RUNNING, List.of(), null);
            case "SUCCEEDED" -> readResult(output);
            case "FAILED", "CANCELED", "CANCELLED", "UNKNOWN" -> failed(output);
            default -> throw new IllegalStateException("DashScope 返回未知任务状态");
        };
    }

    private AsrTaskResult readResult(JsonNode output) {
        var files = output.path("results");
        if (!files.isArray() || files.size() != 1) {
            throw new IllegalStateException("DashScope 未返回单文件任务结果");
        }
        var file = files.get(0);
        if (!"SUCCEEDED".equals(requiredText(file, "subtask_status"))) {
            return failed(file);
        }
        URI url;
        try {
            url = URI.create(requiredText(file, "transcription_url"));
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("DashScope 结果地址无效");
        }
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null) {
            throw new IllegalStateException("DashScope 结果地址无效");
        }
        // Use the already-signed URI verbatim. The result host must never receive our API key.
        var transcripts = fetch(http.get().uri(url)).path("transcripts");
        if (!transcripts.isArray()) {
            throw new IllegalStateException("DashScope 转写结果缺少 transcripts");
        }
        var sentences = new ArrayList<AsrSegment>();
        for (var transcript : transcripts) {
            var rows = transcript.path("sentences");
            if (!rows.isArray()) {
                throw new IllegalStateException("DashScope 转写结果缺少 sentences");
            }
            for (var row : rows) {
                var text = row.path("text");
                if (!text.isTextual()) {
                    throw new IllegalStateException("DashScope 句子缺少文本");
                }
                if (text.textValue().isBlank()) {
                    continue;
                }
                long start = millis(row, "begin_time");
                long end = millis(row, "end_time");
                if (end < start) {
                    throw new IllegalStateException("DashScope 句子时间范围无效");
                }
                sentences.add(new AsrSegment(0, row.path("speaker_id").asText("unknown"), start, end,
                        text.textValue().strip()));
            }
        }
        if (sentences.isEmpty()) {
            throw new IllegalStateException("DashScope 未识别到有效语句");
        }
        sentences.sort(Comparator.comparingLong(AsrSegment::startMs).thenComparingLong(AsrSegment::endMs));
        var numbered = new ArrayList<AsrSegment>(sentences.size());
        for (var sentence : sentences) {
            numbered.add(new AsrSegment(numbered.size() + 1, sentence.speakerId(), sentence.startMs(),
                    sentence.endMs(), sentence.text()));
        }
        return new AsrTaskResult(AsrTaskStatus.SUCCEEDED, List.copyOf(numbered), null);
    }

    private static AsrTaskResult failed(JsonNode source) {
        String code = source.path("code").asText("");
        String message = code.matches("[A-Za-z0-9_.-]{1,80}") ? "DashScope 转写失败 (" + code + ")" : "DashScope 转写失败";
        return new AsrTaskResult(AsrTaskStatus.FAILED, List.of(), message);
    }

    private JsonNode fetch(RestClient.RequestHeadersSpec<?> request) {
        try {
            byte[] bytes = request.retrieve().body(byte[].class);
            if (bytes == null) {
                throw new IllegalStateException("DashScope 返回空响应");
            }
            return json.readTree(bytes);
        } catch (RestClientResponseException ex) {
            throw new IllegalStateException("DashScope HTTP " + ex.getStatusCode().value());
        } catch (RestClientException | IOException ex) {
            throw new IllegalStateException("DashScope 请求失败或响应无效");
        }
    }

    private static String requiredText(JsonNode node, String field) {
        var value = node.path(field);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalStateException("DashScope 响应缺少 " + field);
        }
        return value.textValue();
    }

    private static long millis(JsonNode node, String field) {
        var value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new IllegalStateException("DashScope 句子时间无效");
        }
        return value.longValue();
    }
}

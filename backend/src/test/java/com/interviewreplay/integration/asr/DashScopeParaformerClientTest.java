package com.interviewreplay.integration.asr;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.config.DashScopeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DashScopeParaformerClientTest {
    private static final String BASE = "https://asr.example/api/v1";
    private static final String RESULT = "https://result.example/file%3A1?Signature=a%2Bb";
    private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final DashScopeParaformerClient asr;

    DashScopeParaformerClientTest() {
        var props = new DashScopeProperties();
        props.setApiKey("test");
        props.setModel("paraformer-v2");
        asr = new DashScopeParaformerClient(props, new ObjectMapper(), builder);
    }

    @Test
    void submitsAsynchronouslyWithDiarizationAndReturnsOnlyTheTaskId() {
        server.expect(requestTo(BASE + "/services/audio/asr/transcription")).andExpect(method(HttpMethod.POST))
                .andExpect(header("X-DashScope-Async", "enable")).andExpect(header("Authorization", "Bearer test"))
                .andExpect(content().json("""
                        {"model":"paraformer-v2","input":{"file_urls":["https://audio.example/signed"]},
                         "parameters":{"diarization_enabled":true,"speaker_count":2,"channel_id":[0],"language_hints":["zh","en"]}}
                        """))
                .andRespond(withSuccess("""
                        {"output":{"task_id":"external-1","task_status":"PENDING"}}
                        """, MediaType.APPLICATION_JSON));
        assertThat(asr.submitTask("https://audio.example/signed")).isEqualTo("external-1");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "RUNNING"})
    void pollingUnfinishedTasksDoesNotDownloadAnything(String status) {
        taskResponse("{\"task_status\":\"" + status + "\"}");
        assertThat(asr.queryTask("id")).isEqualTo(new AsrTaskResult(AsrTaskStatus.RUNNING, java.util.List.of(), null));
        server.verify();
    }

    @Test
    void readsSignedResultWithoutBearerAndBuildsChronologicalOneBasedAnchors() {
        completedTask();
        server.expect(requestTo(RESULT)).andExpect(headerDoesNotExist("Authorization")).andRespond(withSuccess("""
                {"transcripts":[{"sentences":[
                  {"text":" 答复 ","speaker_id":1,"begin_time":90,"end_time":240},{"text":" "}]},
                  {"sentences":[{"text":"问题","begin_time":0,"end_time":80}]}]}
                """, MediaType.APPLICATION_OCTET_STREAM));
        var result = asr.queryTask("id");
        assertThat(result.status()).isEqualTo(AsrTaskStatus.SUCCEEDED);
        assertThat(result.segments()).containsExactly(new AsrSegment(1, "unknown", 0, 80, "问题"),
                new AsrSegment(2, "1", 90, 240, "答复"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"task_status\":\"FAILED\",\"code\":\"InvalidFile\",\"message\":\"private URL\"}",
            "{\"task_status\":\"SUCCEEDED\",\"results\":[{\"subtask_status\":\"FAILED\",\"code\":\"InvalidFile\"}]}"})
    void reportsTaskOrFileFailureWithoutLeakingProviderPayload(String output) {
        taskResponse(output);
        var result = asr.queryTask("id");
        assertThat(result.status()).isEqualTo(AsrTaskStatus.FAILED);
        assertThat(result.errorMessage()).contains("InvalidFile").doesNotContain("private URL");
        assertThat(result.segments()).isEmpty();
        server.verify();
    }

    @Test
    void rejectsIncompleteTimestampInsteadOfInventingAnAnchor() {
        completedTask();
        server.expect(requestTo(RESULT)).andRespond(withSuccess("""
                {"transcripts":[{"sentences":[{"text":"句子","end_time":80}]}]}
                """, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> asr.queryTask("id")).hasMessageContaining("时间无效");
        server.verify();
    }

    @Test
    void failedDownloadDoesNotExposeSignedUrl() {
        completedTask();
        server.expect(requestTo(RESULT)).andRespond(withServerError());
        assertThatThrownBy(() -> asr.queryTask("id")).hasMessage("DashScope HTTP 500").hasNoCause();
        server.verify();
    }

    private void completedTask() {
        taskResponse("""
                {"task_status":"SUCCEEDED","results":[{"subtask_status":"SUCCEEDED","transcription_url":"%s"}]}
                """.formatted(RESULT));
    }

    private void taskResponse(String output) {
        server.expect(requestTo(BASE + "/tasks/id")).andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer test"))
                .andRespond(withSuccess("{\"output\":" + output + "}", MediaType.APPLICATION_JSON));
    }
}

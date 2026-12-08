package com.interviewreplay.integration.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.config.DeepSeekProperties;
import com.interviewreplay.integration.ExternalApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DeepSeekLlmClientTest {
    private static final String BASE = "https://llm.example/v1";
    private static final List<TranscriptPromptLine> LINES = List.of(new TranscriptPromptLine(12, "0", "问题"),
            new TranscriptPromptLine(15, "1", "答复"));
    private final ObjectMapper json = new ObjectMapper();
    private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final DeepSeekLlmClient llm;

    DeepSeekLlmClientTest() {
        var props = new DeepSeekProperties();
        props.setApiKey("fixture");
        props.setModel("test-model");
        llm = new DeepSeekLlmClient(props, json, builder);
    }

    @Test
    void returnsOnlyPatchedFieldsAndTokenUsage() throws Exception {
        respond("stop", """
                {"patches":[{"seq_id":12,"speaker_id":"1"},{"seq_id":15,"edited_text":"Redis"}]}
                """);
        assertThat(llm.proofreadTranscript(LINES)).isEqualTo(new ProofreadResult(List.of(
                new TranscriptPatch(12, "1", null), new TranscriptPatch(15, null, "Redis")), 60, 14));
        server.verify();
    }

    @Test
    void acceptsEmptyPatchList() throws Exception {
        respond("stop", "{\"patches\":[]}");
        assertThat(llm.proofreadTranscript(LINES).patches()).isEmpty();
        server.verify();
    }

    @Test
    void mapsFlatQaWithChineseCategoryAndExactAnchors() throws Exception {
        respond("stop", """
                {"qa_list":[{"category":"基础知识","question":"问题","answer_summary":"答复","start_seq_id":12,"end_seq_id":15}]}
                """);
        assertThat(llm.extractQaList(LINES)).isEqualTo(new QaExtractResult(List.of(
                new ExtractedQa(QaCategory.FUNDAMENTALS, "问题", "答复", 12, 15)), 60, 14, "stop"));
        server.verify();
    }

    @Test
    void usesGradPromptAndInjectsSpeakerMappingAndNormalizesCrossSceneCategory() throws Exception {
        String content = """
                {"qa_list":[
                  {"category":"英语口试","question":"Introduce your research","answer_summary":"Discussed NLP project","start_seq_id":12,"end_seq_id":15},
                  {"category":"基础知识","question":"解释梯度消失","answer_summary":"链式法则连乘导致梯度趋近零","start_seq_id":12,"end_seq_id":15}
                ]}
                """;
        var response = Map.of(
                "choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", content))),
                "usage", Map.of("prompt_tokens", 80, "completion_tokens", 30));
        server.expect(requestTo(BASE + "/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].content").value(org.hamcrest.Matchers.containsString("研究生推免")))
                .andExpect(jsonPath("$.messages[0].content").value(org.hamcrest.Matchers.containsString("英语口试")))
                .andExpect(jsonPath("$.messages[1].content").value(org.hamcrest.Matchers.startsWith("说话人角色映射：S0=主考官，S1=考生\n")))
                .andRespond(withSuccess(json.writeValueAsString(response), MediaType.APPLICATION_JSON));

        QaExtractResult result = llm.extractQaList(
                LINES, InterviewType.GRAD_RECOMMENDATION, Map.of("1", "考生", "0", "主考官"));

        assertThat(result.items()).containsExactly(
                new ExtractedQa(QaCategory.ENGLISH_TEST, "Introduce your research", "Discussed NLP project", 12, 15),
                new ExtractedQa(QaCategory.MAJOR_FUNDAMENTALS, "解释梯度消失", "链式法则连乘导致梯度趋近零", 12, 15));
        server.verify();
    }

    @Test
    void usesGradProofreadPromptWhenSceneIsGradRecommendation() throws Exception {
        var response = Map.of(
                "choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", "{\"patches\":[]}"))),
                "usage", Map.of("prompt_tokens", 40, "completion_tokens", 5));
        server.expect(requestTo(BASE + "/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].content").value(org.hamcrest.Matchers.containsString("研究生推免")))
                .andRespond(withSuccess(json.writeValueAsString(response), MediaType.APPLICATION_JSON));

        assertThat(llm.proofreadTranscript(LINES, InterviewType.GRAD_RECOMMENDATION).patches()).isEmpty();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"qa_list\":[]}", "{\"qa_list\":["})
    void rejectsLengthEvenIfTruncatedResultLooksValid(String content) throws Exception {
        respond("length", content);
        assertThatThrownBy(() -> llm.extractQaList(LINES)).hasMessageContaining("截断");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{\"qa_list\":{}}", "{\"qa_list\":[]} trailing",
            "{\"qa_list\":[{\"start_seq_id\":13,\"end_seq_id\":15}]}",
            "{\"qa_list\":[{\"start_seq_id\":15,\"end_seq_id\":12}]}",
            "{\"qa_list\":[{\"start_seq_id\":12,\"end_seq_id\":15,\"category\":\"八股基础\"}]}"})
    void rejectsMalformedJsonStructureUnknownCategoryAndInvalidAnchors(String content) throws Exception {
        respond("stop", content);
        assertThatThrownBy(() -> llm.extractQaList(LINES))
                .isInstanceOfAny(IllegalStateException.class, IllegalArgumentException.class, ExternalApiException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"patches\":[{\"seq_id\":12}]}", "{\"patches\":[{\"seq_id\":13,\"edited_text\":\"a\"}]}",
            "{\"patches\":[{\"seq_id\":12,\"speaker_id\":\"1\"},{\"seq_id\":12,\"edited_text\":\"b\"}]}"})
    void rejectsUnusablePatches(String content) throws Exception {
        respond("stop", content);
        assertThatThrownBy(() -> llm.proofreadTranscript(LINES)).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void redactsProviderErrorBodyAndPreservesCause() {
        server.expect(requestTo(BASE + "/chat/completions")).andRespond(withServerError().body("private transcript"));
        assertThatThrownBy(() -> llm.extractQaList(LINES))
                .isInstanceOf(ExternalApiException.class)
                .hasMessage("DeepSeek HTTP 500")
                .hasCauseInstanceOf(RestClientResponseException.class)
                .satisfies(ex -> {
                    ExternalApiException apiEx = (ExternalApiException) ex;
                    assertThat(apiEx.getProvider()).isEqualTo("deepseek");
                    assertThat(apiEx.getOperation()).isEqualTo("extractQaList");
                    assertThat(apiEx.getHttpStatus()).isEqualTo(500);
                    assertThat(apiEx.isRetryable()).isTrue();
                    assertThat(apiEx.getMessage()).doesNotContain("private transcript");
                });
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503, 504})
    void marksTransientHttpErrorsRetryable(int status) {
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(withStatus(HttpStatus.valueOf(status)));
        assertThatThrownBy(() -> llm.proofreadTranscript(LINES))
                .isInstanceOf(ExternalApiException.class)
                .hasCauseInstanceOf(RestClientResponseException.class)
                .satisfies(ex -> {
                    ExternalApiException apiEx = (ExternalApiException) ex;
                    assertThat(apiEx.getHttpStatus()).isEqualTo(status);
                    assertThat(apiEx.isRetryable()).isTrue();
                });
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404})
    void marksClientErrorsNonRetryable(int status) {
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(withStatus(HttpStatus.valueOf(status)));
        assertThatThrownBy(() -> llm.proofreadTranscript(LINES))
                .isInstanceOf(ExternalApiException.class)
                .hasCauseInstanceOf(RestClientResponseException.class)
                .satisfies(ex -> {
                    ExternalApiException apiEx = (ExternalApiException) ex;
                    assertThat(apiEx.getHttpStatus()).isEqualTo(status);
                    assertThat(apiEx.isRetryable()).isFalse();
                });
        server.verify();
    }

    @Test
    void preservesCauseAndMarksReadTimeoutNonRetryable() {
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(request -> {
                    throw new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out"));
                });
        assertThatThrownBy(() -> llm.extractQaList(LINES))
                .isInstanceOf(ExternalApiException.class)
                .hasRootCauseInstanceOf(SocketTimeoutException.class)
                .satisfies(ex -> assertThat(((ExternalApiException) ex).isRetryable()).isFalse());
        server.verify();
    }

    @Test
    void preservesCauseAndMarksConnectExceptionRetryable() {
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(request -> {
                    throw new ResourceAccessException("I/O error", new ConnectException("Connection refused"));
                });
        assertThatThrownBy(() -> llm.extractQaList(LINES))
                .isInstanceOf(ExternalApiException.class)
                .hasRootCauseInstanceOf(ConnectException.class)
                .satisfies(ex -> assertThat(((ExternalApiException) ex).isRetryable()).isTrue());
        server.verify();
    }

    @Test
    void preservesCauseAndMarksInvalidJsonNonRetryable() throws Exception {
        respond("stop", "{not-json");
        assertThatThrownBy(() -> llm.extractQaList(LINES))
                .isInstanceOf(ExternalApiException.class)
                .hasCauseInstanceOf(JsonProcessingException.class)
                .satisfies(ex -> assertThat(((ExternalApiException) ex).isRetryable()).isFalse());
        server.verify();
    }

    private void respond(String reason, String content) throws Exception {
        String body = json.writeValueAsString(Map.of("choices", List.of(Map.of("finish_reason", reason,
                        "message", Map.of("content", content))), "usage", Map.of("prompt_tokens", 60, "completion_tokens", 14)));
        server.expect(requestTo(BASE + "/chat/completions")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer fixture")).andExpect(jsonPath("$.model").value("test-model"))
                .andExpect(jsonPath("$.response_format.type").value("json_object"))
                .andExpect(jsonPath("$.messages[1].content").value("[12] [S0] 问题\n[15] [S1] 答复"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }
}

package com.interviewreplay.integration.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.config.DeepSeekProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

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
        assertThatThrownBy(() -> llm.extractQaList(LINES)).isInstanceOfAny(IllegalStateException.class, IllegalArgumentException.class);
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
    void redactsProviderErrorBody() {
        server.expect(requestTo(BASE + "/chat/completions")).andRespond(withServerError().body("private transcript"));
        assertThatThrownBy(() -> llm.extractQaList(LINES)).hasMessage("DeepSeek HTTP 500").hasNoCause();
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

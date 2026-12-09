package com.interviewreplay.integration.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.config.DeepSeekProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class SummaryLlmClientTest {

    private ObjectMapper mapper;
    private DeepSeekProperties properties;
    private MockRestServiceServer server;
    private DeepSeekLlmClient client;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        properties = new DeepSeekProperties();
        properties.setApiKey("test-key");
        properties.setBaseUrl("https://api.deepseek.test");
        properties.setModel("deepseek-chat");
        properties.setSummaryMaxInputChars(60000);

        RestClient.Builder builder = RestClient.builder().baseUrl(properties.getBaseUrl());
        server = MockRestServiceServer.bindTo(builder).build();
        client = new DeepSeekLlmClient(properties, mapper, builder);
    }

    @Test
    void generateSummaryParsesTechInterviewResponseWithEmptyReviewClues() throws Exception {
        String contentJson = """
                {
                  "overview": "本场技术面试聚焦并发编程与系统可靠性设计。",
                  "chapters": [
                    {"title": "自我介绍", "summary": "候选人介绍背景与项目。", "start_seq_id": 1, "end_seq_id": 2},
                    {"title": "技术深挖", "summary": "讨论线程池与消息可靠性。", "start_seq_id": 3, "end_seq_id": 4}
                  ],
                  "topic_groups": [
                    {"name": "Java并发", "points": ["线程池", "线程池", "锁机制"]}
                  ],
                  "follow_ups": {
                    "explicit_items": [
                      {"text": "确认到岗时间", "start_seq_id": 4}
                    ],
                    "review_clues": []
                  }
                }
                """;
        String envelope = mapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", contentJson))),
                "usage", Map.of("prompt_tokens", 1200, "completion_tokens", 350)));

        server.expect(requestTo("https://api.deepseek.test/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("技术面试复盘整理助手")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("S0=面试官")))
                .andRespond(withSuccess(envelope, MediaType.APPLICATION_JSON));

        List<TranscriptPromptLine> lines = List.of(
                new TranscriptPromptLine(1, "0", "请先做个自我介绍"),
                new TranscriptPromptLine(2, "1", "我叫张三，做过Java后端项目"),
                new TranscriptPromptLine(3, "0", "聊聊线程池和RocketMQ"),
                new TranscriptPromptLine(4, "1", "好的，到岗时间我下周确认"));

        SummaryGenerateResult result = client.generateSummary(
                lines, InterviewType.TECH_JOB, Map.of("0", "面试官", "1", "候选人"));

        server.verify();
        assertThat(result.overview()).isEqualTo("本场技术面试聚焦并发编程与系统可靠性设计。");
        assertThat(result.chapters()).hasSize(2);
        assertThat(result.topicGroups()).hasSize(1);
        assertThat(result.topicGroups().get(0).points()).containsExactly("线程池", "锁机制");
        assertThat(result.explicitItems()).hasSize(1);
        assertThat(result.explicitItems().get(0).startSeqId()).isEqualTo(4);
        assertThat(result.explicitItems().get(0).endSeqId()).isEqualTo(4);
        assertThat(result.reviewClues()).isEmpty();
        assertThat(result.promptVersion()).isEqualTo(DeepSeekLlmClient.SUMMARY_PROMPT_VERSION);
        assertThat(result.promptTokens()).isEqualTo(1200);
        assertThat(result.completionTokens()).isEqualTo(350);
    }

    @Test
    void generateSummaryRoutesGradPromptAndParsesReviewClues() throws Exception {
        String contentJson = """
                {
                  "overview": "本场推免复试围绕科研项目与专业课基础展开。",
                  "chapters": [
                    {"title": "科研与专业课交流", "summary": "多位老师接力追问论文细节。", "start_seq_id": 1, "end_seq_id": 2}
                  ],
                  "topic_groups": [
                    {"name": "专业课基础", "points": ["操作系统", "计算机网络"]}
                  ],
                  "follow_ups": {
                    "explicit_items": [],
                    "review_clues": [
                      {"text": "复盘虚拟内存页表机制", "evidence": "追问多级页表开销时回答中断", "start_seq_id": 2, "end_seq_id": 2}
                    ]
                  }
                }
                """;
        String envelope = mapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", contentJson))),
                "usage", Map.of("prompt_tokens", 800, "completion_tokens", 210)));

        server.expect(requestTo("https://api.deepseek.test/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("研究生推免")))
                .andRespond(withSuccess(envelope, MediaType.APPLICATION_JSON));

        SummaryGenerateResult result = client.generateSummary(
                List.of(
                        new TranscriptPromptLine(1, "0", "请介绍你的科研工作"),
                        new TranscriptPromptLine(2, "1", "关于多级页表我有点记不清了")),
                InterviewType.GRAD_RECOMMENDATION,
                Map.of("0", "评审老师", "1", "考生"));

        server.verify();
        assertThat(result.reviewClues()).hasSize(1);
        assertThat(result.reviewClues().get(0).evidence()).contains("多级页表");
    }

    @Test
    void generateSummaryRejectsOversizedTranscriptBeforeCallingApi() {
        properties.setSummaryMaxInputChars(30);
        List<TranscriptPromptLine> lines = List.of(
                new TranscriptPromptLine(1, "0", "这是一段超过三十个字符上限的测试逐字稿文本内容用于验证前置拒绝逻辑"));

        assertThatThrownBy(() -> client.generateSummary(lines, InterviewType.TECH_JOB, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("超过单次智能摘要上限");
        server.verify();
    }

    @Test
    void generateSummaryRejectsInvalidAnchorAndTruncatedOutput() throws Exception {
        String truncated = mapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("finish_reason", "length", "message", Map.of("content", "{}")))));
        server.expect(requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withSuccess(truncated, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.generateSummary(
                List.of(new TranscriptPromptLine(1, "0", "你好")), InterviewType.TECH_JOB, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("截断");
        server.verify();
    }
}

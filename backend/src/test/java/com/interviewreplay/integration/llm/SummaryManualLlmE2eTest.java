package com.interviewreplay.integration.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.config.DeepSeekProperties;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.pipeline.SummaryExecutor;
import com.interviewreplay.service.TranscriptService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Tier 3 real DeepSeek LLM API E2E verification test (excluded from default mvn test via @Tag("manual-llm")).
 * Covers both TECH_JOB and GRAD_RECOMMENDATION scenes with desensitized sample transcripts.
 */
@Tag("manual-llm")
class SummaryManualLlmE2eTest {

    private DeepSeekLlmClient client;

    @BeforeEach
    void setUp() throws IOException {
        Map<String, String> env = loadDotEnv();
        String apiKey = System.getenv("DEEPSEEK_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            apiKey = env.get("DEEPSEEK_API_KEY");
        }
        assumeTrue(apiKey != null && !apiKey.isBlank(), "DEEPSEEK_API_KEY not configured");

        DeepSeekProperties props = new DeepSeekProperties();
        props.setApiKey(apiKey);
        props.setBaseUrl(env.getOrDefault("DEEPSEEK_BASE_URL", "https://api.deepseek.com"));
        props.setModel(env.getOrDefault("DEEPSEEK_MODEL", "deepseek-chat"));
        props.setSummaryMaxInputChars(60000);
        client = new DeepSeekLlmClient(props, new ObjectMapper());
    }

    @Test
    void realDeepSeekGeneratesValidSmartSummaryForTechJobScene() {
        List<TranscriptSegment> segments = List.of(
                seg(1, 0, 15000, "0", "你好，请先做一个简单的自我介绍，重点说说你的核心后端项目。"),
                seg(2, 16000, 65000, "1", "你好面试官，我叫林同学，计算机专业硕士在读。我做了一个面试录音复盘系统，采用 Spring Boot、MySQL、Redis 和 RocketMQ 处理异步转写和分析任务。"),
                seg(3, 66000, 82000, "0", "你在项目里怎么保证 RocketMQ 消费端幂等和任务不丢失的？"),
                seg(4, 83000, 140000, "1", "生产端先落库再异步发送，有定时补偿任务扫描未发送记录；消费端用 MySQL CAS 抢占任务并递增 execution_version 防脑裂。"),
                seg(5, 141000, 160000, "0", "那 MySQL 在 RR 隔离级别下，间隙锁在什么情况下容易引发死锁？"),
                seg(6, 161000, 190000, "1", "呃……间隙锁会锁住范围间隙，具体两个事务交叉插入引发死锁的加锁顺序我记得不太清楚了，回头我再系统复习一下。"),
                seg(7, 191000, 210000, "0", "没关系。最后你有什么想问我的吗？另外如果你通过了，大概什么时候可以来实习，能实习多久？"),
                seg(8, 211000, 240000, "1", "请问团队目前主要负责哪块业务？我最快下个月初可以到岗，具体可实习时长我明天和导师确认后回复 HR。"));

        SummaryGenerateResult raw = client.generateSummary(
                toPromptLines(segments),
                InterviewType.TECH_JOB,
                Map.of("0", "面试官", "1", "候选人"));

        SummaryContent validated = validateViaExecutor(raw, segments);
        assertThat(validated.overview()).isNotBlank();
        assertThat(validated.chapters()).isNotEmpty();
        assertThat(validated.topicGroups()).isNotEmpty();
        assertThat(validated.followUps().explicitItems()).isNotEmpty();
        assertThat(validated.followUps().reviewClues()).isNotEmpty();
        System.out.println("[TECH_JOB REAL LLM SUMMARY] overview=" + validated.overview()
                + ", chapters=" + validated.chapters().size()
                + ", topicGroups=" + validated.topicGroups().size()
                + ", explicitItems=" + validated.followUps().explicitItems().size()
                + ", reviewClues=" + validated.followUps().reviewClues().size()
                + ", tokens=" + raw.promptTokens() + "/" + raw.completionTokens());
    }

    @Test
    void realDeepSeekGeneratesValidSmartSummaryForGradRecommendationScene() {
        List<TranscriptSegment> segments = List.of(
                seg(1, 0, 12000, "0", "同学你好，欢迎参加本学院夏令营复试。请先用英文做一个一分钟自我介绍。"),
                seg(2, 13000, 55000, "1", "Good morning professors. I am a senior majoring in Computer Science. My research interest focuses on distributed systems and large language model inference optimization."),
                seg(3, 56000, 75000, "2", "我看了你的简历，你本科参与了一篇分布式缓存预取的论文，能讲讲你们的核心创新点和实验对比基线吗？"),
                seg(4, 76000, 135000, "1", "我们针对异构负载设计了轻量级访问频率预测器，相比 LRU 和 LFU 在真实 trace 上尾延迟降低了 18%，吞吐提升了 12%。"),
                seg(5, 136000, 152000, "0", "操作系统里进程和线程的本质区别是什么？上下文切换主要开销在哪里？"),
                seg(6, 153000, 195000, "1", "进程是资源分配的基本单位，拥有独立虚拟地址空间；线程是调度的基本单位，共享地址空间。切换开销主要是寄存器保存、内核态切换以及页表切换导致的 TLB 失效。"),
                seg(7, 196000, 215000, "2", "回答很清晰。如果你拿到优秀营员，记得本周五前发邮件把成绩单和论文全文补发给教务老师。"));

        SummaryGenerateResult raw = client.generateSummary(
                toPromptLines(segments),
                InterviewType.GRAD_RECOMMENDATION,
                Map.of("0", "主考官", "1", "考生", "2", "评审老师"));

        SummaryContent validated = validateViaExecutor(raw, segments);
        assertThat(validated.overview()).isNotBlank();
        assertThat(validated.chapters()).isNotEmpty();
        assertThat(validated.topicGroups()).isNotEmpty();
        assertThat(validated.followUps().explicitItems()).isNotEmpty();
        System.out.println("[GRAD_RECOMMENDATION REAL LLM SUMMARY] overview=" + validated.overview()
                + ", chapters=" + validated.chapters().size()
                + ", topicGroups=" + validated.topicGroups().size()
                + ", explicitItems=" + validated.followUps().explicitItems().size()
                + ", reviewClues=" + validated.followUps().reviewClues().size()
                + ", tokens=" + raw.promptTokens() + "/" + raw.completionTokens());
    }

    private static SummaryContent validateViaExecutor(SummaryGenerateResult raw, List<TranscriptSegment> segments) {
        Map<Integer, TranscriptSegment> bySeq = new HashMap<>();
        for (TranscriptSegment s : segments) {
            bySeq.put(s.getSeqId(), s);
        }
        return SummaryExecutor.validateAndBuildContent(
                raw, bySeq, TranscriptService.computeEffectiveEndMsMap(segments));
    }

    private static List<TranscriptPromptLine> toPromptLines(List<TranscriptSegment> segments) {
        return segments.stream()
                .map(s -> new TranscriptPromptLine(s.getSeqId(), s.getSpeakerId(), s.getEditedText()))
                .toList();
    }

    private static TranscriptSegment seg(int seqId, long startMs, long endMs, String speaker, String text) {
        TranscriptSegment s = new TranscriptSegment();
        s.setSeqId(seqId);
        s.setStartMs(startMs);
        s.setEndMs(endMs);
        s.setRawSpeakerId(speaker);
        s.setSpeakerId(speaker);
        s.setRawText(text);
        s.setEditedText(text);
        return s;
    }

    private static Map<String, String> loadDotEnv() throws IOException {
        Map<String, String> map = new HashMap<>();
        for (Path candidate : List.of(Path.of("../.env"), Path.of(".env"))) {
            if (Files.isRegularFile(candidate)) {
                for (String line : Files.readAllLines(candidate)) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) {
                        continue;
                    }
                    int idx = trimmed.indexOf('=');
                    map.put(trimmed.substring(0, idx).trim(), trimmed.substring(idx + 1).trim());
                }
                break;
            }
        }
        return map;
    }
}

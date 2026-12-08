package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.QaSource;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.CreateQaRequest;
import com.interviewreplay.entity.dto.QaDeleted;
import com.interviewreplay.entity.dto.QaFilter;
import com.interviewreplay.entity.dto.QaItem;
import com.interviewreplay.entity.dto.QaList;
import com.interviewreplay.entity.dto.UpdateQaRequest;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class QaAndExportServiceTest {
    @Mock
    private InterviewService interviewService;
    @Mock
    private InterviewRecordMapper interviewRecordMapper;
    @Mock
    private InterviewQaMapper interviewQaMapper;
    @Mock
    private TranscriptSegmentMapper transcriptSegmentMapper;

    private QaService qaService;
    private ExportService exportService;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, InterviewQa.class);
        TableInfoHelper.initTableInfo(assistant, TranscriptSegment.class);
    }

    @BeforeEach
    void setUp() {
        qaService = new QaService(interviewService, interviewRecordMapper, interviewQaMapper, transcriptSegmentMapper);
        exportService = new ExportService(interviewService, interviewQaMapper);
    }

    @Test
    void listQasReturnsFilteredItemsWithMetadata() {
        InterviewRecord record = sampleRecord();
        record.setQaCount(3);
        record.setQaManuallyModified(true);
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);
        when(interviewQaMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(sampleQa(10L)));

        QaList result = qaService.listQas(1L, new QaFilter(QaCategory.PROJECT, true, MasteryStatus.ORGANIZED));

        assertThat(result.qaCount()).isEqualTo(3);
        assertThat(result.qaManuallyModified()).isTrue();
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).category()).isEqualTo(QaCategory.PROJECT);
    }

    @Test
    void createQaResolvesSeqIdTimestampsAndMarksManuallyModified() {
        when(interviewService.requireActiveInterview(1L)).thenReturn(sampleRecord());

        TranscriptSegment startSeg = new TranscriptSegment();
        startSeg.setSeqId(10);
        startSeg.setStartMs(65_000L);
        TranscriptSegment endSeg = new TranscriptSegment();
        endSeg.setSeqId(15);
        endSeg.setEndMs(125_000L);
        when(transcriptSegmentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(startSeg, endSeg);

        InterviewQa lastQa = new InterviewQa();
        lastQa.setSortOrder(4);
        when(interviewQaMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(lastQa);
        doAnswer(inv -> {
            InterviewQa qa = inv.getArgument(0);
            qa.setId(200L);
            return 1;
        }).when(interviewQaMapper).insert(any(InterviewQa.class));
        when(interviewQaMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(5L);

        QaItem created = qaService.createQa(1L, new CreateQaRequest(
                QaCategory.FUNDAMENTALS,
                "ConcurrentHashMap 如何保证线程安全？",
                "CAS + synchronized 锁桶头节点",
                10,
                15,
                "需补充 1.7 与 1.8 对比",
                null,
                true,
                MasteryStatus.ORGANIZED));

        assertThat(created.id()).isEqualTo(200L);
        assertThat(created.sortOrder()).isEqualTo(5);
        assertThat(created.source()).isEqualTo(QaSource.MANUAL);
        assertThat(created.startMs()).isEqualTo(65_000L);
        assertThat(created.endMs()).isEqualTo(125_000L);
        assertThat(created.isStarred()).isTrue();
        verify(interviewRecordMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void createQaRejectsInvalidSeqRange() {
        when(interviewService.requireActiveInterview(1L)).thenReturn(sampleRecord());

        assertThatThrownBy(() -> qaService.createQa(1L, new CreateQaRequest(
                QaCategory.OTHER, "问题", null, 20, 10, null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);
    }

    @Test
    void updateQaAppliesPartialFieldsAndMarksManuallyModified() {
        when(interviewService.requireActiveInterview(1L)).thenReturn(sampleRecord());
        InterviewQa existing = sampleQa(10L);
        when(interviewQaMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        QaItem updated = qaService.updateQa(1L, 10L, new UpdateQaRequest(
                null, null, null, "补充个人复盘笔记", "```java\n// code\n```", true, MasteryStatus.MASTERED, null));

        assertThat(updated.userNotes()).isEqualTo("补充个人复盘笔记");
        assertThat(updated.userReference()).contains("// code");
        assertThat(updated.isStarred()).isTrue();
        assertThat(updated.masteryStatus()).isEqualTo(MasteryStatus.MASTERED);
        verify(interviewQaMapper).updateById(existing);
        verify(interviewRecordMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void deleteQaUpdatesCountAndMarksManuallyModified() {
        when(interviewService.requireActiveInterview(1L)).thenReturn(sampleRecord());
        when(interviewQaMapper.delete(any(LambdaQueryWrapper.class))).thenReturn(1);
        when(interviewQaMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);

        QaDeleted deleted = qaService.deleteQa(1L, 10L);

        assertThat(deleted.deleted()).isTrue();
        assertThat(deleted.qaCount()).isEqualTo(2);
        verify(interviewRecordMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void exportMarkdownProducesObsidianReadyDocument() {
        InterviewRecord record = sampleRecord();
        record.setAudioDurationMs(1_865_000L);
        record.setSummaryNotes("整体聊得很顺畅，反问了团队架构演进。");
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);
        when(interviewQaMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(sampleQa(10L)));

        ExportService.MarkdownExport export = exportService.exportMarkdown(1L);

        assertThat(export.filename()).isEqualTo("美团-后端开发-技术一面-面试复盘.md");
        assertThat(export.content())
                .contains("company: \"美团\"")
                .contains("# 美团 - 后端开发（技术一面）面试复盘")
                .contains("## 整场面试总结")
                .contains("整体聊得很顺畅")
                .contains("### 1. ⭐ 如何解决缓存击穿？")
                .contains("分类**：项目深挖")
                .contains("掌握状态**：已整理")
                .contains("原声定位**：01:05 - 02:10")
                .contains("个人复盘笔记")
                .contains("参考回答 / 代码补充");
    }

    @Test
    void exportMarkdownAdaptsLabelsAndFilenameForGradRecommendation() {
        InterviewRecord record = sampleRecord();
        record.setCompany("清华大学 计算机系");
        record.setPosition("计算机学硕 / 系统结构");
        record.setRoundName("预推免综合面试");
        record.setInterviewType(InterviewType.GRAD_RECOMMENDATION);
        record.setAudioDurationMs(1_200_000L);
        record.setSummaryNotes("英语口试较顺畅，科研项目追问了实验消融细节。");
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);

        InterviewQa qa = sampleQa(11L);
        qa.setCategory(QaCategory.RESEARCH_PROJECT);
        qa.setQuestion("请介绍你的论文核心创新点与消融实验结果。");
        qa.setUserReference("论文 Section 4.2 消融表格要点");
        when(interviewQaMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(qa));

        ExportService.MarkdownExport export = exportService.exportMarkdown(1L);

        assertThat(export.filename()).isEqualTo("清华大学_计算机系-计算机学硕_系统结构-预推免综合面试-推免复盘.md");
        assertThat(export.content())
                .contains("scene: \"推免面试\"")
                .contains("institution: \"清华大学 计算机系\"")
                .contains("major: \"计算机学硕 / 系统结构\"")
                .contains("  - 推免复盘")
                .contains("# 清华大学 计算机系 - 计算机学硕 / 系统结构（预推免综合面试）推免复盘")
                .contains("- **院校/院系**：清华大学 计算机系")
                .contains("- **专业/方向**：计算机学硕 / 系统结构")
                .contains("- **面试环节**：预推免综合面试")
                .contains("- **复试结果**：已通过（优营/拟录取）")
                .contains("## 整场复试总结")
                .contains("分类**：科研项目")
                .contains("**参考资料 / 补充要点**")
                .doesNotContain("参考回答 / 代码补充");
    }

    @Test
    void qaCategorySupportsGradSubsetAndCrossSceneNormalization() {
        assertThat(QaCategory.forType(InterviewType.TECH_JOB))
                .containsExactly(
                        QaCategory.SELF_INTRODUCTION,
                        QaCategory.PROJECT,
                        QaCategory.FUNDAMENTALS,
                        QaCategory.SYSTEM_DESIGN,
                        QaCategory.ALGORITHMS,
                        QaCategory.CANDIDATE_QUESTIONS,
                        QaCategory.OTHER);
        assertThat(QaCategory.forType(InterviewType.GRAD_RECOMMENDATION))
                .containsExactly(
                        QaCategory.SELF_INTRODUCTION,
                        QaCategory.ENGLISH_TEST,
                        QaCategory.RESEARCH_PROJECT,
                        QaCategory.MAJOR_FUNDAMENTALS,
                        QaCategory.COMPREHENSIVE_PLAN,
                        QaCategory.CANDIDATE_QUESTIONS,
                        QaCategory.OTHER);

        assertThat(QaCategory.normalizeForType(QaCategory.FUNDAMENTALS, InterviewType.GRAD_RECOMMENDATION))
                .isEqualTo(QaCategory.MAJOR_FUNDAMENTALS);
        assertThat(QaCategory.normalizeForType(QaCategory.PROJECT, InterviewType.GRAD_RECOMMENDATION))
                .isEqualTo(QaCategory.RESEARCH_PROJECT);
        assertThat(QaCategory.normalizeForType(QaCategory.RESEARCH_PROJECT, InterviewType.TECH_JOB))
                .isEqualTo(QaCategory.PROJECT);
        assertThat(QaCategory.normalizeForType(QaCategory.MAJOR_FUNDAMENTALS, InterviewType.TECH_JOB))
                .isEqualTo(QaCategory.FUNDAMENTALS);
    }

    private InterviewRecord sampleRecord() {
        InterviewRecord record = new InterviewRecord();
        record.setId(1L);
        record.setCompany("美团");
        record.setPosition("后端开发");
        record.setRoundName("技术一面");
        record.setInterviewTime(LocalDateTime.of(2026, 12, 2, 19, 0));
        record.setResultStatus(ResultStatus.PASSED);
        record.setQaCount(1);
        record.setQaManuallyModified(false);
        return record;
    }

    private InterviewQa sampleQa(Long id) {
        InterviewQa qa = new InterviewQa();
        qa.setId(id);
        qa.setInterviewId(1L);
        qa.setSortOrder(1);
        qa.setCategory(QaCategory.PROJECT);
        qa.setQuestion("如何解决缓存击穿？");
        qa.setAnswerSummary("互斥锁 + 逻辑过期");
        qa.setStartSeqId(5);
        qa.setEndSeqId(8);
        qa.setStartMs(65_000L);
        qa.setEndMs(130_000L);
        qa.setUserNotes("下次结合实际 QPS 数据讲");
        qa.setUserReference("Redisson 分布式锁伪代码");
        qa.setIsStarred(true);
        qa.setMasteryStatus(MasteryStatus.ORGANIZED);
        qa.setSource(QaSource.AI);
        return qa;
    }
}

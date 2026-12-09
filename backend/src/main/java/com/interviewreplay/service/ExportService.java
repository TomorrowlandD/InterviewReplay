package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class ExportService {
    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final InterviewService interviewService;
    private final InterviewQaMapper interviewQaMapper;
    private final InterviewSummaryMapper interviewSummaryMapper;

    public ExportService(InterviewService interviewService, InterviewQaMapper interviewQaMapper) {
        this(interviewService, interviewQaMapper, null);
    }

    @Autowired
    public ExportService(
            InterviewService interviewService,
            InterviewQaMapper interviewQaMapper,
            InterviewSummaryMapper interviewSummaryMapper) {
        this.interviewService = interviewService;
        this.interviewQaMapper = interviewQaMapper;
        this.interviewSummaryMapper = interviewSummaryMapper;
    }

    public record MarkdownExport(String filename, String content) {
    }

    public MarkdownExport exportMarkdown(Long interviewId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        List<InterviewQa> qas = interviewQaMapper.selectList(
                Wrappers.<InterviewQa>lambdaQuery()
                        .eq(InterviewQa::getInterviewId, interviewId)
                        .orderByAsc(InterviewQa::getSortOrder)
                        .orderByAsc(InterviewQa::getId));
        InterviewSummary summary = interviewSummaryMapper == null
                ? null
                : interviewSummaryMapper.selectOne(
                        Wrappers.<InterviewSummary>lambdaQuery()
                                .eq(InterviewSummary::getInterviewId, interviewId));

        String filename = buildFilename(record);
        String content = renderMarkdown(record, qas, summary);
        return new MarkdownExport(filename, content);
    }

    private String buildFilename(InterviewRecord record) {
        boolean isGrad = InterviewType.orDefault(record.getInterviewType()) == InterviewType.GRAD_RECOMMENDATION;
        String raw = String.join("-",
                sanitizeSegment(record.getCompany()),
                sanitizeSegment(record.getPosition()),
                sanitizeSegment(record.getRoundName()),
                isGrad ? "推免复盘" : "面试复盘");
        return raw + ".md";
    }

    private String sanitizeSegment(String value) {
        if (value == null || value.isBlank()) {
            return "未命名";
        }
        return value.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    private String renderMarkdown(InterviewRecord record, List<InterviewQa> qas, InterviewSummary summary) {
        boolean isGrad = InterviewType.orDefault(record.getInterviewType()) == InterviewType.GRAD_RECOMMENDATION;
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        if (isGrad) {
            sb.append("scene: ").append(yamlScalar(InterviewType.GRAD_RECOMMENDATION.label())).append('\n');
            sb.append("institution: ").append(yamlScalar(record.getCompany())).append('\n');
            sb.append("major: ").append(yamlScalar(record.getPosition())).append('\n');
            sb.append("round: ").append(yamlScalar(record.getRoundName())).append('\n');
        } else {
            sb.append("company: ").append(yamlScalar(record.getCompany())).append('\n');
            sb.append("position: ").append(yamlScalar(record.getPosition())).append('\n');
            sb.append("round: ").append(yamlScalar(record.getRoundName())).append('\n');
        }
        if (record.getInterviewTime() != null) {
            sb.append("interview_time: ").append(yamlScalar(record.getInterviewTime().format(DATE_TIME_FORMATTER))).append('\n');
        }
        sb.append("result: ").append(formatResultStatus(record.getResultStatus(), isGrad)).append('\n');
        sb.append("qa_count: ").append(qas.size()).append('\n');
        sb.append("tags:\n");
        sb.append("  - ").append(isGrad ? "推免复盘" : "面试复盘").append('\n');
        sb.append("---\n\n");

        sb.append("# ")
                .append(record.getCompany())
                .append(" - ")
                .append(record.getPosition())
                .append("（")
                .append(record.getRoundName())
                .append(isGrad ? "）推免复盘\n\n" : "）面试复盘\n\n");

        sb.append("## 基本信息\n\n");
        if (isGrad) {
            sb.append("- **院校/院系**：").append(record.getCompany()).append('\n');
            sb.append("- **专业/方向**：").append(record.getPosition()).append('\n');
            sb.append("- **面试环节**：").append(record.getRoundName()).append('\n');
            if (record.getInterviewTime() != null) {
                sb.append("- **复试时间**：").append(record.getInterviewTime().format(DATE_TIME_FORMATTER)).append('\n');
            }
            sb.append("- **复试结果**：").append(formatResultStatus(record.getResultStatus(), true)).append('\n');
        } else {
            sb.append("- **公司**：").append(record.getCompany()).append('\n');
            sb.append("- **岗位**：").append(record.getPosition()).append('\n');
            sb.append("- **轮次**：").append(record.getRoundName()).append('\n');
            if (record.getInterviewTime() != null) {
                sb.append("- **面试时间**：").append(record.getInterviewTime().format(DATE_TIME_FORMATTER)).append('\n');
            }
            sb.append("- **面试结果**：").append(formatResultStatus(record.getResultStatus(), false)).append('\n');
        }
        if (record.getAudioDurationMs() != null && record.getAudioDurationMs() > 0) {
            sb.append("- **录音时长**：").append(formatDuration(record.getAudioDurationMs())).append('\n');
        }
        sb.append("- **问答总数**：").append(qas.size()).append("\n\n");

        if (summary != null && summary.getContentJson() != null) {
            renderSmartSummarySection(sb, summary.getContentJson());
        }

        if (record.getSummaryNotes() != null && !record.getSummaryNotes().isBlank()) {
            sb.append(isGrad ? "## 整场复试总结\n\n" : "## 整场面试总结\n\n");
            sb.append(record.getSummaryNotes().trim()).append("\n\n");
        }

        sb.append("## 结构化问答复盘\n\n");
        if (qas.isEmpty()) {
            sb.append("> 暂无结构化问答记录。\n");
            return sb.toString();
        }

        int index = 1;
        for (InterviewQa qa : qas) {
            sb.append("### ")
                    .append(index++)
                    .append(". ")
                    .append(Boolean.TRUE.equals(qa.getIsStarred()) ? "⭐ " : "")
                    .append(qa.getQuestion())
                    .append("\n\n");

            sb.append("- **分类**：").append(qa.getCategory() != null ? qa.getCategory().label() : "其他").append('\n');
            sb.append("- **掌握状态**：").append(formatMasteryStatus(qa.getMasteryStatus())).append('\n');
            if (qa.getStartMs() != null) {
                sb.append("- **原声定位**：").append(formatTimeRange(qa.getStartMs(), qa.getEndMs())).append('\n');
            }
            sb.append('\n');

            if (qa.getAnswerSummary() != null && !qa.getAnswerSummary().isBlank()) {
                sb.append("**原始回答要点**\n\n");
                sb.append(qa.getAnswerSummary().trim()).append("\n\n");
            }
            if (qa.getUserNotes() != null && !qa.getUserNotes().isBlank()) {
                sb.append("**个人复盘笔记**\n\n");
                sb.append(qa.getUserNotes().trim()).append("\n\n");
            }
            if (qa.getUserReference() != null && !qa.getUserReference().isBlank()) {
                sb.append(isGrad ? "**参考资料 / 补充要点**\n\n" : "**参考回答 / 代码补充**\n\n");
                sb.append(qa.getUserReference().trim()).append("\n\n");
            }
        }
        return sb.toString();
    }

    private void renderSmartSummarySection(StringBuilder sb, SummaryContent content) {
        sb.append("## 智能摘要\n\n");
        if (content.overview() != null && !content.overview().isBlank()) {
            sb.append("### 面试总结\n\n");
            sb.append(content.overview().trim()).append("\n\n");
        }
        if (content.chapters() != null && !content.chapters().isEmpty()) {
            sb.append("### 章节摘要\n\n");
            for (SummaryContent.Chapter ch : content.chapters()) {
                sb.append("- ");
                if (ch.startMs() != null) {
                    sb.append("**").append(formatTimeRange(ch.startMs(), ch.endMs())).append("｜")
                            .append(ch.title()).append("**：");
                } else {
                    sb.append("**").append(ch.title()).append("**：");
                }
                sb.append(ch.summary()).append('\n');
            }
            sb.append('\n');
        }
        if (content.topicGroups() != null && !content.topicGroups().isEmpty()) {
            sb.append("### 核心考察内容\n\n");
            for (SummaryContent.TopicGroup group : content.topicGroups()) {
                if (group.name() == null || group.points() == null || group.points().isEmpty()) {
                    continue;
                }
                sb.append("- **").append(group.name()).append("**：")
                        .append(String.join("、", group.points())).append('\n');
            }
            sb.append('\n');
        }
        if (content.followUps() != null) {
            List<SummaryContent.ExplicitItem> explicitItems = content.followUps().explicitItems() != null
                    ? content.followUps().explicitItems() : List.of();
            List<SummaryContent.ReviewClue> reviewClues = content.followUps().reviewClues() != null
                    ? content.followUps().reviewClues() : List.of();
            if (!explicitItems.isEmpty() || !reviewClues.isEmpty()) {
                sb.append("### 后续关注事项\n\n");
                if (!explicitItems.isEmpty()) {
                    sb.append("**面试中明确提及**\n\n");
                    for (SummaryContent.ExplicitItem item : explicitItems) {
                        sb.append("- ").append(item.text());
                        if (item.startMs() != null) {
                            sb.append("（").append(formatTimeRange(item.startMs(), item.endMs())).append("）");
                        }
                        sb.append('\n');
                    }
                    sb.append('\n');
                }
                if (!reviewClues.isEmpty()) {
                    sb.append("**复习线索**\n\n");
                    for (SummaryContent.ReviewClue clue : reviewClues) {
                        sb.append("- ").append(clue.text());
                        if (clue.startMs() != null) {
                            sb.append("（").append(formatTimeRange(clue.startMs(), clue.endMs())).append("）");
                        }
                        if (clue.evidence() != null && !clue.evidence().isBlank()) {
                            sb.append(" — 依据：").append(clue.evidence());
                        }
                        sb.append('\n');
                    }
                    sb.append('\n');
                }
            }
        }
    }

    private String formatResultStatus(ResultStatus status, boolean isGrad) {
        if (status == null) {
            return "进行中";
        }
        if (isGrad) {
            return switch (status) {
                case PENDING -> "进行中";
                case PASSED -> "已通过（优营/拟录取）";
                case FAILED -> "未通过";
            };
        }
        return switch (status) {
            case PENDING -> "进行中";
            case PASSED -> "已通过";
            case FAILED -> "未通过";
        };
    }

    private String formatMasteryStatus(MasteryStatus status) {
        if (status == null) {
            return "待复盘";
        }
        return switch (status) {
            case TODO -> "待复盘";
            case ORGANIZED -> "已整理";
            case MASTERED -> "已掌握";
        };
    }

    private String formatTimeRange(Long startMs, Long endMs) {
        if (endMs != null && endMs >= startMs) {
            return formatDuration(startMs) + " - " + formatDuration(endMs);
        }
        return formatDuration(startMs);
    }

    private String formatDuration(long ms) {
        long totalSeconds = Math.max(0L, ms / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return String.format("%02d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%02d:%02d", minutes, seconds);
    }

    private String yamlScalar(String value) {
        if (value == null) {
            return "\"\"";
        }
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + escaped + "\"";
    }
}

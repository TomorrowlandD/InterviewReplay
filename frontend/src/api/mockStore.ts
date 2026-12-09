import { ApiError } from '@/api/http'
import { getMockAudioBlobUrl } from '@/api/mockAudio'
import {
  ERROR_CODES,
  type AnalysisStatus,
  type AnalysisStatusResponse,
  type AudioUrlResponse,
  type CreateInterviewPayload,
  type CreateQaPayload,
  type GenerateSummaryPayload,
  type GenerateSummaryResponse,
  type InterviewDetail,
  type InterviewSummary,
  type JobDispatchResponse,
  type LatestJobInfo,
  type ListInterviewsQuery,
  type ListQasQuery,
  type PageResponse,
  type QaItem,
  type QaListResponse,
  type SmartSummaryContent,
  type SmartSummaryView,
  type TranscriptResponse,
  type TranscriptSegment,
  type UpdateInterviewPayload,
  type UpdateQaPayload,
  type UpdateSummaryPayload,
  type UpdateTranscriptPayload,
  type UpdateTranscriptResponse,
} from '@/types/interview'

interface MockInterviewEntry {
  detail: InterviewDetail
  latestJob: LatestJobInfo | null
  segments: TranscriptSegment[]
  qas: QaItem[]
  smartSummary?: SmartSummaryView
}

const nowIso = () => new Date().toISOString().slice(0, 19)

let nextInterviewId = 105
let nextJobId = 500
let nextQaId = 900

function createInitialEntries(): MockInterviewEntry[] {
  const bytedanceSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 3000,
      endMs: 11000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '你好，欢迎参加字节跳动 Java 后端一面，先简单做个自我介绍吧。',
      editSource: 'RAW',
    },
    {
      seqId: 2,
      startMs: 12000,
      endMs: 28000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '面试官你好，我目前在准备后端开发实习，主力技术栈是 Java、Spring Boot 和 MySQL，最近做了两个偏工程落地的项目。',
      editSource: 'AI',
    },
    {
      seqId: 3,
      startMs: 31000,
      endMs: 39000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '先聊一下基础吧，你了解 MySQL InnoDB 里的 MVCC 是怎么实现的吗？',
      editSource: 'AI',
    },
    {
      seqId: 4,
      startMs: 40000,
      endMs: 62000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: 'MVCC 是多版本并发控制，主要依赖每行记录里的隐藏列 trx_id 和 roll_pointer、Undo Log 版本链，以及查询时生成的 Read View。',
      editSource: 'MANUAL',
    },
    {
      seqId: 5,
      startMs: 64000,
      endMs: 73000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '那 Read View 在 RC 和 RR 两个隔离级别下的生成时机有什么区别？能彻底解决幻读吗？',
      editSource: 'AI',
    },
    {
      seqId: 6,
      startMs: 75000,
      endMs: 98000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: 'RC 是每次快照读都重新生成 Read View，RR 是事务第一次快照读时生成并复用；快照读下能避免大部分幻读，但当前读还是需要靠 Next-Key Lock 配合。',
      editSource: 'RAW',
    },
    {
      seqId: 7,
      startMs: 102000,
      endMs: 112000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '你简历里写到异步任务流水线，如果任务刚落库还没进线程池服务就重启了，你怎么保证不卡死？',
      editSource: 'AI',
    },
    {
      seqId: 8,
      startMs: 114000,
      endMs: 138000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '我们在同一个事务里 CAS 更新场次状态并落 analysis_job，事务 afterCommit 后再投递线程池；服务启动时会通过 ApplicationRunner 扫描遗留的 QUEUED 和 RUNNING 任务做恢复或转为可重试失败。',
      editSource: 'AI',
    },
    {
      seqId: 9,
      startMs: 144000,
      endMs: 152000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '差不多就这些，最后你这边有什么想反问我的吗？',
      editSource: 'RAW',
    },
    {
      seqId: 10,
      startMs: 154000,
      endMs: 174000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '想了解一下团队目前核心业务方向、日常实习生主要负责的模块，以及如果能进二面更侧重哪方面的考察。',
      editSource: 'RAW',
    },
  ]

  const bytedanceQas: QaItem[] = [
    {
      id: 801,
      sortOrder: 1,
      category: '自我介绍',
      question: '个人背景与核心项目简介',
      answerSummary: '介绍了 Java / Spring Boot / MySQL 主力技术栈与近期工程项目经历。',
      startSeqId: 1,
      endSeqId: 2,
      startMs: 3000,
      endMs: 28000,
      userNotes: '自我介绍控制在 1 分钟左右节奏不错，下次可以把项目亮点量化。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'MASTERED',
      source: 'AI',
      updatedAt: '2026-12-01T15:30:00',
    },
    {
      id: 802,
      sortOrder: 2,
      category: '基础知识',
      question: 'MySQL InnoDB 的 MVCC 实现原理是什么？',
      answerSummary: '答出了隐藏列 trx_id / roll_pointer、Undo Log 版本链与 Read View 三要素。',
      startSeqId: 3,
      endSeqId: 4,
      startMs: 31000,
      endMs: 62000,
      userNotes: '主干答对了，但没有主动展开 Read View 的 4 个核心字段。',
      userReference: 'm_ids / min_trx_id / max_trx_id / creator_trx_id 可见性判断规则。',
      isStarred: true,
      masteryStatus: 'ORGANIZED',
      source: 'AI',
      updatedAt: '2026-12-01T15:35:00',
    },
    {
      id: 803,
      sortOrder: 3,
      category: '基础知识',
      question: 'Read View 在 RC 与 RR 下的区别，以及能否彻底解决幻读？',
      answerSummary: '区分了 RC 每次读生成与 RR 首次读复用；指出当前读仍需 Next-Key Lock 配合。',
      startSeqId: 5,
      endSeqId: 6,
      startMs: 64000,
      endMs: 98000,
      userNotes: '漏讲了“先快照读再当前读”导致同一事务内幻读的经典边界场景，需要补一下。',
      userReference: 'SELECT ... -> 另一事务 INSERT 提交 -> UPDATE 触发当前读改写 trx_id -> 再次 SELECT 可见。',
      isStarred: true,
      masteryStatus: 'TODO',
      source: 'AI',
      updatedAt: '2026-12-01T15:38:00',
    },
    {
      id: 804,
      sortOrder: 4,
      category: '项目深挖',
      question: '异步任务落库后未进线程池服务重启，如何避免任务卡死？',
      answerSummary: '阐述了同事务 CAS + afterCommit 派发 + ApplicationRunner 启动扫描恢复或转可重试失败态。',
      startSeqId: 7,
      endSeqId: 8,
      startMs: 102000,
      endMs: 138000,
      userNotes: '面试官对启动恢复和 external_task_id 续查反馈很好。',
      userReference: '',
      isStarred: true,
      masteryStatus: 'MASTERED',
      source: 'AI',
      updatedAt: '2026-12-01T15:42:00',
    },
    {
      id: 805,
      sortOrder: 5,
      category: '反问',
      question: '反问团队业务方向与实习生职责',
      answerSummary: '了解了团队核心中台业务及二面偏重场景设计与系统稳定性考察。',
      startSeqId: 9,
      endSeqId: 10,
      startMs: 144000,
      endMs: 174000,
      userNotes: '二面重点准备高并发场景设计与 MySQL 索引调优。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'ORGANIZED',
      source: 'AI',
      updatedAt: '2026-12-01T15:45:00',
    },
  ]

  const meituanSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 5000,
      endMs: 18000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '我们直接看场景题：如果接口下游第三方服务偶发 429 限流，你在后端怎么设计重试与保护？',
      editSource: 'AI',
    },
    {
      seqId: 2,
      startMs: 20000,
      endMs: 46000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '我会先用有界线程池隔离慢 IO，再结合指数退避加抖动做有限次重试，同时把外部任务 ID 持久化，避免重复提交造成重复计费。',
      editSource: 'AI',
    },
    {
      seqId: 3,
      startMs: 50000,
      endMs: 63000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '那如果本地幂等保证了只发一次，但发出去之后网络超时了，还能保证 100% 不重复扣费吗？',
      editSource: 'RAW',
    },
    {
      seqId: 4,
      startMs: 65000,
      endMs: 92000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '如果第三方接口本身不提供幂等键，本地幂等只能大幅降低重复调用风险，无法在数学上 100% 消除超时重试导致的二次计费，必须配合外部任务查单兜底。',
      editSource: 'AI',
    },
  ]

  const antSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 4000,
      endMs: 16000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '介绍一下你在 ResearchAgent 里怎么处理长上下文与工具调用失败的。',
      editSource: 'RAW',
    },
    {
      seqId: 2,
      startMs: 18000,
      endMs: 42000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '我们做了分阶段摘要压缩，同时对工具超时和格式错误做了结构化重试与降级。',
      editSource: 'RAW',
    },
  ]

  const gradSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 3000,
      endMs: 14000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '同学你好，请先用两分钟左右做一段英文自我介绍，重点谈谈你的研究兴趣。',
      editSource: 'AI',
    },
    {
      seqId: 2,
      startMs: 15000,
      endMs: 44000,
      rawSpeakerId: '3',
      speakerId: '3',
      editedText: 'Good morning professors. My research focuses on distributed systems and LLM inference optimization, and I have worked on KV-cache compression during my undergraduate research.',
      editSource: 'AI',
    },
    {
      seqId: 3,
      startMs: 47000,
      endMs: 60000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '你在论文里提到 KV-Cache 稀疏化压缩，在长上下文推理下相比 PagedAttention 主要减少了哪部分显存开销？消融实验怎么做的？',
      editSource: 'AI',
    },
    {
      seqId: 4,
      startMs: 62000,
      endMs: 98000,
      rawSpeakerId: '3',
      speakerId: '3',
      editedText: 'PagedAttention 主要消除碎片化显存浪费，我们的方案在此基础上按注意力权重动态裁剪低贡献 token；消融实验在 16K 长度上对比了吞吐提升与困惑度下降幅度。',
      editSource: 'MANUAL',
    },
    {
      seqId: 5,
      startMs: 102000,
      endMs: 114000,
      rawSpeakerId: '2',
      speakerId: '2',
      editedText: '基础专业课问一个问题：操作系统的虚拟内存里，多级页表和 TLB 是如何配合降低地址翻译开销的？',
      editSource: 'AI',
    },
    {
      seqId: 6,
      startMs: 116000,
      endMs: 142000,
      rawSpeakerId: '3',
      speakerId: '3',
      editedText: '多级页表按需分配避免大连续页表占用物理内存，TLB 缓存高频虚拟页号到物理页框的映射；TLB 命中时无需多级访存，未命中再走页表遍历并回填。',
      editSource: 'AI',
    },
    {
      seqId: 7,
      startMs: 146000,
      endMs: 156000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '最后想了解一下你的读研规划，更倾向于直博还是学硕？对实验室方向有什么期待？',
      editSource: 'RAW',
    },
    {
      seqId: 8,
      startMs: 158000,
      endMs: 176000,
      rawSpeakerId: '3',
      speakerId: '3',
      editedText: '如果方向匹配我愿意考虑直博，希望在系统与 AI 基础设施方向持续做出可落地的开源与论文成果。',
      editSource: 'AI',
    },
  ]

  const gradQas: QaItem[] = [
    {
      id: 811,
      sortOrder: 1,
      category: '英语口试',
      question: '请用英文做自我介绍并阐述研究兴趣',
      answerSummary: '用英文介绍了本科科研经历，聚焦分布式系统与大模型推理优化（KV-Cache 压缩）。',
      startSeqId: 1,
      endSeqId: 2,
      startMs: 3000,
      endMs: 44000,
      userNotes: '语速略快，下次在系统性能指标描述上可以更从容。',
      userReference: 'Key phrase: "reduce memory footprint without degrading long-context accuracy"',
      isStarred: false,
      masteryStatus: 'ORGANIZED',
      source: 'AI',
      updatedAt: '2026-09-18T11:20:00',
    },
    {
      id: 812,
      sortOrder: 2,
      category: '科研项目',
      question: 'KV-Cache 稀疏化压缩相比 PagedAttention 减少了哪部分显存开销？消融实验如何设计？',
      answerSummary: '区分了碎片显存与 token 级语义冗余，说明在 16K 上下文上对比了吞吐与 PPL 指标。',
      startSeqId: 3,
      endSeqId: 4,
      startMs: 47000,
      endMs: 98000,
      userNotes: '评审老师追问了极端长尾任务上的精度损失，需补充 Needle-in-a-Haystack 数据。',
      userReference: '论文 Section 4.2 消融表：保留率 40% 下吞吐 +1.6x，PPL 仅上升 0.12。',
      isStarred: true,
      masteryStatus: 'TODO',
      source: 'AI',
      updatedAt: '2026-09-18T11:25:00',
    },
    {
      id: 813,
      sortOrder: 3,
      category: '专业课基础',
      question: '操作系统中多级页表与 TLB 如何配合降低地址翻译开销？',
      answerSummary: '阐述了多级页表按需分配空间优势与 TLB 命中快路径、未命中回填机制。',
      startSeqId: 5,
      endSeqId: 6,
      startMs: 102000,
      endMs: 142000,
      userNotes: '回答完整，可顺带补充进程切换时 ASID 对 TLB 刷新的优化。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'MASTERED',
      source: 'AI',
      updatedAt: '2026-09-18T11:30:00',
    },
    {
      id: 814,
      sortOrder: 4,
      category: '综合素质',
      question: '读研规划与直博/学硕意向确认',
      answerSummary: '表达了对系统与 AI Infra 方向的长期兴趣及方向匹配下接受直博的意愿。',
      startSeqId: 7,
      endSeqId: 8,
      startMs: 146000,
      endMs: 176000,
      userNotes: '面试后已给目标导师发邮件跟进，反馈积极。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'ORGANIZED',
      source: 'AI',
      updatedAt: '2026-09-18T11:35:00',
    },
  ]

  return [
    {
      detail: {
        id: 104,
        company: '清华大学 计算机系',
        position: '计算机学硕 / 系统结构',
        roundName: '预推免综合面试',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: null,
        interviewTime: '2026-09-18T09:30:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 26_120_000,
        speakerMapping: { '0': '主考官', '1': '评审老师A', '2': '评审老师B', '3': '考生' },
        transcriptVersion: 2,
        qaSourceVersion: 2,
        transcriptStale: false,
        qaManuallyModified: true,
        qaCount: gradQas.length,
        summaryNotes: '三位评审老师轮番提问，覆盖英文口试、科研消融实验、OS 专业课基础与直博意向。科研细节追问较深，需补齐长上下文极端评测指标。',
        createdAt: '2026-09-18T10:40:00',
        updatedAt: '2026-09-18T11:35:00',
      },
      latestJob: {
        id: 404,
        jobType: 'EXTRACT_QA',
        status: 'SUCCEEDED',
        currentStage: 'EXTRACTING',
        errorMessage: null,
        startedAt: '2026-09-18T10:50:00',
        finishedAt: '2026-09-18T10:51:05',
      },
      segments: gradSegments,
      qas: gradQas,
    },
    {
      detail: {
        id: 101,
        company: '字节跳动',
        position: 'Java 后端开发实习生',
        roundName: '一面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: 2,
        interviewTime: '2026-12-01T14:00:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 28_450_120,
        speakerMapping: { '0': '面试官', '1': '候选人' },
        transcriptVersion: 2,
        qaSourceVersion: 2,
        transcriptStale: false,
        qaManuallyModified: true,
        qaCount: bytedanceQas.length,
        summaryNotes: '整体氛围很好，基础问得偏深（MVCC + 幻读边界），项目深挖对状态机和启动自愈认可度高。二面重点准备场景设计。',
        createdAt: '2026-12-01T15:10:00',
        updatedAt: '2026-12-01T15:45:00',
      },
      latestJob: {
        id: 401,
        jobType: 'EXTRACT_QA',
        status: 'SUCCEEDED',
        currentStage: 'EXTRACTING',
        errorMessage: null,
        startedAt: '2026-12-01T15:20:00',
        finishedAt: '2026-12-01T15:21:12',
      },
      segments: bytedanceSegments,
      qas: bytedanceQas,
    },
    {
      detail: {
        id: 102,
        company: '美团',
        position: 'Java 后端开发',
        roundName: '二面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: 2,
        interviewTime: '2026-12-02T10:30:00',
        resultStatus: 'PENDING',
        analysisStatus: 'READY_FOR_EXTRACT',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 22_110_400,
        speakerMapping: { '0': '面试官', '1': '候选人' },
        transcriptVersion: 1,
        qaSourceVersion: null,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: 'AI 增量预校对已完成，检查完文稿后即可点击「提取结构化问答」。',
        createdAt: '2026-12-02T11:40:00',
        updatedAt: '2026-12-02T11:45:00',
      },
      latestJob: {
        id: 402,
        jobType: 'TRANSCRIBE_AND_PROOFREAD',
        status: 'SUCCEEDED',
        currentStage: 'PROOFREADING',
        errorMessage: null,
        startedAt: '2026-12-02T11:40:10',
        finishedAt: '2026-12-02T11:43:05',
      },
      segments: meituanSegments,
      qas: [],
    },
    {
      detail: {
        id: 103,
        company: '蚂蚁集团',
        position: 'Agent 工程实习生',
        roundName: '一面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: null,
        interviewTime: '2026-12-02T16:00:00',
        resultStatus: 'PENDING',
        analysisStatus: 'PROOFREAD_FAILED',
        lastErrorMessage: 'DeepSeek 增量校对请求超时（原始逐字稿已完整落库，可重试校对或跳过校对直接查看）',
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 19_800_000,
        speakerMapping: {},
        transcriptVersion: 1,
        qaSourceVersion: null,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '',
        createdAt: '2026-12-02T17:10:00',
        updatedAt: '2026-12-02T17:15:00',
      },
      latestJob: {
        id: 403,
        jobType: 'TRANSCRIBE_AND_PROOFREAD',
        status: 'FAILED',
        currentStage: 'PROOFREADING',
        errorMessage: 'DeepSeek 增量校对请求超时',
        startedAt: '2026-12-02T17:10:15',
        finishedAt: '2026-12-02T17:12:40',
      },
      segments: antSegments,
      qas: [],
    },
  ]
}

const store: MockInterviewEntry[] = createInitialEntries()

const delay = (ms = 180) => new Promise((resolve) => setTimeout(resolve, ms))

function findEntry(id: number): MockInterviewEntry {
  const entry = store.find((item) => item.detail.id === id)
  if (!entry) {
    throw new ApiError(ERROR_CODES.NOT_FOUND, '面试档案不存在或已删除', 404)
  }
  return entry
}

function computeStale(detail: InterviewDetail): boolean {
  return detail.qaSourceVersion !== null && detail.qaSourceVersion !== detail.transcriptVersion
}

export const mockApi = {
  async listInterviews(query: ListInterviewsQuery = {}): Promise<PageResponse<InterviewSummary>> {
    await delay()
    const kw = (query.keyword || '').trim().toLowerCase()
    const filtered = store
      .map((e) => e.detail)
      .filter((d) => {
        if (kw && !`${d.company} ${d.position} ${d.roundName}`.toLowerCase().includes(kw)) {
          return false
        }
        if (query.interviewType && d.interviewType !== query.interviewType) return false
        if (query.resultStatus && d.resultStatus !== query.resultStatus) return false
        if (query.analysisStatus && d.analysisStatus !== query.analysisStatus) return false
        return true
      })
      .sort((a, b) => b.interviewTime.localeCompare(a.interviewTime))

    const page = query.page || 1
    const size = query.size || 20
    const start = (page - 1) * size
    const items: InterviewSummary[] = filtered.slice(start, start + size).map((d) => ({
      id: d.id,
      company: d.company,
      position: d.position,
      roundName: d.roundName,
      interviewType: d.interviewType,
      expectedSpeakerCount: d.expectedSpeakerCount,
      interviewTime: d.interviewTime,
      resultStatus: d.resultStatus,
      analysisStatus: d.analysisStatus,
      lastErrorMessage: d.lastErrorMessage,
      audioDurationMs: d.audioDurationMs,
      qaCount: d.qaCount,
      createdAt: d.createdAt,
    }))

    return { items, total: filtered.length, page, size }
  },

  async createInterview(payload: CreateInterviewPayload): Promise<{ id: number }> {
    await delay()
    const id = nextInterviewId++
    const ts = nowIso()
    store.unshift({
      detail: {
        id,
        company: payload.company,
        position: payload.position,
        roundName: payload.roundName,
        interviewType: payload.interviewType || 'TECH_JOB',
        expectedSpeakerCount: payload.expectedSpeakerCount ?? null,
        interviewTime: payload.interviewTime,
        resultStatus: payload.resultStatus || 'PENDING',
        analysisStatus: 'PENDING',
        lastErrorMessage: null,
        hasAudio: false,
        audioDurationMs: null,
        audioFileSize: null,
        speakerMapping: {},
        transcriptVersion: 0,
        qaSourceVersion: null,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '',
        createdAt: ts,
        updatedAt: ts,
      },
      latestJob: null,
      segments: [],
      qas: [],
    })
    return { id }
  },

  async getInterview(id: number): Promise<InterviewDetail> {
    await delay(120)
    const entry = findEntry(id)
    entry.detail.transcriptStale = computeStale(entry.detail)
    return structuredClone(entry.detail)
  },

  async updateInterview(id: number, payload: UpdateInterviewPayload): Promise<InterviewDetail> {
    await delay()
    const entry = findEntry(id)
    Object.assign(entry.detail, payload, { updatedAt: nowIso() })
    entry.detail.transcriptStale = computeStale(entry.detail)
    return structuredClone(entry.detail)
  },

  async deleteInterview(id: number): Promise<{ deleted: true }> {
    await delay()
    const idx = store.findIndex((e) => e.detail.id === id)
    if (idx === -1) throw new ApiError(ERROR_CODES.NOT_FOUND, '面试档案不存在', 404)
    store.splice(idx, 1)
    return { deleted: true }
  },

  async uploadAudio(
    id: number,
    file: File,
    onProgress?: (progress: { loaded: number; total: number; percent: number }) => void
  ): Promise<JobDispatchResponse> {
    const total = Math.max(file.size, 1)
    if (onProgress) {
      for (const percent of [20, 55, 85, 100]) {
        onProgress({
          loaded: Math.round((total * percent) / 100),
          total,
          percent,
        })
        await delay(90)
      }
    } else {
      await delay(250)
    }
    const entry = findEntry(id)
    const jobId = nextJobId++
    entry.detail.hasAudio = true
    entry.detail.audioFileSize = file.size
    entry.detail.audioDurationMs = 180000
    entry.detail.analysisStatus = 'TRANSCODING'
    entry.detail.lastErrorMessage = null
    entry.detail.updatedAt = nowIso()
    entry.latestJob = {
      id: jobId,
      jobType: 'TRANSCRIBE_AND_PROOFREAD',
      status: 'RUNNING',
      currentStage: 'TRANSCODING',
      errorMessage: null,
      startedAt: nowIso(),
      finishedAt: null,
    }

    // 模拟阶段一异步流水线：TRANSCODING -> TRANSCRIBING -> PROOFREADING -> READY_FOR_EXTRACT
    setTimeout(() => {
      if (!store.includes(entry)) return
      entry.detail.analysisStatus = 'TRANSCRIBING'
      if (entry.latestJob) entry.latestJob.currentStage = 'TRANSCRIBING'
    }, 900)
    setTimeout(() => {
      if (!store.includes(entry)) return
      entry.detail.analysisStatus = 'PROOFREADING'
      if (entry.latestJob) entry.latestJob.currentStage = 'PROOFREADING'
    }, 1800)
    setTimeout(() => {
      if (!store.includes(entry)) return
      entry.detail.analysisStatus = 'READY_FOR_EXTRACT'
      entry.detail.transcriptVersion = Math.max(1, entry.detail.transcriptVersion + 1)
      entry.detail.speakerMapping =
        entry.detail.interviewType === 'GRAD_RECOMMENDATION'
          ? { '0': '主考官', '1': '考生' }
          : { '0': '面试官', '1': '候选人' }
      entry.detail.updatedAt = nowIso()
      if (entry.segments.length === 0) {
        entry.segments = [
          {
            seqId: 1,
            startMs: 2000,
            endMs: 12000,
            rawSpeakerId: '0',
            speakerId: '0',
            editedText: '请介绍一下你在高并发或异步任务处理方面印象最深的一次排查经历。',
            editSource: 'AI',
          },
          {
            seqId: 2,
            startMs: 14000,
            endMs: 42000,
            rawSpeakerId: '1',
            speakerId: '1',
            editedText: '在 InterviewReplay 里我们遇到了任务落库与线程池派发之间的重启空档，后来改成同事务建任务、afterCommit 派发加启动扫描自愈。',
            editSource: 'AI',
          },
        ]
      }
      if (entry.latestJob) {
        entry.latestJob.status = 'SUCCEEDED'
        entry.latestJob.finishedAt = nowIso()
      }
    }, 2800)

    return { jobId, analysisStatus: 'TRANSCODING' }
  },

  async getAudioUrl(id: number): Promise<AudioUrlResponse> {
    await delay(100)
    findEntry(id)
    const expiresAt = new Date(Date.now() + 30 * 60 * 1000).toISOString()
    return {
      url: getMockAudioBlobUrl(),
      expiresAt,
    }
  },

  async getAnalysisStatus(id: number): Promise<AnalysisStatusResponse> {
    await delay(80)
    const entry = findEntry(id)
    const stale = computeStale(entry.detail)
    entry.detail.transcriptStale = stale
    return {
      interviewId: entry.detail.id,
      analysisStatus: entry.detail.analysisStatus,
      lastErrorMessage: entry.detail.lastErrorMessage,
      qaCount: entry.detail.qaCount,
      transcriptVersion: entry.detail.transcriptVersion,
      qaSourceVersion: entry.detail.qaSourceVersion,
      transcriptStale: stale,
      latestJob: entry.latestJob ? structuredClone(entry.latestJob) : null,
    }
  },

  async retryJob(id: number): Promise<JobDispatchResponse> {
    await delay()
    const entry = findEntry(id)
    const status = entry.detail.analysisStatus
    const jobId = nextJobId++

    let nextStatus: AnalysisStatus
    if (status === 'TRANSCRIBE_FAILED') {
      nextStatus = 'TRANSCODING'
    } else if (status === 'PROOFREAD_FAILED') {
      nextStatus = 'PROOFREADING'
    } else if (status === 'EXTRACT_FAILED') {
      nextStatus = 'EXTRACTING'
    } else {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '当前状态不可重试', 409)
    }

    entry.detail.analysisStatus = nextStatus
    entry.detail.lastErrorMessage = null
    entry.latestJob = {
      id: jobId,
      jobType:
        nextStatus === 'EXTRACTING'
          ? 'EXTRACT_QA'
          : nextStatus === 'PROOFREADING'
            ? 'PROOFREAD_ONLY'
            : 'TRANSCRIBE_AND_PROOFREAD',
      status: 'RUNNING',
      currentStage: nextStatus,
      errorMessage: null,
      startedAt: nowIso(),
      finishedAt: null,
    }

    setTimeout(() => {
      if (!store.includes(entry)) return
      if (nextStatus === 'EXTRACTING') {
        entry.detail.analysisStatus = 'COMPLETED'
        entry.detail.qaSourceVersion = entry.detail.transcriptVersion
        entry.detail.transcriptStale = false
      } else {
        entry.detail.analysisStatus = 'READY_FOR_EXTRACT'
      }
      if (entry.latestJob) {
        entry.latestJob.status = 'SUCCEEDED'
        entry.latestJob.finishedAt = nowIso()
      }
    }, 1500)

    return { jobId, analysisStatus: nextStatus }
  },

  async skipProofread(id: number): Promise<{ analysisStatus: 'READY_FOR_EXTRACT' }> {
    await delay()
    const entry = findEntry(id)
    if (entry.detail.analysisStatus !== 'PROOFREAD_FAILED') {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '仅校对失败状态支持跳过校对', 409)
    }
    entry.detail.analysisStatus = 'READY_FOR_EXTRACT'
    entry.detail.lastErrorMessage = null
    entry.detail.updatedAt = nowIso()
    return { analysisStatus: 'READY_FOR_EXTRACT' }
  },

  async extractQa(id: number, confirmedOverwrite: boolean): Promise<JobDispatchResponse> {
    await delay()
    const entry = findEntry(id)
    if (entry.detail.qaManuallyModified && !confirmedOverwrite) {
      throw new ApiError(
        ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED,
        '当前面试已有人工复盘记录，重新提取将覆盖现有问答列表，请确认后重试。',
        409
      )
    }
    const jobId = nextJobId++
    const inputVersion = entry.detail.transcriptVersion
    entry.detail.analysisStatus = 'EXTRACTING'
    entry.detail.lastErrorMessage = null
    entry.latestJob = {
      id: jobId,
      jobType: 'EXTRACT_QA',
      status: 'RUNNING',
      currentStage: 'EXTRACTING',
      errorMessage: null,
      startedAt: nowIso(),
      finishedAt: null,
    }

    // 模拟异步提取：期间旧问答保持可读，完成后原子替换
    setTimeout(() => {
      if (!store.includes(entry)) return
      const generated: QaItem[] = []
      for (let i = 0; i < entry.segments.length; i += 2) {
        const qSeg = entry.segments[i]
        const aSeg = entry.segments[i + 1] || qSeg
        generated.push({
          id: nextQaId++,
          sortOrder: generated.length + 1,
          category:
            entry.detail.interviewType === 'GRAD_RECOMMENDATION'
              ? i === 0
                ? '专业课基础'
                : '科研项目'
              : i === 0
                ? '场景设计'
                : '项目深挖',
          question: qSeg.editedText.slice(0, 42) + (qSeg.editedText.length > 42 ? '…' : ''),
          answerSummary: aSeg.editedText,
          startSeqId: qSeg.seqId,
          endSeqId: aSeg.seqId,
          startMs: qSeg.startMs,
          endMs: aSeg.endMs,
          userNotes: '',
          userReference: '',
          isStarred: false,
          masteryStatus: 'TODO',
          source: 'AI',
          updatedAt: nowIso(),
        })
      }
      entry.qas = generated
      entry.detail.qaCount = generated.length
      entry.detail.qaSourceVersion = inputVersion
      entry.detail.qaManuallyModified = false
      entry.detail.transcriptStale = computeStale(entry.detail)
      entry.detail.analysisStatus = 'COMPLETED'
      entry.detail.updatedAt = nowIso()
      if (entry.latestJob) {
        entry.latestJob.status = 'SUCCEEDED'
        entry.latestJob.finishedAt = nowIso()
      }
    }, 1600)

    return { jobId, analysisStatus: 'EXTRACTING' }
  },

  async getTranscript(id: number): Promise<TranscriptResponse> {
    await delay(120)
    const entry = findEntry(id)
    const stale = computeStale(entry.detail)
    entry.detail.transcriptStale = stale
    return {
      speakerMapping: structuredClone(entry.detail.speakerMapping),
      transcriptVersion: entry.detail.transcriptVersion,
      qaSourceVersion: entry.detail.qaSourceVersion,
      transcriptStale: stale,
      segments: structuredClone(entry.segments),
    }
  },

  async updateTranscript(
    id: number,
    payload: UpdateTranscriptPayload
  ): Promise<UpdateTranscriptResponse> {
    await delay()
    const entry = findEntry(id)
    let changed = false
    let updatedCount = 0

    if (payload.speakerMapping) {
      const before = JSON.stringify(entry.detail.speakerMapping)
      const after = JSON.stringify(payload.speakerMapping)
      if (before !== after) {
        entry.detail.speakerMapping = structuredClone(payload.speakerMapping)
        changed = true
      }
    }

    if (payload.updates && payload.updates.length > 0) {
      for (const u of payload.updates) {
        const seg = entry.segments.find((s) => s.seqId === u.seqId)
        if (!seg) continue
        let segChanged = false
        if (u.speakerId !== undefined && u.speakerId !== seg.speakerId) {
          seg.speakerId = u.speakerId
          segChanged = true
        }
        if (u.editedText !== undefined && u.editedText !== seg.editedText) {
          seg.editedText = u.editedText
          segChanged = true
        }
        if (u.status !== undefined && u.status !== (seg.status || 'ACTIVE')) {
          seg.status = u.status
          seg.mergedIntoSeqId = u.status === 'MERGED' ? (u.mergedIntoSeqId ?? null) : null
          segChanged = true
        } else if (u.mergedIntoSeqId !== undefined && u.mergedIntoSeqId !== (seg.mergedIntoSeqId ?? null)) {
          seg.mergedIntoSeqId = u.mergedIntoSeqId
          segChanged = true
        }
        if (segChanged) {
          seg.editSource = 'MANUAL'
          changed = true
          updatedCount++
        }
      }
    }

    if (changed) {
      entry.detail.transcriptVersion += 1
      entry.detail.updatedAt = nowIso()
    }
    const stale = computeStale(entry.detail)
    entry.detail.transcriptStale = stale
    return {
      transcriptVersion: entry.detail.transcriptVersion,
      qaSourceVersion: entry.detail.qaSourceVersion,
      transcriptStale: stale,
      updatedCount,
    }
  },

  async listQas(id: number, query: ListQasQuery = {}): Promise<QaListResponse> {
    await delay(100)
    const entry = findEntry(id)
    const filtered = entry.qas
      .filter((q) => {
        if (query.category && q.category !== query.category) return false
        if (query.starredOnly && !q.isStarred) return false
        if (query.masteryStatus && q.masteryStatus !== query.masteryStatus) return false
        return true
      })
      .sort((a, b) => a.sortOrder - b.sortOrder)

    return {
      items: structuredClone(filtered),
      qaCount: entry.detail.qaCount,
      qaManuallyModified: entry.detail.qaManuallyModified,
    }
  },

  async createQa(id: number, payload: CreateQaPayload): Promise<QaItem> {
    await delay()
    const entry = findEntry(id)
    const startSeg = payload.startSeqId
      ? entry.segments.find((s) => s.seqId === payload.startSeqId)
      : undefined
    const endSeg = payload.endSeqId
      ? entry.segments.find((s) => s.seqId === payload.endSeqId)
      : undefined

    const item: QaItem = {
      id: nextQaId++,
      sortOrder: entry.qas.length + 1,
      category: payload.category,
      question: payload.question,
      answerSummary: payload.answerSummary || '',
      startSeqId: payload.startSeqId ?? null,
      endSeqId: payload.endSeqId ?? null,
      startMs: startSeg?.startMs ?? null,
      endMs: endSeg?.endMs ?? null,
      userNotes: payload.userNotes || '',
      userReference: payload.userReference || '',
      isStarred: payload.isStarred ?? false,
      masteryStatus: payload.masteryStatus || 'TODO',
      source: 'MANUAL',
      updatedAt: nowIso(),
    }
    entry.qas.push(item)
    entry.detail.qaCount = entry.qas.length
    entry.detail.qaManuallyModified = true
    entry.detail.updatedAt = nowIso()
    return structuredClone(item)
  },

  async updateQa(id: number, qaId: number, payload: UpdateQaPayload): Promise<QaItem> {
    await delay(120)
    const entry = findEntry(id)
    const item = entry.qas.find((q) => q.id === qaId)
    if (!item) throw new ApiError(ERROR_CODES.NOT_FOUND, '问答记录不存在', 404)
    Object.assign(item, payload, { updatedAt: nowIso() })
    entry.detail.qaManuallyModified = true
    entry.detail.updatedAt = nowIso()
    return structuredClone(item)
  },

  async deleteQa(id: number, qaId: number): Promise<{ deleted: true; qaCount: number }> {
    await delay()
    const entry = findEntry(id)
    const idx = entry.qas.findIndex((q) => q.id === qaId)
    if (idx === -1) throw new ApiError(ERROR_CODES.NOT_FOUND, '问答记录不存在', 404)
    entry.qas.splice(idx, 1)
    entry.detail.qaCount = entry.qas.length
    entry.detail.qaManuallyModified = true
    entry.detail.updatedAt = nowIso()
    return { deleted: true, qaCount: entry.detail.qaCount }
  },

  async exportMarkdown(id: number): Promise<void> {
    await delay(120)
    const entry = findEntry(id)
    const d = entry.detail
    const isGrad = d.interviewType === 'GRAD_RECOMMENDATION'
    const lines: string[] = [
      `# ${d.company} - ${d.position}（${d.roundName}）${isGrad ? '推免复盘' : '面试复盘'}`,
      '',
      `- **${isGrad ? '院校/院系' : '公司'}**：${d.company}`,
      `- **${isGrad ? '专业/方向' : '岗位'}**：${d.position}`,
      `- **${isGrad ? '面试环节' : '轮次'}**：${d.roundName}`,
      `- **${isGrad ? '复试时间' : '面试时间'}**：${d.interviewTime.replace('T', ' ')}`,
      `- **${isGrad ? '复试结果' : '面试结果'}**：${d.resultStatus}`,
      `- **问答总数**：${d.qaCount}`,
      '',
      isGrad ? '## 整场复试总结' : '## 整场面试总结',
      d.summaryNotes || '（暂无）',
      '',
      '## 结构化问答复盘',
      '',
    ]
    for (const qa of entry.qas) {
      lines.push(`### Q${qa.sortOrder}. ${qa.isStarred ? '★ ' : ''}[${qa.category}] ${qa.question}`)
      lines.push(`- **掌握状态**：${qa.masteryStatus}`)
      if (qa.answerSummary) lines.push(`- **原始回答要点**：${qa.answerSummary}`)
      if (qa.userNotes) lines.push(`- **个人复盘笔记**：${qa.userNotes}`)
      if (qa.userReference) {
        lines.push(`- **${isGrad ? '参考资料 / 补充要点' : '补充参考 / 代码'}**：`)
        lines.push('```text')
        lines.push(qa.userReference)
        lines.push('```')
      }
      lines.push('')
    }

    const blob = new Blob([lines.join('\n')], { type: 'text/markdown; charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${d.company}-${d.roundName}-${isGrad ? '推免复盘' : '复盘'}.md`
    document.body.appendChild(a)
    a.click()
    a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  },

  async getSummary(id: number): Promise<SmartSummaryView> {
    await delay(100)
    const entry = findEntry(id)
    const d = entry.detail
    if (!entry.smartSummary) {
      return {
        interviewId: d.id,
        status: 'NOT_GENERATED',
        hasContent: false,
        content: null,
        transcriptVersion: d.transcriptVersion,
        sourceTranscriptVersion: null,
        summaryStale: false,
        promptVersion: null,
        manuallyModified: false,
        summaryVersion: 0,
        activeJobId: null,
        lastErrorMessage: null,
        generatedAt: null,
        updatedAt: null,
      }
    }
    const s = entry.smartSummary
    const stale =
      s.content !== null &&
      s.sourceTranscriptVersion !== null &&
      s.sourceTranscriptVersion !== d.transcriptVersion
    return structuredClone({
      ...s,
      transcriptVersion: d.transcriptVersion,
      summaryStale: stale,
    })
  },

  async generateSummary(
    id: number,
    payload: GenerateSummaryPayload = {}
  ): Promise<GenerateSummaryResponse> {
    await delay(150)
    const entry = findEntry(id)
    const d = entry.detail
    const allowed: AnalysisStatus[] = [
      'READY_FOR_EXTRACT',
      'EXTRACTING',
      'EXTRACT_FAILED',
      'COMPLETED',
    ]
    if (d.transcriptVersion < 1 || !allowed.includes(d.analysisStatus)) {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '逐字稿尚未就绪，暂不能生成智能摘要', 409)
    }

    const existing = entry.smartSummary
    if (existing && existing.status === 'GENERATING' && existing.activeJobId !== null) {
      return {
        jobId: existing.activeJobId,
        status: 'GENERATING',
        reused: false,
        alreadyRunning: true,
        summary: null,
      }
    }

    if (
      !payload.forceRegenerate &&
      existing &&
      existing.content !== null &&
      existing.sourceTranscriptVersion === d.transcriptVersion &&
      existing.promptVersion === 'v1'
    ) {
      return {
        jobId: null,
        status: 'READY',
        reused: true,
        alreadyRunning: false,
        summary: structuredClone(existing),
      }
    }

    if (existing && existing.manuallyModified) {
      if (!payload.confirmedOverwrite) {
        throw new ApiError(
          ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED,
          '请确认覆盖已人工修改的智能摘要',
          409
        )
      }
      if (payload.expectedSummaryVersion !== existing.summaryVersion) {
        throw new ApiError(
          ERROR_CODES.CONFLICT_STATE,
          '摘要内容已更新，请刷新查看最新版本后再确认覆盖',
          409
        )
      }
    }

    const jobId = nextJobId++
    const baseVersion = existing?.summaryVersion ?? 0
    entry.smartSummary = {
      interviewId: d.id,
      status: 'GENERATING',
      hasContent: existing?.hasContent ?? false,
      content: existing?.content ?? null,
      transcriptVersion: d.transcriptVersion,
      sourceTranscriptVersion: existing?.sourceTranscriptVersion ?? null,
      summaryStale: existing?.summaryStale ?? false,
      promptVersion: existing?.promptVersion ?? null,
      manuallyModified: existing?.manuallyModified ?? false,
      summaryVersion: baseVersion,
      activeJobId: jobId,
      lastErrorMessage: null,
      generatedAt: existing?.generatedAt ?? null,
      updatedAt: nowIso(),
    }

    const isGrad = d.interviewType === 'GRAD_RECOMMENDATION'
    const firstSeq = entry.segments[0]?.seqId ?? 1
    const midSeq = entry.segments[Math.floor(entry.segments.length / 2)]?.seqId ?? firstSeq
    const lastSeq = entry.segments[entry.segments.length - 1]?.seqId ?? midSeq
    const firstMs = entry.segments[0]?.startMs ?? 0
    const midMs = entry.segments[Math.floor(entry.segments.length / 2)]?.startMs ?? 60000
    const lastEndMs = entry.segments[entry.segments.length - 1]?.endMs ?? 180000

    setTimeout(() => {
      if (!entry.smartSummary || entry.smartSummary.activeJobId !== jobId) return
      const demoContent: SmartSummaryContent = isGrad
        ? {
            overview: `本场推免复试围绕考生的科研经历、专业课基础与英语口试展开，多位评审老师就论文方法与核心专业概念进行了接力追问，末尾确认了后续材料提交与导师沟通安排。`,
            chapters: [
              {
                id: 'ch-1',
                title: '英文自我介绍与科研项目汇报',
                summary: '完成英语口试与核心科研论文背景阐述。',
                startSeqId: firstSeq,
                endSeqId: midSeq,
                startMs: firstMs,
                endMs: midMs,
              },
              {
                id: 'ch-2',
                title: '专业课基础追问与师生交流',
                summary: '交叉考察专业核心概念并沟通后续复试安排。',
                startSeqId: Math.min(midSeq + 1, lastSeq),
                endSeqId: lastSeq,
                startMs: midMs,
                endMs: lastEndMs,
              },
            ],
            topicGroups: [
              { name: '科研与论文', points: ['实验基线对比', '核心创新点', '消融实验'] },
              { name: '专业课基础', points: ['操作系统', '计算机网络', '数据结构'] },
            ],
            followUps: {
              explicitItems: [
                {
                  id: 'exp-1',
                  text: '按时向教务老师补发成绩单与论文全文',
                  startSeqId: lastSeq,
                  endSeqId: lastSeq,
                  startMs: midMs,
                  endMs: lastEndMs,
                },
              ],
              reviewClues: [],
            },
          }
        : {
            overview: `本场面试围绕候选人的核心项目、Java 后端基础及系统架构设计展开，重点考察了并发编程、MySQL、Redis 与异步任务可靠性设计，末尾双方就岗位职责与实习安排进行了交流。`,
            chapters: [
              {
                id: 'ch-1',
                title: '自我介绍与项目背景',
                summary: '介绍教育背景、技术栈与核心个人项目架构。',
                startSeqId: firstSeq,
                endSeqId: midSeq,
                startMs: firstMs,
                endMs: midMs,
              },
              {
                id: 'ch-2',
                title: '技术深挖与岗位交流',
                summary: '结合项目交叉考察并发、数据库、消息可靠性与团队业务方向。',
                startSeqId: Math.min(midSeq + 1, lastSeq),
                endSeqId: lastSeq,
                startMs: midMs,
                endMs: lastEndMs,
              },
            ],
            topicGroups: [
              { name: 'Java 基础与并发', points: ['线程池', '锁机制', '并发安全'] },
              { name: '数据库与消息队列', points: ['事务隔离', '间隙锁', '消费幂等'] },
            ],
            followUps: {
              explicitItems: [
                {
                  id: 'exp-1',
                  text: '确认实习到岗时间及可实习时长',
                  startSeqId: lastSeq,
                  endSeqId: lastSeq,
                  startMs: midMs,
                  endMs: lastEndMs,
                },
              ],
              reviewClues: [
                {
                  id: 'clue-1',
                  text: '进一步梳理 MySQL 间隙锁死锁触发条件与加锁顺序',
                  evidence: '追问 RR 隔离级别下交叉插入死锁顺序时回答不够完整',
                  startSeqId: midSeq,
                  endSeqId: midSeq,
                  startMs: midMs,
                  endMs: midMs + 15000,
                },
              ],
            },
          }

      const ts = nowIso()
      entry.smartSummary = {
        interviewId: d.id,
        status: 'READY',
        hasContent: true,
        content: demoContent,
        transcriptVersion: d.transcriptVersion,
        sourceTranscriptVersion: d.transcriptVersion,
        summaryStale: false,
        promptVersion: 'v1',
        manuallyModified: false,
        summaryVersion: baseVersion + 1,
        activeJobId: null,
        lastErrorMessage: null,
        generatedAt: ts,
        updatedAt: ts,
      }
    }, 900)

    return {
      jobId,
      status: 'GENERATING',
      reused: false,
      alreadyRunning: false,
      summary: null,
    }
  },

  async updateSummary(id: number, payload: UpdateSummaryPayload): Promise<SmartSummaryView> {
    await delay(120)
    const entry = findEntry(id)
    const s = entry.smartSummary
    if (!s || !s.content) {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '尚未生成智能摘要，无法编辑', 409)
    }
    if (s.status === 'GENERATING') {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '智能摘要生成中，暂不支持编辑', 409)
    }
    if (payload.expectedSummaryVersion !== s.summaryVersion) {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '摘要版本已过期，请刷新后重试', 409)
    }

    const next = structuredClone(s.content)
    if (payload.overview !== undefined) {
      next.overview = payload.overview.trim()
    }
    if (payload.chapters && payload.chapters.length > 0) {
      for (const edit of payload.chapters) {
        const target = next.chapters.find((c) => c.id === edit.id)
        if (target) {
          target.title = edit.title.trim()
          target.summary = edit.summary.trim()
        }
      }
    }
    if (payload.deletedFollowUpIds && payload.deletedFollowUpIds.length > 0) {
      const del = new Set(payload.deletedFollowUpIds)
      next.followUps.explicitItems = next.followUps.explicitItems.filter((i) => !del.has(i.id))
      next.followUps.reviewClues = next.followUps.reviewClues.filter((i) => !del.has(i.id))
    }

    s.content = next
    s.manuallyModified = true
    s.summaryVersion += 1
    s.updatedAt = nowIso()
    return structuredClone(s)
  },
}

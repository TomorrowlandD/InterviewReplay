export type InterviewType = 'TECH_JOB' | 'GRAD_RECOMMENDATION'

export type ResultStatus = 'PENDING' | 'PASSED' | 'FAILED'

export type AnalysisStatus =
  | 'PENDING'
  | 'TRANSCODING'
  | 'TRANSCRIBING'
  | 'TRANSCRIBE_FAILED'
  | 'PROOFREADING'
  | 'PROOFREAD_FAILED'
  | 'READY_FOR_EXTRACT'
  | 'EXTRACTING'
  | 'EXTRACT_FAILED'
  | 'COMPLETED'

export type JobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'

export type EditSource = 'RAW' | 'AI' | 'MANUAL'

export type SegmentStatus = 'ACTIVE' | 'DELETED' | 'MERGED'

export type MasteryStatus = 'TODO' | 'ORGANIZED' | 'MASTERED'

export type QaSource = 'AI' | 'MANUAL'

export type QaCategory =
  | '自我介绍'
  | '项目深挖'
  | '基础知识'
  | '场景设计'
  | '编程算法'
  | '英语口试'
  | '科研项目'
  | '专业课基础'
  | '综合素质'
  | '反问'
  | '其他'

export const QA_CATEGORIES_BY_TYPE: Record<InterviewType, QaCategory[]> = {
  TECH_JOB: [
    '自我介绍',
    '项目深挖',
    '基础知识',
    '场景设计',
    '编程算法',
    '反问',
    '其他',
  ],
  GRAD_RECOMMENDATION: [
    '自我介绍',
    '英语口试',
    '科研项目',
    '专业课基础',
    '综合素质',
    '反问',
    '其他',
  ],
}

export const QA_CATEGORIES: QaCategory[] = QA_CATEGORIES_BY_TYPE.TECH_JOB

export const ERROR_CODES = {
  OK: 0,
  BAD_REQUEST: 40001,
  NOT_FOUND: 40401,
  CONFLICT_STATE: 40901,
  CONFIRM_OVERWRITE_REQUIRED: 40902,
  INTERNAL_ERROR: 50001,
} as const

export interface ApiResponse<T> {
  code: number
  message: string
  data: T
}

export interface PageResponse<T> {
  items: T[]
  total: number
  page: number
  size: number
}

export interface InterviewSummary {
  id: number
  company: string
  position: string
  roundName: string
  interviewType: InterviewType
  expectedSpeakerCount: number | null
  interviewTime: string
  resultStatus: ResultStatus
  analysisStatus: AnalysisStatus
  lastErrorMessage: string | null
  audioDurationMs: number | null
  qaCount: number
  createdAt: string
}

export interface InterviewDetail {
  id: number
  company: string
  position: string
  roundName: string
  interviewType: InterviewType
  expectedSpeakerCount: number | null
  interviewTime: string
  resultStatus: ResultStatus
  analysisStatus: AnalysisStatus
  lastErrorMessage: string | null
  hasAudio: boolean
  audioDurationMs: number | null
  audioFileSize: number | null
  speakerMapping: Record<string, string>
  transcriptVersion: number
  qaSourceVersion: number | null
  transcriptStale: boolean
  qaManuallyModified: boolean
  qaCount: number
  summaryNotes: string | null
  createdAt: string
  updatedAt: string
}

export interface CreateInterviewPayload {
  company: string
  position: string
  roundName: string
  interviewType?: InterviewType
  expectedSpeakerCount?: number | null
  interviewTime: string
  resultStatus?: ResultStatus
}

export interface UpdateInterviewPayload {
  company?: string
  position?: string
  roundName?: string
  interviewTime?: string
  resultStatus?: ResultStatus
  summaryNotes?: string
}

export interface AudioUrlResponse {
  url: string
  expiresAt: string
}

export interface LatestJobInfo {
  id: number
  jobType: 'TRANSCRIBE_AND_PROOFREAD' | 'PROOFREAD_ONLY' | 'EXTRACT_QA'
  status: JobStatus
  currentStage: string | null
  errorMessage: string | null
  startedAt: string | null
  finishedAt: string | null
}

export interface AnalysisStatusResponse {
  interviewId: number
  analysisStatus: AnalysisStatus
  lastErrorMessage: string | null
  qaCount: number
  transcriptVersion: number
  qaSourceVersion: number | null
  transcriptStale: boolean
  latestJob: LatestJobInfo | null
}

export interface JobDispatchResponse {
  jobId: number
  analysisStatus: AnalysisStatus
}

export interface UploadedPartInfo {
  partNumber: number
  size: number
  eTag: string
}

export interface MultipartInitPayload {
  fileName: string
  fileSize: number
  fileMd5: string
  contentType?: string
}

export interface MultipartInitResponse {
  uploadId: string
  objectKey: string
  partSize: number
  totalParts: number
  resumed: boolean
  expiresAt: string
  uploadedParts: UploadedPartInfo[]
}

export interface SignPartsPayload {
  partNumbers: number[]
}

export interface SignedPartUrl {
  partNumber: number
  url: string
}

export interface SignPartsResponse {
  expiresAt: string
  urls: SignedPartUrl[]
}

export interface TranscriptSegment {
  seqId: number
  startMs: number
  endMs: number
  rawSpeakerId: string
  speakerId: string
  rawText?: string
  editedText: string
  editSource: EditSource
  status?: SegmentStatus
  mergedIntoSeqId?: number | null
}

export interface TranscriptResponse {
  speakerMapping: Record<string, string>
  transcriptVersion: number
  qaSourceVersion: number | null
  transcriptStale: boolean
  segments: TranscriptSegment[]
}

export interface TranscriptSegmentUpdate {
  seqId: number
  speakerId?: string
  editedText?: string
  status?: SegmentStatus
  mergedIntoSeqId?: number | null
}

export interface UpdateTranscriptPayload {
  speakerMapping?: Record<string, string>
  updates?: TranscriptSegmentUpdate[]
}

export interface UpdateTranscriptResponse {
  transcriptVersion: number
  qaSourceVersion: number | null
  transcriptStale: boolean
  updatedCount: number
}

export interface QaItem {
  id: number
  sortOrder: number
  category: QaCategory
  question: string
  answerSummary: string | null
  startSeqId: number | null
  endSeqId: number | null
  startMs: number | null
  endMs: number | null
  userNotes: string | null
  userReference: string | null
  isStarred: boolean
  masteryStatus: MasteryStatus
  source: QaSource
  updatedAt: string
}

export interface QaListResponse {
  items: QaItem[]
  qaCount: number
  qaManuallyModified: boolean
}

export interface CreateQaPayload {
  category: QaCategory
  question: string
  answerSummary?: string
  startSeqId?: number | null
  endSeqId?: number | null
  userNotes?: string
  userReference?: string
  isStarred?: boolean
  masteryStatus?: MasteryStatus
}

export interface UpdateQaPayload {
  category?: QaCategory
  question?: string
  answerSummary?: string
  userNotes?: string
  userReference?: string
  isStarred?: boolean
  masteryStatus?: MasteryStatus
  sortOrder?: number
}

export interface ListInterviewsQuery {
  keyword?: string
  interviewType?: InterviewType | ''
  resultStatus?: ResultStatus | ''
  analysisStatus?: AnalysisStatus | ''
  page?: number
  size?: number
}

export interface ListQasQuery {
  category?: QaCategory | ''
  starredOnly?: boolean
  masteryStatus?: MasteryStatus | ''
}

export type SummaryStatus = 'NOT_GENERATED' | 'GENERATING' | 'READY' | 'FAILED'

export interface SummaryChapter {
  id: string
  title: string
  summary: string
  startSeqId: number
  endSeqId: number
  startMs: number | null
  endMs: number | null
}

export interface SummaryTopicGroup {
  name: string
  points: string[]
}

export interface SummaryExplicitItem {
  id: string
  text: string
  startSeqId: number | null
  endSeqId: number | null
  startMs: number | null
  endMs: number | null
}

export interface SummaryReviewClue {
  id: string
  text: string
  evidence: string
  startSeqId: number | null
  endSeqId: number | null
  startMs: number | null
  endMs: number | null
}

export interface SummaryFollowUps {
  explicitItems: SummaryExplicitItem[]
  reviewClues: SummaryReviewClue[]
}

export interface SmartSummaryContent {
  overview: string
  chapters: SummaryChapter[]
  topicGroups: SummaryTopicGroup[]
  followUps: SummaryFollowUps
}

export interface SmartSummaryView {
  interviewId: number
  status: SummaryStatus
  hasContent: boolean
  content: SmartSummaryContent | null
  transcriptVersion: number
  sourceTranscriptVersion: number | null
  summaryStale: boolean
  promptVersion: string | null
  manuallyModified: boolean
  summaryVersion: number
  activeJobId: number | null
  lastErrorMessage: string | null
  generatedAt: string | null
  updatedAt: string | null
}

export interface GenerateSummaryPayload {
  forceRegenerate?: boolean
  confirmedOverwrite?: boolean
  expectedSummaryVersion?: number | null
}

export interface GenerateSummaryResponse {
  jobId: number | null
  status: SummaryStatus
  reused: boolean
  alreadyRunning: boolean
  summary: SmartSummaryView | null
}

export interface UpdateSummaryPayload {
  expectedSummaryVersion: number
  overview?: string
  chapters?: Array<{
    id: string
    title: string
    summary: string
  }>
  deletedFollowUpIds?: string[]
}

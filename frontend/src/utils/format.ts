import {
  QA_CATEGORIES_BY_TYPE,
  type AnalysisStatus,
  type InterviewType,
  type MasteryStatus,
  type QaCategory,
  type ResultStatus,
} from '@/types/interview'

export const ALLOWED_AUDIO_EXTENSIONS = ['.mp3', '.m4a', '.wav', '.aac', '.flac', '.ogg']
export const MAX_AUDIO_SIZE_BYTES = 2 * 1024 * 1024 * 1024

export function validateAudioFile(file: File): string | null {
  const lower = file.name.toLowerCase()
  const extOk = ALLOWED_AUDIO_EXTENSIONS.some((ext) => lower.endsWith(ext))
  if (!extOk) {
    return `不支持的音频格式，仅支持 ${ALLOWED_AUDIO_EXTENSIONS.join(' / ')}`
  }
  if (file.size > MAX_AUDIO_SIZE_BYTES) {
    return '录音文件不能超过 2GB'
  }
  return null
}

export function formatMs(ms: number | null | undefined): string {
  if (ms == null || Number.isNaN(ms) || ms < 0) return '00:00'
  const totalSeconds = Math.floor(ms / 1000)
  const hours = Math.floor(totalSeconds / 3600)
  const minutes = Math.floor((totalSeconds % 3600) / 60)
  const seconds = totalSeconds % 60
  const mm = String(minutes).padStart(2, '0')
  const ss = String(seconds).padStart(2, '0')
  return hours > 0 ? `${hours}:${mm}:${ss}` : `${mm}:${ss}`
}

export function formatDurationLabel(ms: number | null | undefined): string {
  if (ms == null || ms <= 0) return '未上传录音'
  const mins = Math.max(1, Math.round(ms / 60000))
  return `${mins} 分钟`
}

export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  return iso.replace('T', ' ').slice(0, 16)
}

export function isRunningStatus(status: AnalysisStatus): boolean {
  return (
    status === 'TRANSCODING' ||
    status === 'TRANSCRIBING' ||
    status === 'PROOFREADING' ||
    status === 'EXTRACTING'
  )
}

export function isFailedStatus(status: AnalysisStatus): boolean {
  return (
    status === 'TRANSCRIBE_FAILED' ||
    status === 'PROOFREAD_FAILED' ||
    status === 'EXTRACT_FAILED'
  )
}

export const ANALYSIS_STATUS_META: Record<
  AnalysisStatus,
  { label: string; tagType: 'info' | 'warning' | 'success' | 'danger' | 'primary'; pulse?: boolean }
> = {
  PENDING: { label: '待处理', tagType: 'info' },
  TRANSCODING: { label: '转码中', tagType: 'primary', pulse: true },
  TRANSCRIBING: { label: '转写中', tagType: 'primary', pulse: true },
  TRANSCRIBE_FAILED: { label: '转写失败', tagType: 'danger' },
  PROOFREADING: { label: 'AI 校对中', tagType: 'primary', pulse: true },
  PROOFREAD_FAILED: { label: '校对失败', tagType: 'danger' },
  READY_FOR_EXTRACT: { label: '待提取问答', tagType: 'warning' },
  EXTRACTING: { label: '提取问答中', tagType: 'primary', pulse: true },
  EXTRACT_FAILED: { label: '提取失败', tagType: 'danger' },
  COMPLETED: { label: '已完成', tagType: 'success' },
}

export const RESULT_STATUS_META: Record<
  ResultStatus,
  { label: string; tagType: 'info' | 'success' | 'danger' }
> = {
  PENDING: { label: '等待结果', tagType: 'info' },
  PASSED: { label: '通过', tagType: 'success' },
  FAILED: { label: '未通过', tagType: 'danger' },
}

export const MASTERY_STATUS_META: Record<
  MasteryStatus,
  { label: string; colorClass: string; tagType: 'danger' | 'warning' | 'success' }
> = {
  TODO: { label: '待复盘', colorClass: 'text-rose-600', tagType: 'danger' },
  ORGANIZED: { label: '已整理', colorClass: 'text-amber-600', tagType: 'warning' },
  MASTERED: { label: '已掌握', colorClass: 'text-emerald-600', tagType: 'success' },
}

export interface InterviewSceneMeta {
  type: InterviewType
  label: string
  shortLabel: string
  badgeClass: string
  companyLabel: string
  companyPlaceholder: string
  positionLabel: string
  positionPlaceholder: string
  roundLabel: string
  roundPlaceholder: string
  defaultRoundName: string
  timeLabel: string
  resultLabel: string
  passedResultLabel: string
  summaryLabel: string
  summaryPlaceholder: string
  referenceLabel: string
  referencePlaceholder: string
  speakerQuickRoles: string[]
  speakerPlaceholder: string
  defaultQaCategory: QaCategory
  categories: QaCategory[]
  exportSuffix: string
}

export const INTERVIEW_SCENE_META: Record<InterviewType, InterviewSceneMeta> = {
  TECH_JOB: {
    type: 'TECH_JOB',
    label: '技术求职',
    shortLabel: '求职',
    badgeClass: 'bg-indigo-50 text-indigo-700 border-indigo-200',
    companyLabel: '公司名称',
    companyPlaceholder: '例如：字节跳动',
    positionLabel: '投递岗位',
    positionPlaceholder: '例如：Java 后端开发实习生',
    roundLabel: '面试轮次',
    roundPlaceholder: '如：一面 / 二面 / HR面',
    defaultRoundName: '一面',
    timeLabel: '面试时间',
    resultLabel: '面试结果',
    passedResultLabel: '通过',
    summaryLabel: '整场面试总结与反问情报',
    summaryPlaceholder: '记录整体体感、反问环节获取的团队与业务情报、下轮准备重点...',
    referenceLabel: '补充题干 / 代码片段 / 参考思路',
    referencePlaceholder: '可选：贴入算法题干、SQL 或参考答案要点',
    speakerQuickRoles: ['面试官', '候选人'],
    speakerPlaceholder: '如：面试官 / 候选人',
    defaultQaCategory: '基础知识',
    categories: QA_CATEGORIES_BY_TYPE.TECH_JOB,
    exportSuffix: '复盘',
  },
  GRAD_RECOMMENDATION: {
    type: 'GRAD_RECOMMENDATION',
    label: '推免面试',
    shortLabel: '推免',
    badgeClass: 'bg-teal-50 text-teal-700 border-teal-200',
    companyLabel: '目标院校 / 院系',
    companyPlaceholder: '例如：清华大学 计算机系',
    positionLabel: '报考专业 / 研究方向',
    positionPlaceholder: '例如：计算机学硕 / 系统结构',
    roundLabel: '面试环节',
    roundPlaceholder: '如：夏令营 / 预推免 / 导师面 / 英语口试',
    defaultRoundName: '综合面试',
    timeLabel: '复试时间',
    resultLabel: '复试结果',
    passedResultLabel: '通过（优营/拟录取）',
    summaryLabel: '整场复试总结与导师情报',
    summaryPlaceholder: '记录整体表现体感、老师关注的研究方向、英语/专业课薄弱点、导师意向与后续联系跟进...',
    referenceLabel: '补充参考资料 / 英文表达 / 论文要点',
    referencePlaceholder: '可选：贴入英文表达润色、专业课推导要点或论文核心结论',
    speakerQuickRoles: ['主考官', '评审老师', '考生'],
    speakerPlaceholder: '如：主考官 / 评审老师 / 考生',
    defaultQaCategory: '专业课基础',
    categories: QA_CATEGORIES_BY_TYPE.GRAD_RECOMMENDATION,
    exportSuffix: '推免复盘',
  },
}

export function getSceneMeta(type?: InterviewType | null): InterviewSceneMeta {
  return INTERVIEW_SCENE_META[type === 'GRAD_RECOMMENDATION' ? 'GRAD_RECOMMENDATION' : 'TECH_JOB']
}

export function formatSpeakerCount(count: number | null | undefined): string {
  return count == null ? '自动识别' : `${count} 人`
}

export const CATEGORY_STYLE: Record<QaCategory, string> = {
  自我介绍: 'bg-slate-100 text-slate-700 border-slate-200',
  项目深挖: 'bg-indigo-50 text-indigo-700 border-indigo-200',
  基础知识: 'bg-sky-50 text-sky-700 border-sky-200',
  场景设计: 'bg-violet-50 text-violet-700 border-violet-200',
  编程算法: 'bg-amber-50 text-amber-800 border-amber-200',
  英语口试: 'bg-cyan-50 text-cyan-700 border-cyan-200',
  科研项目: 'bg-indigo-50 text-indigo-700 border-indigo-200',
  专业课基础: 'bg-sky-50 text-sky-700 border-sky-200',
  综合素质: 'bg-fuchsia-50 text-fuchsia-700 border-fuchsia-200',
  反问: 'bg-emerald-50 text-emerald-700 border-emerald-200',
  其他: 'bg-gray-100 text-gray-600 border-gray-200',
}

export function resolveSpeakerName(
  speakerId: string,
  mapping: Record<string, string> | undefined
): string {
  if (mapping && mapping[speakerId]) {
    return mapping[speakerId]
  }
  return `说话人 ${speakerId}`
}

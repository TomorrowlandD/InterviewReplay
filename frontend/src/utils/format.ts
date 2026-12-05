import type {
  AnalysisStatus,
  MasteryStatus,
  QaCategory,
  ResultStatus,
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

export const CATEGORY_STYLE: Record<QaCategory, string> = {
  自我介绍: 'bg-slate-100 text-slate-700 border-slate-200',
  项目深挖: 'bg-indigo-50 text-indigo-700 border-indigo-200',
  基础知识: 'bg-sky-50 text-sky-700 border-sky-200',
  场景设计: 'bg-violet-50 text-violet-700 border-violet-200',
  编程算法: 'bg-amber-50 text-amber-800 border-amber-200',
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

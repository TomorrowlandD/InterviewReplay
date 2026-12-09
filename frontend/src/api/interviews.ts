import { downloadBlob, requestJson, uploadFormDataWithProgress, type UploadProgress } from '@/api/http'
import { mockApi } from '@/api/mockStore'
import type {
  AnalysisStatusResponse,
  AudioUrlResponse,
  CreateInterviewPayload,
  CreateQaPayload,
  GenerateSummaryPayload,
  GenerateSummaryResponse,
  InterviewDetail,
  InterviewSummary,
  JobDispatchResponse,
  ListInterviewsQuery,
  ListQasQuery,
  MultipartInitPayload,
  MultipartInitResponse,
  PageResponse,
  QaItem,
  QaListResponse,
  SignPartsPayload,
  SignPartsResponse,
  SmartSummaryView,
  TranscriptResponse,
  UpdateInterviewPayload,
  UpdateQaPayload,
  UpdateSummaryPayload,
  UpdateTranscriptPayload,
  UpdateTranscriptResponse,
} from '@/types/interview'

const DEMO_STORAGE_KEY = 'interview_replay_demo_mode'

export function isStaticDemoBuild(): boolean {
  return import.meta.env.VITE_USE_MOCK === 'true'
}

export function isDemoMode(): boolean {
  if (isStaticDemoBuild()) return true
  if (typeof window !== 'undefined') {
    const params = new URLSearchParams(window.location.search)
    if (params.has('demo') && params.get('demo') !== 'false') {
      sessionStorage.setItem(DEMO_STORAGE_KEY, '1')
      return true
    }
    if (params.get('demo') === 'false') {
      sessionStorage.removeItem(DEMO_STORAGE_KEY)
      return false
    }
    return sessionStorage.getItem(DEMO_STORAGE_KEY) === '1'
  }
  return false
}

export function setDemoMode(enabled: boolean): void {
  if (typeof window === 'undefined') return
  if (enabled) {
    sessionStorage.setItem(DEMO_STORAGE_KEY, '1')
  } else {
    sessionStorage.removeItem(DEMO_STORAGE_KEY)
  }
}

export const interviewApi = {
  listInterviews(query: ListInterviewsQuery = {}): Promise<PageResponse<InterviewSummary>> {
    if (isDemoMode()) return mockApi.listInterviews(query)
    return requestJson('/api/v1/interviews', {
      method: 'GET',
      query: query as Record<string, unknown>,
    })
  },

  createInterview(payload: CreateInterviewPayload): Promise<{ id: number }> {
    if (isDemoMode()) return mockApi.createInterview(payload)
    return requestJson('/api/v1/interviews', {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  getInterview(id: number): Promise<InterviewDetail> {
    if (isDemoMode()) return mockApi.getInterview(id)
    return requestJson(`/api/v1/interviews/${id}`, { method: 'GET' })
  },

  updateInterview(id: number, payload: UpdateInterviewPayload): Promise<InterviewDetail> {
    if (isDemoMode()) return mockApi.updateInterview(id, payload)
    return requestJson(`/api/v1/interviews/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(payload),
    })
  },

  deleteInterview(id: number): Promise<{ deleted: boolean }> {
    if (isDemoMode()) return mockApi.deleteInterview(id)
    return requestJson(`/api/v1/interviews/${id}`, { method: 'DELETE' })
  },

  uploadAudio(
    id: number,
    file: File,
    onProgress?: (progress: UploadProgress) => void
  ): Promise<JobDispatchResponse> {
    if (isDemoMode()) return mockApi.uploadAudio(id, file, onProgress)
    const formData = new FormData()
    formData.append('file', file)
    return uploadFormDataWithProgress<JobDispatchResponse>(
      `/api/v1/interviews/${id}/audio`,
      formData,
      onProgress
    )
  },

  initMultipartUpload(
    id: number,
    payload: MultipartInitPayload
  ): Promise<MultipartInitResponse> {
    return requestJson(`/api/v1/interviews/${id}/audio/multipart/init`, {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  signMultipartParts(
    id: number,
    uploadId: string,
    payload: SignPartsPayload
  ): Promise<SignPartsResponse> {
    return requestJson(
      `/api/v1/interviews/${id}/audio/multipart/${encodeURIComponent(uploadId)}/sign-parts`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
      }
    )
  },

  completeMultipartUpload(id: number, uploadId: string): Promise<JobDispatchResponse> {
    return requestJson(
      `/api/v1/interviews/${id}/audio/multipart/${encodeURIComponent(uploadId)}/complete`,
      {
        method: 'POST',
      }
    )
  },

  getAudioUrl(id: number): Promise<AudioUrlResponse> {
    if (isDemoMode()) return mockApi.getAudioUrl(id)
    return requestJson(`/api/v1/interviews/${id}/audio-url`, { method: 'GET' })
  },

  getAnalysisStatus(id: number): Promise<AnalysisStatusResponse> {
    if (isDemoMode()) return mockApi.getAnalysisStatus(id)
    return requestJson(`/api/v1/interviews/${id}/analysis-status`, { method: 'GET' })
  },

  retryJob(id: number): Promise<JobDispatchResponse> {
    if (isDemoMode()) return mockApi.retryJob(id)
    return requestJson(`/api/v1/interviews/${id}/jobs/retry`, { method: 'POST' })
  },

  skipProofread(id: number): Promise<{ analysisStatus: 'READY_FOR_EXTRACT' }> {
    if (isDemoMode()) return mockApi.skipProofread(id)
    return requestJson(`/api/v1/interviews/${id}/jobs/skip-proofread`, { method: 'POST' })
  },

  extractQa(id: number, confirmedOverwrite: boolean): Promise<JobDispatchResponse> {
    if (isDemoMode()) return mockApi.extractQa(id, confirmedOverwrite)
    return requestJson(`/api/v1/interviews/${id}/jobs/extract-qa`, {
      method: 'POST',
      body: JSON.stringify({ confirmedOverwrite }),
    })
  },

  getTranscript(id: number): Promise<TranscriptResponse> {
    if (isDemoMode()) return mockApi.getTranscript(id)
    return requestJson(`/api/v1/interviews/${id}/transcript`, { method: 'GET' })
  },

  updateTranscript(
    id: number,
    payload: UpdateTranscriptPayload
  ): Promise<UpdateTranscriptResponse> {
    if (isDemoMode()) return mockApi.updateTranscript(id, payload)
    return requestJson(`/api/v1/interviews/${id}/transcript`, {
      method: 'PUT',
      body: JSON.stringify(payload),
    })
  },

  listQas(id: number, query: ListQasQuery = {}): Promise<QaListResponse> {
    if (isDemoMode()) return mockApi.listQas(id, query)
    return requestJson(`/api/v1/interviews/${id}/qas`, {
      method: 'GET',
      query: query as Record<string, unknown>,
    })
  },

  createQa(id: number, payload: CreateQaPayload): Promise<QaItem> {
    if (isDemoMode()) return mockApi.createQa(id, payload)
    return requestJson(`/api/v1/interviews/${id}/qas`, {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  updateQa(id: number, qaId: number, payload: UpdateQaPayload): Promise<QaItem> {
    if (isDemoMode()) return mockApi.updateQa(id, qaId, payload)
    return requestJson(`/api/v1/interviews/${id}/qas/${qaId}`, {
      method: 'PATCH',
      body: JSON.stringify(payload),
    })
  },

  deleteQa(id: number, qaId: number): Promise<{ deleted: boolean; qaCount: number }> {
    if (isDemoMode()) return mockApi.deleteQa(id, qaId)
    return requestJson(`/api/v1/interviews/${id}/qas/${qaId}`, { method: 'DELETE' })
  },

  exportMarkdown(id: number, filename = `interview-${id}.md`): Promise<void> {
    if (isDemoMode()) return mockApi.exportMarkdown(id)
    return downloadBlob(`/api/v1/interviews/${id}/export/markdown`, filename)
  },

  getSummary(id: number): Promise<SmartSummaryView> {
    if (isDemoMode()) return mockApi.getSummary(id)
    return requestJson(`/api/v1/interviews/${id}/summary`, { method: 'GET' })
  },

  generateSummary(
    id: number,
    payload: GenerateSummaryPayload = {}
  ): Promise<GenerateSummaryResponse> {
    if (isDemoMode()) return mockApi.generateSummary(id, payload)
    return requestJson(`/api/v1/interviews/${id}/summary/generate`, {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  updateSummary(id: number, payload: UpdateSummaryPayload): Promise<SmartSummaryView> {
    if (isDemoMode()) return mockApi.updateSummary(id, payload)
    return requestJson(`/api/v1/interviews/${id}/summary`, {
      method: 'PATCH',
      body: JSON.stringify(payload),
    })
  },
}

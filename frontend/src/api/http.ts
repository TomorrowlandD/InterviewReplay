import type { ApiResponse } from '@/types/interview'

export class ApiError extends Error {
  code: number
  httpStatus: number

  constructor(code: number, message: string, httpStatus: number) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.httpStatus = httpStatus
  }
}

const API_BASE = (import.meta.env.VITE_API_BASE_URL || '').replace(/\/$/, '')

export function buildUrl(path: string, query?: Record<string, unknown>): string {
  const full = `${API_BASE}${path}`
  if (!query) return full
  const params = new URLSearchParams()
  for (const [k, v] of Object.entries(query)) {
    if (v !== undefined && v !== null && v !== '') {
      params.set(k, String(v))
    }
  }
  const qs = params.toString()
  return qs ? `${full}?${qs}` : full
}

export async function requestJson<T>(
  path: string,
  options: RequestInit & { query?: Record<string, unknown> } = {}
): Promise<T> {
  const { query, headers, ...rest } = options
  const url = buildUrl(path, query)
  const isFormData = rest.body instanceof FormData

  const response = await fetch(url, {
    ...rest,
    headers: {
      ...(isFormData ? {} : { 'Content-Type': 'application/json' }),
      ...headers,
    },
  })

  let payload: ApiResponse<T> | null = null
  try {
    payload = (await response.json()) as ApiResponse<T>
  } catch {
    if (!response.ok) {
      throw new ApiError(response.status * 100, `请求失败 (HTTP ${response.status})`, response.status)
    }
    throw new ApiError(50001, '响应格式解析失败', response.status)
  }

  if (!response.ok || payload.code !== 0) {
    throw new ApiError(
      payload.code ?? response.status * 100,
      payload.message || `请求失败 (HTTP ${response.status})`,
      response.status
    )
  }

  return payload.data
}

export interface UploadProgress {
  loaded: number
  total: number
  percent: number
}

export function uploadFormDataWithProgress<T>(
  path: string,
  formData: FormData,
  onProgress?: (progress: UploadProgress) => void
): Promise<T> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('POST', buildUrl(path))

    xhr.upload.addEventListener('progress', (event) => {
      if (!onProgress || !event.lengthComputable || event.total <= 0) return
      const percent = Math.min(100, Math.round((event.loaded / event.total) * 100))
      onProgress({
        loaded: event.loaded,
        total: event.total,
        percent,
      })
    })

    xhr.addEventListener('load', () => {
      const ok = xhr.status >= 200 && xhr.status < 300
      let payload: ApiResponse<T> | null = null
      try {
        payload = JSON.parse(xhr.responseText) as ApiResponse<T>
      } catch {
        if (!ok) {
          reject(new ApiError(xhr.status * 100, `上传失败 (HTTP ${xhr.status})`, xhr.status))
          return
        }
        reject(new ApiError(50001, '响应格式解析失败', xhr.status))
        return
      }

      if (!ok || payload.code !== 0) {
        reject(
          new ApiError(
            payload.code ?? xhr.status * 100,
            payload.message || `上传失败 (HTTP ${xhr.status})`,
            xhr.status
          )
        )
        return
      }

      resolve(payload.data)
    })

    xhr.addEventListener('error', () => {
      reject(new ApiError(0, '网络异常，录音上传失败，请检查网络或后端服务状态', 0))
    })

    xhr.addEventListener('abort', () => {
      reject(new ApiError(0, '录音上传已取消', 0))
    })

    xhr.send(formData)
  })
}

export async function downloadBlob(path: string, fallbackFilename: string): Promise<void> {
  const response = await fetch(buildUrl(path), { method: 'GET' })
  if (!response.ok) {
    throw new ApiError(response.status * 100, `导出失败 (HTTP ${response.status})`, response.status)
  }
  const blob = await response.blob()
  const disposition = response.headers.get('Content-Disposition') || ''
  let filename = fallbackFilename
  const utf8Match = disposition.match(/filename\*=UTF-8''([^;]+)/i)
  const plainMatch = disposition.match(/filename="?([^"]+)"?/i)
  if (utf8Match?.[1]) {
    filename = decodeURIComponent(utf8Match[1])
  } else if (plainMatch?.[1]) {
    filename = plainMatch[1]
  }

  const blobUrl = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = blobUrl
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(blobUrl), 1000)
}

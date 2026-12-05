import { interviewApi } from '@/api/interviews'
import type { JobDispatchResponse } from '@/types/interview'
import type { Md5WorkerResponse } from '@/workers/md5Worker'

export type MultipartUploadStage = 'hashing' | 'initializing' | 'uploading' | 'completing'

export interface MultipartUploadProgress {
  stage: MultipartUploadStage
  percent: number
  loadedBytes: number
  totalBytes: number
  uploadedParts: number
  totalParts: number
  resumed: boolean
}

export interface MultipartUploadOptions {
  concurrency?: number
  maxPartRetries?: number
  onProgress?: (progress: MultipartUploadProgress) => void
}

const DEFAULT_CONCURRENCY = 3
const DEFAULT_MAX_RETRIES = 3
const SIGN_BATCH_SIZE = 100

class PartUploadHttpError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

export function computeFileMd5(
  file: File,
  onProgress?: (loaded: number, total: number, percent: number) => void
): Promise<string> {
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('../workers/md5Worker.ts', import.meta.url), {
      type: 'module',
    })

    const cleanup = () => {
      worker.terminate()
    }

    worker.onmessage = (event: MessageEvent<Md5WorkerResponse>) => {
      const msg = event.data
      if (msg.type === 'progress') {
        onProgress?.(msg.loaded, msg.total, msg.percent)
      } else if (msg.type === 'done') {
        cleanup()
        resolve(msg.md5)
      } else if (msg.type === 'error') {
        cleanup()
        reject(new Error(msg.message))
      }
    }

    worker.onerror = (err) => {
      cleanup()
      reject(new Error(err.message || '计算文件指纹异常'))
    }

    worker.postMessage({ file })
  })
}

function expectedPartSize(
  partNumber: number,
  totalParts: number,
  partSize: number,
  fileSize: number
): number {
  if (partNumber < totalParts) {
    return partSize
  }
  return fileSize - (totalParts - 1) * partSize
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function putPartToOss(
  url: string,
  blob: Blob,
  onPartProgress: (loaded: number) => void
): Promise<void> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('PUT', url, true)

    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable) {
        onPartProgress(event.loaded)
      }
    }

    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        onPartProgress(blob.size)
        resolve()
      } else {
        reject(new PartUploadHttpError(xhr.status, `分片上传失败 (HTTP ${xhr.status})`))
      }
    }

    xhr.onerror = () => {
      reject(new Error('网络连接中断，分片上传失败'))
    }

    xhr.ontimeout = () => {
      reject(new Error('分片上传超时'))
    }

    xhr.send(blob)
  })
}

async function fetchSignedUrls(
  interviewId: number,
  uploadId: string,
  partNumbers: number[]
): Promise<Map<number, string>> {
  const urlMap = new Map<number, string>()
  for (let i = 0; i < partNumbers.length; i += SIGN_BATCH_SIZE) {
    const batch = partNumbers.slice(i, i + SIGN_BATCH_SIZE)
    const resp = await interviewApi.signMultipartParts(interviewId, uploadId, {
      partNumbers: batch,
    })
    for (const item of resp.urls) {
      urlMap.set(item.partNumber, item.url)
    }
  }
  return urlMap
}

export async function uploadAudioMultipart(
  interviewId: number,
  file: File,
  options: MultipartUploadOptions = {}
): Promise<JobDispatchResponse> {
  const concurrency = options.concurrency ?? DEFAULT_CONCURRENCY
  const maxRetries = options.maxPartRetries ?? DEFAULT_MAX_RETRIES
  const onProgress = options.onProgress

  // 1. Compute whole-file MD5 in Web Worker
  onProgress?.({
    stage: 'hashing',
    percent: 0,
    loadedBytes: 0,
    totalBytes: file.size,
    uploadedParts: 0,
    totalParts: 0,
    resumed: false,
  })
  const fileMd5 = await computeFileMd5(file, (loaded, total, percent) => {
    onProgress?.({
      stage: 'hashing',
      percent,
      loadedBytes: loaded,
      totalBytes: total,
      uploadedParts: 0,
      totalParts: 0,
      resumed: false,
    })
  })

  // 2. Init or resume multipart upload session
  onProgress?.({
    stage: 'initializing',
    percent: 0,
    loadedBytes: 0,
    totalBytes: file.size,
    uploadedParts: 0,
    totalParts: 0,
    resumed: false,
  })
  const initResp = await interviewApi.initMultipartUpload(interviewId, {
    fileName: file.name,
    fileSize: file.size,
    fileMd5,
    contentType: file.type || 'application/octet-stream',
  })

  const { uploadId, partSize, totalParts, resumed, uploadedParts } = initResp

  // Validate already-uploaded parts returned by OSS ListParts
  const validUploadedParts = new Set<number>()
  let baseUploadedBytes = 0
  for (const part of uploadedParts) {
    if (part.partNumber < 1 || part.partNumber > totalParts) continue
    const expected = expectedPartSize(part.partNumber, totalParts, partSize, file.size)
    if (part.size === expected) {
      validUploadedParts.add(part.partNumber)
      baseUploadedBytes += part.size
    }
  }

  const missingPartNumbers: number[] = []
  for (let p = 1; p <= totalParts; p += 1) {
    if (!validUploadedParts.has(p)) {
      missingPartNumbers.push(p)
    }
  }

  let completedPartsCount = validUploadedParts.size
  const inFlightBytes = new Map<number, number>()

  const emitUploadProgress = () => {
    let activeBytes = 0
    for (const loaded of inFlightBytes.values()) {
      activeBytes += loaded
    }
    const loadedBytes = Math.min(file.size, baseUploadedBytes + activeBytes)
    const percent = file.size > 0 ? Math.min(100, Math.round((loadedBytes / file.size) * 100)) : 100
    onProgress?.({
      stage: 'uploading',
      percent,
      loadedBytes,
      totalBytes: file.size,
      uploadedParts: completedPartsCount,
      totalParts,
      resumed,
    })
  }

  emitUploadProgress()

  // 3. Sign missing parts and upload directly to OSS with bounded concurrency
  if (missingPartNumbers.length > 0) {
    const urlMap = await fetchSignedUrls(interviewId, uploadId, missingPartNumbers)

    let cursor = 0
    let fatalError: Error | null = null

    const uploadSinglePart = async (partNumber: number): Promise<void> => {
      const start = (partNumber - 1) * partSize
      const end = Math.min(start + partSize, file.size)
      const blob = file.slice(start, end)
      let currentUrl = urlMap.get(partNumber)
      if (!currentUrl) {
        const refreshed = await fetchSignedUrls(interviewId, uploadId, [partNumber])
        currentUrl = refreshed.get(partNumber)
      }
      if (!currentUrl) {
        throw new Error(`无法获取分片 ${partNumber} 的预签名链接`)
      }

      for (let attempt = 0; attempt <= maxRetries; attempt += 1) {
        try {
          await putPartToOss(currentUrl, blob, (loaded) => {
            inFlightBytes.set(partNumber, loaded)
            emitUploadProgress()
          })
          inFlightBytes.delete(partNumber)
          baseUploadedBytes += blob.size
          completedPartsCount += 1
          emitUploadProgress()
          return
        } catch (err) {
          inFlightBytes.delete(partNumber)
          emitUploadProgress()

          if (attempt >= maxRetries) {
            throw err instanceof Error ? err : new Error(`分片 ${partNumber} 上传失败`)
          }

          // Re-sign single part URL on HTTP 403 (expired presigned URL)
          if (err instanceof PartUploadHttpError && err.status === 403) {
            const refreshed = await fetchSignedUrls(interviewId, uploadId, [partNumber])
            const newUrl = refreshed.get(partNumber)
            if (newUrl) {
              currentUrl = newUrl
              continue
            }
          }

          // Exponential backoff: 1s -> 2s -> 4s
          const backoffMs = 1000 * Math.pow(2, attempt)
          await sleep(backoffMs)
        }
      }
    }

    const workerCount = Math.min(concurrency, missingPartNumbers.length)
    const workers = Array.from({ length: workerCount }, async () => {
      while (!fatalError) {
        const idx = cursor
        cursor += 1
        if (idx >= missingPartNumbers.length) {
          break
        }
        const partNumber = missingPartNumbers[idx]
        try {
          await uploadSinglePart(partNumber)
        } catch (err) {
          fatalError = err instanceof Error ? err : new Error('分片上传中断')
          break
        }
      }
    })

    await Promise.all(workers)
    if (fatalError) {
      throw fatalError
    }
  }

  // 4. Complete multipart upload on backend and trigger StageOne
  onProgress?.({
    stage: 'completing',
    percent: 100,
    loadedBytes: file.size,
    totalBytes: file.size,
    uploadedParts: totalParts,
    totalParts,
    resumed,
  })
  return interviewApi.completeMultipartUpload(interviewId, uploadId)
}

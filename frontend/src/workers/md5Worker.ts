import SparkMD5 from 'spark-md5'

const CHUNK_SIZE = 2 * 1024 * 1024 // 2 MB

export interface Md5WorkerRequest {
  file: File
}

export type Md5WorkerResponse =
  | { type: 'progress'; loaded: number; total: number; percent: number }
  | { type: 'done'; md5: string }
  | { type: 'error'; message: string }

self.onmessage = async (event: MessageEvent<Md5WorkerRequest>) => {
  const { file } = event.data
  try {
    const spark = new SparkMD5.ArrayBuffer()
    const total = file.size
    let offset = 0

    while (offset < total) {
      const end = Math.min(offset + CHUNK_SIZE, total)
      const buffer = await file.slice(offset, end).arrayBuffer()
      spark.append(buffer)
      offset = end

      const percent = total > 0 ? Math.min(100, Math.round((offset / total) * 100)) : 100
      self.postMessage({
        type: 'progress',
        loaded: offset,
        total,
        percent,
      } satisfies Md5WorkerResponse)
    }

    const md5 = spark.end().toLowerCase()
    self.postMessage({ type: 'done', md5 } satisfies Md5WorkerResponse)
  } catch (err) {
    self.postMessage({
      type: 'error',
      message: err instanceof Error ? err.message : '计算文件指纹失败',
    } satisfies Md5WorkerResponse)
  }
}

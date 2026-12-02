/**
 * 为 Demo/Mock 模式生成一个真实可播放、可 seek 的短 WAV 音频 Blob URL（180 秒柔和脉冲），
 * 方便在无后端和无真实录音时完整测试播放器倍速、快退快进、点字跳转与签名过期续签。
 */
let cachedBlobUrl: string | null = null

export function getMockAudioBlobUrl(): string {
  if (cachedBlobUrl) return cachedBlobUrl

  const sampleRate = 8000
  const durationSeconds = 180
  const numSamples = sampleRate * durationSeconds
  const buffer = new ArrayBuffer(44 + numSamples * 2)
  const view = new DataView(buffer)

  const writeStr = (offset: number, str: string) => {
    for (let i = 0; i < str.length; i++) {
      view.setUint8(offset + i, str.charCodeAt(i))
    }
  }

  writeStr(0, 'RIFF')
  view.setUint32(4, 36 + numSamples * 2, true)
  writeStr(8, 'WAVE')
  writeStr(12, 'fmt ')
  view.setUint32(16, 16, true) // PCM
  view.setUint16(20, 1, true) // Linear PCM
  view.setUint16(22, 1, true) // Mono
  view.setUint32(24, sampleRate, true)
  view.setUint32(28, sampleRate * 2, true)
  view.setUint16(32, 2, true)
  view.setUint16(34, 16, true)
  writeStr(36, 'data')
  view.setUint32(40, numSamples * 2, true)

  // 生成轻柔的低音量提示音（每 5 秒一个极轻的柔和音符，不刺耳）
  for (let i = 0; i < numSamples; i++) {
    const t = i / sampleRate
    const beatPos = t % 5
    const env = beatPos < 0.25 ? Math.sin((beatPos / 0.25) * Math.PI) : 0
    const freq = Math.floor(t / 5) % 2 === 0 ? 440 : 523.25
    const sample = Math.sin(2 * Math.PI * freq * t) * env * 0.08
    view.setInt16(44 + i * 2, Math.max(-32768, Math.min(32767, Math.floor(sample * 32767))), true)
  }

  const blob = new Blob([buffer], { type: 'audio/wav' })
  cachedBlobUrl = URL.createObjectURL(blob)
  return cachedBlobUrl
}

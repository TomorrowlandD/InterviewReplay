<template>
  <div class="flex flex-wrap items-center gap-3 rounded-xl border border-slate-200/80 bg-slate-50/90 px-4 py-2.5">
    <audio
      ref="audioRef"
      preload="metadata"
      @timeupdate="handleTimeUpdate"
      @loadedmetadata="handleLoadedMetadata"
      @play="isPlaying = true"
      @pause="isPlaying = false"
      @ended="isPlaying = false"
      @error="handleAudioError"
    />

    <template v-if="!hasAudio">
      <div class="flex w-full items-center justify-between text-xs text-slate-500">
        <span>当前场次尚未上传录音，可在右侧「场次总结与设置」中补传录音。</span>
      </div>
    </template>

    <template v-else>
      <!-- 播放控制 -->
      <div class="flex items-center gap-1.5">
        <el-button
          circle
          size="small"
          title="后退 5 秒"
          :disabled="renewing"
          @click="skipSeconds(-5)"
        >
          <span class="text-[11px] font-semibold">-5</span>
        </el-button>

        <el-button
          type="primary"
          circle
          :loading="renewing"
          :title="isPlaying ? '暂停' : '播放'"
          @click="togglePlay"
        >
          <el-icon v-if="!renewing" :size="16">
            <VideoPause v-if="isPlaying" />
            <VideoPlay v-else />
          </el-icon>
        </el-button>

        <el-button
          circle
          size="small"
          title="前进 5 秒"
          :disabled="renewing"
          @click="skipSeconds(5)"
        >
          <span class="text-[11px] font-semibold">+5</span>
        </el-button>
      </div>

      <!-- 时间与进度条 -->
      <div class="flex min-w-[220px] flex-1 items-center gap-3">
        <span class="w-12 text-right font-mono text-xs text-slate-600 tabular-nums">
          {{ formatMs(currentMs) }}
        </span>
        <el-slider
          v-model="sliderMs"
          :min="0"
          :max="Math.max(effectiveDurationMs, 1000)"
          :show-tooltip="false"
          class="flex-1"
          @input="handleSliderInput"
          @change="handleSliderCommit"
        />
        <span class="w-12 font-mono text-xs text-slate-500 tabular-nums">
          {{ formatMs(effectiveDurationMs) }}
        </span>
      </div>

      <!-- 倍速切换 -->
      <div class="flex items-center gap-1">
        <button
          v-for="rate in PLAYBACK_RATES"
          :key="rate"
          type="button"
          class="cursor-pointer rounded-md border px-2 py-1 text-xs font-medium transition"
          :class="
            playbackRate === rate
              ? 'border-indigo-500 bg-indigo-50 text-indigo-700'
              : 'border-slate-200 bg-white text-slate-600 hover:border-slate-300'
          "
          @click="setPlaybackRate(rate)"
        >
          {{ rate }}x
        </button>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { VideoPause, VideoPlay } from '@element-plus/icons-vue'
import { interviewApi } from '@/api/interviews'
import { formatMs } from '@/utils/format'

const PLAYBACK_RATES = [1.0, 1.25, 1.5, 2.0] as const

const props = defineProps<{
  interviewId: number
  hasAudio: boolean
  durationMs: number | null
}>()

const emit = defineEmits<{
  (e: 'time-update', ms: number): void
}>()

const audioRef = ref<HTMLAudioElement | null>(null)
const audioUrl = ref<string | null>(null)
const expiresAtMs = ref<number>(0)
const isPlaying = ref(false)
const renewing = ref(false)
const playbackRate = ref<number>(1.0)

const currentMs = ref(0)
const sliderMs = ref(0)
const dragging = ref(false)
const loadedDurationMs = ref(0)

// 续签后需要恢复的目标位置和播放状态
let pendingSeekSec: number | null = null
let pendingAutoPlay = false
let consecutiveErrorCount = 0

const effectiveDurationMs = computed(() => {
  if (loadedDurationMs.value > 0) return loadedDurationMs.value
  return props.durationMs || 0
})

function isUrlExpiringSoon(): boolean {
  if (!audioUrl.value || !expiresAtMs.value) return true
  return Date.now() >= expiresAtMs.value - 30_000
}

async function ensureFreshAudioUrl(targetSec?: number, autoPlay = false): Promise<boolean> {
  if (!props.hasAudio) return false
  if (!isUrlExpiringSoon() && audioRef.value?.src) {
    return true
  }
  if (renewing.value) return false

  renewing.value = true
  try {
    const res = await interviewApi.getAudioUrl(props.interviewId)
    audioUrl.value = res.url
    const parsed = Date.parse(res.expiresAt)
    expiresAtMs.value = Number.isNaN(parsed) ? Date.now() + 29 * 60 * 1000 : parsed

    const audio = audioRef.value
    if (audio) {
      pendingSeekSec = targetSec ?? currentMs.value / 1000
      pendingAutoPlay = autoPlay
      audio.src = res.url
      audio.load()
    }
    consecutiveErrorCount = 0
    return true
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '获取播放链接失败')
    return false
  } finally {
    renewing.value = false
  }
}

function handleLoadedMetadata() {
  const audio = audioRef.value
  if (!audio) return
  if (Number.isFinite(audio.duration) && audio.duration > 0) {
    loadedDurationMs.value = Math.round(audio.duration * 1000)
  }
  audio.playbackRate = playbackRate.value
  if (pendingSeekSec !== null) {
    const safeTarget = Math.max(0, Math.min(pendingSeekSec, audio.duration || pendingSeekSec))
    audio.currentTime = safeTarget
    currentMs.value = Math.round(safeTarget * 1000)
    sliderMs.value = currentMs.value
    pendingSeekSec = null
  }
  if (pendingAutoPlay) {
    pendingAutoPlay = false
    audio.play().catch(() => {
      isPlaying.value = false
    })
  }
}

async function handleAudioError() {
  if (!props.hasAudio) return
  if (consecutiveErrorCount >= 2) {
    ElMessage.error('音频加载失败，请稍后重试')
    return
  }
  consecutiveErrorCount += 1
  const resumeSec = currentMs.value / 1000
  const shouldPlay = isPlaying.value || pendingAutoPlay
  audioUrl.value = null
  expiresAtMs.value = 0
  await ensureFreshAudioUrl(resumeSec, shouldPlay)
}

function handleTimeUpdate() {
  const audio = audioRef.value
  if (!audio) return
  const ms = Math.round(audio.currentTime * 1000)
  currentMs.value = ms
  if (!dragging.value) {
    sliderMs.value = ms
  }
  emit('time-update', ms)
}

async function togglePlay() {
  const audio = audioRef.value
  if (!audio || !props.hasAudio) return

  if (isPlaying.value) {
    audio.pause()
    return
  }

  if (isUrlExpiringSoon() || !audio.src) {
    await ensureFreshAudioUrl(currentMs.value / 1000, true)
    return
  }
  audio.playbackRate = playbackRate.value
  audio.play().catch(() => {
    isPlaying.value = false
  })
}

async function seekToMs(ms: number, autoPlay = true) {
  const audio = audioRef.value
  if (!audio || !props.hasAudio) return
  const targetSec = Math.max(0, ms / 1000)

  if (isUrlExpiringSoon() || !audio.src) {
    await ensureFreshAudioUrl(targetSec, autoPlay)
    return
  }

  audio.currentTime = targetSec
  currentMs.value = Math.round(targetSec * 1000)
  sliderMs.value = currentMs.value
  audio.playbackRate = playbackRate.value
  if (autoPlay) {
    audio.play().catch(() => {
      isPlaying.value = false
    })
  }
}

function skipSeconds(deltaSec: number) {
  const targetMs = Math.max(0, Math.min(effectiveDurationMs.value, currentMs.value + deltaSec * 1000))
  seekToMs(targetMs, isPlaying.value)
}

function handleSliderInput(val: number | number[]) {
  dragging.value = true
  if (typeof val === 'number') {
    sliderMs.value = val
  }
}

function handleSliderCommit(val: number | number[]) {
  dragging.value = false
  if (typeof val === 'number') {
    seekToMs(val, isPlaying.value)
  }
}

function setPlaybackRate(rate: number) {
  playbackRate.value = rate
  if (audioRef.value) {
    audioRef.value.playbackRate = rate
  }
}

watch(
  () => [props.interviewId, props.hasAudio] as const,
  async ([, hasAudio]) => {
    audioUrl.value = null
    expiresAtMs.value = 0
    currentMs.value = 0
    sliderMs.value = 0
    loadedDurationMs.value = 0
    if (hasAudio) {
      await ensureFreshAudioUrl(0, false)
    }
  }
)

onMounted(() => {
  if (props.hasAudio) {
    ensureFreshAudioUrl(0, false)
  }
})

defineExpose({
  seekToMs,
})
</script>

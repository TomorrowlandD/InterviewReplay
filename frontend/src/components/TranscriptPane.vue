<template>
  <section class="flex h-full flex-col overflow-hidden rounded-2xl border border-slate-200/80 bg-white shadow-sm">
    <!-- 顶部栏 -->
    <div class="flex flex-wrap items-center justify-between gap-2 border-b border-slate-100 px-4 py-3">
      <div class="flex items-center gap-2">
        <h2 class="m-0 text-sm font-semibold text-slate-800">逐字稿</h2>
        <span class="rounded bg-slate-100 px-1.5 py-0.5 text-[11px] text-slate-500 tabular-nums">
          {{ segments.length }} 句 · v{{ transcriptVersion }}
        </span>
      </div>

      <div class="flex items-center gap-2">
        <!-- 本地关键词搜索 -->
        <div v-if="!editMode" class="flex items-center gap-1">
          <el-input
            v-model="searchKeyword"
            size="small"
            placeholder="搜索逐字稿关键词..."
            clearable
            class="!w-44"
            :prefix-icon="Search"
          />
          <template v-if="searchMatches.length > 0">
            <span class="text-[11px] text-slate-500 tabular-nums">
              {{ activeMatchIdx + 1 }}/{{ searchMatches.length }}
            </span>
            <el-button size="small" link @click="jumpMatch(-1)">↑</el-button>
            <el-button size="small" link @click="jumpMatch(1)">↓</el-button>
          </template>
        </div>

        <!-- 模式切换按钮 -->
        <template v-if="!editMode">
          <el-button
            size="small"
            :disabled="segments.length === 0 || disabledEdit"
            @click="enterEditMode"
          >
            编辑文稿
          </el-button>
        </template>
        <template v-else>
          <el-button size="small" @click="cancelEditMode">取消</el-button>
          <el-button size="small" type="primary" :loading="saving" @click="confirmSave">
            确认保存
          </el-button>
        </template>
      </div>
    </div>

    <!-- 过期提示条 -->
    <div
      v-if="transcriptStale && !editMode"
      class="flex items-center justify-between gap-2 border-b border-amber-200 bg-amber-50/90 px-4 py-2 text-xs text-amber-900"
    >
      <span>
        逐字稿已更新（当前 v{{ transcriptVersion }}，问答基于 v{{ qaSourceVersion }}），右侧问答可能与最新文稿不一致。
      </span>
      <el-button size="small" type="warning" plain @click="$emit('request-reextract')">
        重新提取问答
      </el-button>
    </div>

    <!-- 编辑模式：说话人全局身份映射条 -->
    <div
      v-if="editMode"
      class="border-b border-indigo-100 bg-indigo-50/60 px-4 py-3 space-y-2"
    >
      <div class="flex flex-wrap items-center justify-between gap-1">
        <span class="text-xs font-semibold text-indigo-900">
          说话人全局身份映射
        </span>
        <span class="text-[11px] text-indigo-700">
          已修改 {{ dirtySeqCount }} 句 · 底层保留原始转写底稿
        </span>
      </div>
      <div class="flex flex-wrap items-center gap-3">
        <div
          v-for="spk in distinctSpeakerIds"
          :key="spk"
          class="flex items-center gap-1.5 rounded-lg border border-indigo-200 bg-white px-2.5 py-1"
        >
          <span class="text-xs font-mono text-slate-500">说话人 {{ spk }} →</span>
          <el-input
            v-model="draftMapping[spk]"
            size="small"
            placeholder="如：面试官 / 候选人"
            class="!w-28"
          />
          <button
            type="button"
            class="cursor-pointer rounded border-0 bg-slate-100 px-1.5 py-0.5 text-[11px] text-slate-600 hover:bg-indigo-100 hover:text-indigo-700"
            @click="draftMapping[spk] = '面试官'"
          >
            面试官
          </button>
          <button
            type="button"
            class="cursor-pointer rounded border-0 bg-slate-100 px-1.5 py-0.5 text-[11px] text-slate-600 hover:bg-indigo-100 hover:text-indigo-700"
            @click="draftMapping[spk] = '候选人'"
          >
            候选人
          </button>
        </div>
      </div>
    </div>

    <!-- 逐字稿列表 -->
    <div ref="scrollContainerRef" class="flex-1 overflow-y-auto px-3 py-3 space-y-1.5">
      <div v-if="segments.length === 0" class="py-16 text-center text-sm text-slate-400">
        暂无逐字稿内容，待转写完成后自动展示。
      </div>

      <!-- 阅读回听模式（默认：只读锁定，点击即跳音频） -->
      <template v-else-if="!editMode">
        <div
          v-for="seg in segments"
          :key="seg.seqId"
          :ref="(el) => setRowRef(seg.seqId, el as HTMLElement | null)"
          class="group cursor-pointer rounded-xl border px-3.5 py-2.5 transition"
          :class="getSegmentRowClass(seg)"
          @click="$emit('seek', seg.startMs)"
        >
          <div class="mb-1 flex items-center justify-between gap-2 text-xs">
            <div class="flex items-center gap-2">
              <span class="font-mono text-[11px] text-indigo-600 tabular-nums">
                {{ formatMs(seg.startMs) }}
              </span>
              <span
                class="rounded px-1.5 py-0.5 text-[11px] font-medium"
                :class="speakerPillClass(seg.speakerId)"
              >
                {{ resolveSpeakerName(seg.speakerId, speakerMapping) }}
              </span>
              <span class="font-mono text-[10px] text-slate-400">#{{ seg.seqId }}</span>
            </div>

            <span
              v-if="seg.editSource === 'MANUAL'"
              class="rounded bg-emerald-50 px-1.5 py-0.5 text-[10px] text-emerald-700"
            >
              人工修订
            </span>
            <span
              v-else-if="seg.editSource === 'AI'"
              class="rounded bg-slate-100 px-1.5 py-0.5 text-[10px] text-slate-500"
            >
              AI 校对
            </span>
          </div>

          <p
            class="m-0 text-sm leading-relaxed text-slate-800 whitespace-pre-wrap"
            v-html="highlightText(seg.editedText)"
          />
        </div>
      </template>

      <!-- 编辑校对模式 -->
      <template v-else>
        <div
          v-for="row in draftSegments"
          :key="row.seqId"
          class="rounded-xl border border-slate-200 bg-slate-50/50 p-3 space-y-2"
        >
          <div class="flex items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <span class="font-mono text-xs text-slate-500 tabular-nums">
                #{{ row.seqId }} · {{ formatMs(row.startMs) }}
              </span>
              <el-select v-model="row.speakerId" size="small" class="!w-36" filterable allow-create>
                <el-option
                  v-for="spk in distinctSpeakerIds"
                  :key="spk"
                  :label="`${spk} (${draftMapping[spk] || '未映射'})`"
                  :value="spk"
                />
              </el-select>
            </div>
            <el-button size="small" link type="primary" @click="$emit('seek', row.startMs)">
              试听本句
            </el-button>
          </div>

          <el-input
            v-model="row.editedText"
            type="textarea"
            :autosize="{ minRows: 2, maxRows: 5 }"
          />
        </div>
      </template>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import type { TranscriptSegment, TranscriptSegmentUpdate, UpdateTranscriptPayload } from '@/types/interview'
import { formatMs, resolveSpeakerName } from '@/utils/format'

const props = defineProps<{
  segments: TranscriptSegment[]
  speakerMapping: Record<string, string>
  transcriptVersion: number
  qaSourceVersion: number | null
  transcriptStale: boolean
  currentAudioMs: number
  highlightRange: { startSeqId: number; endSeqId: number } | null
  disabledEdit?: boolean
  saving?: boolean
}>()

const emit = defineEmits<{
  (e: 'seek', ms: number): void
  (e: 'save', payload: UpdateTranscriptPayload): void
  (e: 'request-reextract'): void
}>()

const scrollContainerRef = ref<HTMLElement | null>(null)
const rowRefs = new Map<number, HTMLElement>()
const searchKeyword = ref('')
const activeMatchIdx = ref(0)

const editMode = ref(false)
const draftMapping = reactive<Record<string, string>>({})
const draftSegments = ref<Array<{ seqId: number; startMs: number; speakerId: string; editedText: string }>>([])

function setRowRef(seqId: number, el: HTMLElement | null) {
  if (el) rowRefs.set(seqId, el)
  else rowRefs.delete(seqId)
}

const distinctSpeakerIds = computed(() => {
  const set = new Set<string>(Object.keys(props.speakerMapping || {}))
  for (const seg of props.segments) {
    set.add(seg.speakerId)
    set.add(seg.rawSpeakerId)
  }
  return Array.from(set).sort()
})

const searchMatches = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  if (!kw) return []
  return props.segments
    .filter((s) => s.editedText.toLowerCase().includes(kw))
    .map((s) => s.seqId)
})

watch(searchKeyword, () => {
  activeMatchIdx.value = 0
  if (searchMatches.value.length > 0) {
    scrollToSeq(searchMatches.value[0])
  }
})

function jumpMatch(delta: number) {
  if (searchMatches.value.length === 0) return
  activeMatchIdx.value =
    (activeMatchIdx.value + delta + searchMatches.value.length) % searchMatches.value.length
  scrollToSeq(searchMatches.value[activeMatchIdx.value])
}

function scrollToSeq(seqId: number) {
  const el = rowRefs.get(seqId)
  if (el) {
    el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  }
}

function isPlayingSegment(seg: TranscriptSegment): boolean {
  return props.currentAudioMs >= seg.startMs && props.currentAudioMs <= seg.endMs
}

function isHighlightedByQa(seg: TranscriptSegment): boolean {
  if (!props.highlightRange) return false
  return seg.seqId >= props.highlightRange.startSeqId && seg.seqId <= props.highlightRange.endSeqId
}

function getSegmentRowClass(seg: TranscriptSegment): string {
  if (isPlayingSegment(seg)) {
    return 'border-indigo-400 bg-indigo-50/80 shadow-sm'
  }
  if (isHighlightedByQa(seg)) {
    return 'border-indigo-200 bg-indigo-50/40'
  }
  return 'border-transparent hover:border-slate-200 hover:bg-slate-50'
}

function speakerPillClass(speakerId: string): string {
  const label = resolveSpeakerName(speakerId, props.speakerMapping)
  if (label.includes('面试官')) return 'bg-violet-50 text-violet-700'
  if (label.includes('候选人') || label === '我') return 'bg-sky-50 text-sky-700'
  return 'bg-slate-100 text-slate-600'
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function highlightText(text: string): string {
  const safe = escapeHtml(text)
  const kw = searchKeyword.value.trim()
  if (!kw) return safe
  const escapedKw = kw.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return safe.replace(
    new RegExp(`(${escapedKw})`, 'gi'),
    '<mark class="rounded bg-amber-200/90 px-0.5 text-slate-900">$1</mark>'
  )
}

function enterEditMode() {
  Object.keys(draftMapping).forEach((k) => delete draftMapping[k])
  for (const spk of distinctSpeakerIds.value) {
    draftMapping[spk] = props.speakerMapping[spk] || ''
  }
  draftSegments.value = props.segments.map((s) => ({
    seqId: s.seqId,
    startMs: s.startMs,
    speakerId: s.speakerId,
    editedText: s.editedText,
  }))
  editMode.value = true
}

function cancelEditMode() {
  editMode.value = false
}

const dirtySeqCount = computed(() => {
  if (!editMode.value) return 0
  let count = 0
  for (const row of draftSegments.value) {
    const orig = props.segments.find((s) => s.seqId === row.seqId)
    if (orig && (orig.speakerId !== row.speakerId || orig.editedText !== row.editedText)) {
      count++
    }
  }
  return count
})

function confirmSave() {
  const cleanedMapping: Record<string, string> = {}
  for (const [k, v] of Object.entries(draftMapping)) {
    if (v && v.trim()) cleanedMapping[k] = v.trim()
  }

  const updates: TranscriptSegmentUpdate[] = []
  for (const row of draftSegments.value) {
    const orig = props.segments.find((s) => s.seqId === row.seqId)
    if (!orig) continue
    if (orig.speakerId !== row.speakerId || orig.editedText !== row.editedText) {
      updates.push({
        seqId: row.seqId,
        speakerId: row.speakerId,
        editedText: row.editedText,
      })
    }
  }

  const mappingChanged =
    JSON.stringify(cleanedMapping) !== JSON.stringify(props.speakerMapping || {})
  if (!mappingChanged && updates.length === 0) {
    ElMessage.info('未检测到任何修改')
    editMode.value = false
    return
  }

  emit('save', {
    speakerMapping: cleanedMapping,
    updates,
  })
  editMode.value = false
}

defineExpose({
  scrollToSeq,
})
</script>

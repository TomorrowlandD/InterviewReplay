<template>
  <section
    class="flex h-full flex-col overflow-hidden rounded-2xl border border-slate-200/80 bg-white shadow-sm"
    @click="openMenuSeqId = null"
  >
    <!-- 顶部栏 -->
    <div class="flex flex-wrap items-center justify-between gap-2 border-b border-slate-100 px-4 py-3">
      <div class="flex items-center gap-2">
        <h2 class="m-0 text-sm font-semibold text-slate-800">逐字稿</h2>
        <span class="rounded bg-slate-100 px-1.5 py-0.5 text-[11px] text-slate-500 tabular-nums">
          {{ activeSegments.length }} 句 · v{{ transcriptVersion }}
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
          <el-button
            v-if="undoStack.length > 0"
            size="small"
            plain
            @click="undoLastAction"
          >
            撤销 ({{ undoStack.length }})
          </el-button>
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

    <!-- 编辑模式：说话人全局身份映射条 + 已删除/已合并切换 -->
    <div
      v-if="editMode"
      class="border-b border-indigo-100 bg-indigo-50/60 px-4 py-3 space-y-2"
    >
      <div class="flex flex-wrap items-center justify-between gap-1">
        <span class="text-xs font-semibold text-indigo-900">
          说话人全局身份映射
        </span>
        <div class="flex items-center gap-3 text-[11px] text-indigo-700">
          <span>已修改 {{ dirtySeqCount }} 句 · 底层保留原始底稿</span>
          <label
            v-if="draftHiddenCount > 0"
            class="inline-flex cursor-pointer items-center gap-1 font-medium text-indigo-800 select-none"
          >
            <input v-model="showHiddenInEdit" type="checkbox" class="cursor-pointer" />
            <span>显示已删除/已合并 ({{ draftHiddenCount }})</span>
          </label>
        </div>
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
      <div v-if="activeSegments.length === 0 && !editMode" class="py-16 text-center text-sm text-slate-400">
        暂无逐字稿内容，待转写完成后自动展示。
      </div>

      <!-- 阅读回听模式（默认：只展示 ACTIVE 句，只读锁定，点击即跳音频） -->
      <template v-else-if="!editMode">
        <div
          v-for="seg in activeSegments"
          :key="seg.seqId"
          :ref="(el) => setRowRef(seg.seqId, el as HTMLElement | null)"
          class="group cursor-pointer rounded-xl border px-3.5 py-2.5 transition"
          :class="getSegmentRowClass(seg)"
          style="content-visibility: auto; contain-intrinsic-size: 74px"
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

      <!-- 编辑校对模式（悬停显示「合并到上一句」+ 更多菜单收纳「删除本句」） -->
      <template v-else>
        <div
          v-for="row in visibleDraftSegments"
          :key="row.seqId"
          class="group relative rounded-xl border p-3 space-y-2 transition-colors"
          :class="
            row.status === 'ACTIVE'
              ? 'border-slate-200 bg-slate-50/50 hover:border-slate-300'
              : 'border-dashed border-slate-300 bg-slate-100/70 opacity-75'
          "
          style="content-visibility: auto; contain-intrinsic-size: 112px"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <span class="font-mono text-xs text-slate-500 tabular-nums">
                #{{ row.seqId }} · {{ formatMs(row.startMs) }}
              </span>
              <select
                v-if="row.status === 'ACTIVE'"
                v-model="row.speakerId"
                class="h-7 rounded-md border border-slate-300 bg-white px-2 text-xs text-slate-700 outline-none focus:border-indigo-500"
              >
                <option
                  v-for="spk in distinctSpeakerIds"
                  :key="spk"
                  :value="spk"
                >
                  {{ spk }} ({{ draftMapping[spk] || '未映射' }})
                </option>
              </select>
              <span
                v-else-if="row.status === 'MERGED'"
                class="rounded bg-indigo-100 px-1.5 py-0.5 text-[11px] font-medium text-indigo-700"
              >
                已合并至 #{{ row.mergedIntoSeqId }}
              </span>
              <span
                v-else
                class="rounded bg-rose-100 px-1.5 py-0.5 text-[11px] font-medium text-rose-700"
              >
                已删除
              </span>
            </div>

            <div class="flex items-center gap-1.5">
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent px-1.5 py-0.5 text-xs font-medium text-indigo-600 hover:underline"
                @click="$emit('seek', row.startMs)"
              >
                试听
              </button>

              <template v-if="row.status === 'ACTIVE'">
                <!-- 主要操作：仅悬停时显示「合并到上一句」 -->
                <button
                  v-if="findPrevActiveRow(row.seqId)"
                  type="button"
                  class="cursor-pointer rounded border border-indigo-200 bg-indigo-50 px-2 py-0.5 text-xs font-medium text-indigo-700 opacity-0 transition-opacity hover:bg-indigo-100 group-hover:opacity-100 focus:opacity-100"
                  title="合并到上一条有效句（支持顶部一键撤销）"
                  @click="mergeIntoPrevious(row)"
                >
                  合并到上一句
                </button>

                <!-- 右上角更多操作菜单（收纳低频「删除本句」） -->
                <div class="relative" @click.stop>
                  <button
                    type="button"
                    class="flex h-6 w-6 cursor-pointer items-center justify-center rounded-md border border-transparent bg-transparent text-sm font-bold text-slate-400 transition hover:border-slate-200 hover:bg-white hover:text-slate-700"
                    :class="
                      openMenuSeqId === row.seqId
                        ? 'opacity-100 border-slate-200 bg-white text-slate-700'
                        : 'opacity-40 group-hover:opacity-100 focus:opacity-100'
                    "
                    title="更多操作"
                    @click="toggleRowMenu(row.seqId)"
                  >
                    ⋯
                  </button>

                  <div
                    v-if="openMenuSeqId === row.seqId"
                    class="absolute right-0 top-7 z-20 w-28 rounded-lg border border-slate-200 bg-white py-1 shadow-lg"
                  >
                    <button
                      type="button"
                      class="w-full cursor-pointer border-0 bg-transparent px-3 py-1.5 text-left text-xs font-medium text-rose-600 hover:bg-rose-50"
                      @click="confirmDeleteRow(row)"
                    >
                      删除本句
                    </button>
                  </div>
                </div>
              </template>

              <button
                v-else
                type="button"
                class="cursor-pointer rounded border border-emerald-200 bg-emerald-50 px-2 py-0.5 text-xs font-medium text-emerald-700 hover:bg-emerald-100"
                @click="restoreRow(row)"
              >
                恢复原句
              </button>
            </div>
          </div>

          <textarea
            v-if="row.status === 'ACTIVE'"
            v-model="row.editedText"
            rows="2"
            class="w-full resize-y rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-sans text-sm leading-relaxed text-slate-800 outline-none focus:border-indigo-500"
          />
          <p v-else class="m-0 text-xs text-slate-500 line-through whitespace-pre-wrap">
            {{ row.rawText || row.editedText }}
          </p>
        </div>
      </template>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import type {
  SegmentStatus,
  TranscriptSegment,
  TranscriptSegmentUpdate,
  UpdateTranscriptPayload,
} from '@/types/interview'
import { formatMs, resolveSpeakerName } from '@/utils/format'

interface DraftRow {
  seqId: number
  startMs: number
  speakerId: string
  rawText: string
  editedText: string
  status: SegmentStatus
  mergedIntoSeqId: number | null
}

interface UndoEntry {
  label: string
  snapshots: Array<{
    seqId: number
    editedText: string
    status: SegmentStatus
    mergedIntoSeqId: number | null
  }>
}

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
const showHiddenInEdit = ref(false)
const openMenuSeqId = ref<number | null>(null)
const draftMapping = reactive<Record<string, string>>({})
const draftSegments = ref<DraftRow[]>([])
const undoStack = ref<UndoEntry[]>([])

function setRowRef(seqId: number, el: HTMLElement | null) {
  if (el) rowRefs.set(seqId, el)
  else rowRefs.delete(seqId)
}

const activeSegments = computed(() =>
  props.segments.filter((s) => (s.status || 'ACTIVE') === 'ACTIVE')
)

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
  return activeSegments.value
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
    rawText: s.rawText ?? s.editedText,
    editedText: s.editedText,
    status: s.status || 'ACTIVE',
    mergedIntoSeqId: s.mergedIntoSeqId ?? null,
  }))
  undoStack.value = []
  openMenuSeqId.value = null
  showHiddenInEdit.value = false
  editMode.value = true
}

function cancelEditMode() {
  openMenuSeqId.value = null
  undoStack.value = []
  editMode.value = false
}

function toggleRowMenu(seqId: number) {
  openMenuSeqId.value = openMenuSeqId.value === seqId ? null : seqId
}

const draftHiddenCount = computed(
  () => draftSegments.value.filter((r) => r.status !== 'ACTIVE').length
)

const visibleDraftSegments = computed(() =>
  showHiddenInEdit.value
    ? draftSegments.value
    : draftSegments.value.filter((r) => r.status === 'ACTIVE')
)

function findPrevActiveRow(seqId: number): DraftRow | null {
  let prev: DraftRow | null = null
  for (const r of draftSegments.value) {
    if (r.seqId === seqId) return prev
    if (r.status === 'ACTIVE') prev = r
  }
  return null
}

function pushUndo(label: string, rows: DraftRow[]) {
  undoStack.value.push({
    label,
    snapshots: rows.map((r) => ({
      seqId: r.seqId,
      editedText: r.editedText,
      status: r.status,
      mergedIntoSeqId: r.mergedIntoSeqId,
    })),
  })
}

function undoLastAction() {
  const entry = undoStack.value.pop()
  if (!entry) return
  const draftMap = new Map<number, DraftRow>()
  for (const r of draftSegments.value) {
    draftMap.set(r.seqId, r)
  }
  for (const snap of entry.snapshots) {
    const row = draftMap.get(snap.seqId)
    if (row) {
      row.editedText = snap.editedText
      row.status = snap.status
      row.mergedIntoSeqId = snap.mergedIntoSeqId
    }
  }
  ElMessage.info(`已撤销：${entry.label}`)
}

function mergeIntoPrevious(row: DraftRow) {
  const target = findPrevActiveRow(row.seqId)
  if (!target) return
  openMenuSeqId.value = null

  const affectedChildren = draftSegments.value.filter(
    (child) => child.status === 'MERGED' && child.mergedIntoSeqId === row.seqId
  )
  pushUndo(`合并 #${row.seqId} 到 #${target.seqId}`, [target, row, ...affectedChildren])

  const appendText = row.editedText.trim()
  if (appendText) {
    const base = target.editedText.trimEnd()
    target.editedText = base ? `${base}${appendText}` : appendText
  }
  row.status = 'MERGED'
  row.mergedIntoSeqId = target.seqId
  for (const child of affectedChildren) {
    child.mergedIntoSeqId = target.seqId
  }
  ElMessage.success(`已将 #${row.seqId} 合并到 #${target.seqId}（可点击顶部「撤销」）`)
}

async function confirmDeleteRow(row: DraftRow) {
  openMenuSeqId.value = null
  try {
    await ElMessageBox.confirm(
      `确认删除第 #${row.seqId} 句吗？删除后该句将从展示与 AI 问答提取中隐藏，底层仍保留原始底稿，可随时撤销或恢复。`,
      '删除本句',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      }
    )
    pushUndo(`删除 #${row.seqId}`, [row])
    row.status = 'DELETED'
    row.mergedIntoSeqId = null
    ElMessage.success(`已删除 #${row.seqId}（可点击顶部「撤销」）`)
  } catch {
    // 用户取消
  }
}

function restoreRow(row: DraftRow) {
  pushUndo(`恢复 #${row.seqId}`, [row])
  row.status = 'ACTIVE'
  row.mergedIntoSeqId = null
  row.editedText = row.rawText
}

const segmentBySeqMap = computed(() => {
  const map = new Map<number, TranscriptSegment>()
  for (const seg of props.segments) {
    map.set(seg.seqId, seg)
  }
  return map
})

function isRowDirty(row: DraftRow, orig: TranscriptSegment): boolean {
  const origStatus = orig.status || 'ACTIVE'
  const origMerged = orig.mergedIntoSeqId ?? null
  return (
    orig.speakerId !== row.speakerId ||
    orig.editedText !== row.editedText ||
    origStatus !== row.status ||
    origMerged !== row.mergedIntoSeqId
  )
}

const dirtySeqCount = computed(() => {
  if (!editMode.value) return 0
  const map = segmentBySeqMap.value
  let count = 0
  for (const row of draftSegments.value) {
    const orig = map.get(row.seqId)
    if (orig && isRowDirty(row, orig)) {
      count++
    }
  }
  return count
})

function confirmSave() {
  openMenuSeqId.value = null
  const cleanedMapping: Record<string, string> = {}
  for (const [k, v] of Object.entries(draftMapping)) {
    if (v && v.trim()) cleanedMapping[k] = v.trim()
  }

  const map = segmentBySeqMap.value
  const updates: TranscriptSegmentUpdate[] = []
  for (const row of draftSegments.value) {
    const orig = map.get(row.seqId)
    if (!orig) continue
    if (isRowDirty(row, orig)) {
      updates.push({
        seqId: row.seqId,
        speakerId: row.speakerId,
        editedText: row.editedText,
        status: row.status,
        mergedIntoSeqId: row.mergedIntoSeqId,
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
  undoStack.value = []
  editMode.value = false
}

defineExpose({
  scrollToSeq,
})
</script>

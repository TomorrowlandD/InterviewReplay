<template>
  <div class="flex min-h-0 flex-1 flex-col overflow-hidden">
    <!-- 顶部操作与状态条 -->
    <div class="flex flex-wrap items-center justify-between gap-2 border-b border-slate-100 bg-slate-50/60 px-4 py-2.5">
      <div class="flex flex-wrap items-center gap-2 text-xs text-slate-500">
        <span class="font-medium text-slate-700">{{ sceneLabel }} · 智能摘要</span>
        <span
          v-if="summary?.hasContent && summary.sourceTranscriptVersion !== null"
          class="rounded bg-slate-200/70 px-1.5 py-0.5 text-[11px] text-slate-600 tabular-nums"
        >
          基于逐字稿 v{{ summary.sourceTranscriptVersion }}
        </span>
        <span
          v-if="summary?.manuallyModified"
          class="rounded bg-amber-100 px-1.5 py-0.5 text-[11px] font-medium text-amber-800"
        >
          已人工修订
        </span>
      </div>

      <div class="flex items-center gap-2">
        <el-button
          v-if="canGenerate"
          size="small"
          :type="summary?.hasContent ? 'default' : 'primary'"
          :plain="!!summary?.hasContent"
          :loading="generating || isGenerating"
          @click="emit('generate', { forceRegenerate: Boolean(summary?.hasContent), isRetry: false })"
        >
          {{ summary?.hasContent ? '重新生成' : '生成智能摘要' }}
        </el-button>
      </div>
    </div>

    <!-- 主体滚动区 -->
    <div class="flex-1 overflow-y-auto p-4 space-y-4">
      <!-- 生成中提示条（有旧摘要时显示为只读预览态） -->
      <el-alert
        v-if="isGenerating"
        type="info"
        show-icon
        :closable="false"
        :title="
          summary?.hasContent
            ? '正在重新生成智能摘要，旧摘要当前为只读预览态（失败时将完整保留旧内容）'
            : '正在基于逐字稿生成智能摘要，可自由切换查看逐字稿或问答复盘...'
        "
      />

      <!-- 逐字稿变更过期提示条 -->
      <div
        v-if="!isGenerating && summary?.hasContent && summary.summaryStale"
        class="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-amber-200 bg-amber-50/80 px-3.5 py-2.5 text-xs text-amber-900"
      >
        <span>
          逐字稿已更新（v{{ summary.sourceTranscriptVersion }} → v{{ summary.transcriptVersion }}），当前智能摘要可能已过期。
        </span>
        <el-button
          size="small"
          type="warning"
          plain
          :loading="generating"
          @click="emit('generate', { forceRegenerate: true, isRetry: false })"
        >
          基于最新逐字稿重新生成
        </el-button>
      </div>

      <!-- 失败提示条（保留旧内容可读） -->
      <div
        v-if="summary?.status === 'FAILED'"
        class="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50/80 px-3.5 py-2.5 text-xs text-rose-800"
      >
        <span class="min-w-0 flex-1">
          智能摘要生成失败：{{ summary.lastErrorMessage || '请稍后重试' }}
        </span>
        <el-button
          v-if="canGenerate"
          size="small"
          type="danger"
          plain
          :loading="generating"
          @click="emit('generate', { forceRegenerate: true, isRetry: true })"
        >
          重试生成
        </el-button>
      </div>

      <!-- 首次生成中骨架屏 -->
      <div v-if="isGenerating && !summary?.hasContent" class="rounded-xl border border-slate-200/80 bg-white p-5">
        <el-skeleton :rows="7" animated />
      </div>

      <!-- 空态 -->
      <div
        v-else-if="!summary?.hasContent"
        class="rounded-xl border border-dashed border-slate-200 bg-slate-50/60 p-8 text-center space-y-3"
      >
        <div class="text-sm font-semibold text-slate-800">
          {{ canGenerate ? '尚未生成智能摘要' : '逐字稿尚未就绪' }}
        </div>
        <p class="mx-auto m-0 max-w-md text-xs leading-relaxed text-slate-500">
          {{
            canGenerate
              ? '一键生成整场面试总结、按对话阶段动态划分的章节时间轴、跨时间核心考察内容与后续关注事项，与结构化问答互补。'
              : '完成录音转写与 AI 预校对后，即可独立触发智能摘要（与结构化问答互不依赖、支持并行生成）。'
          }}
        </p>
        <el-button
          v-if="canGenerate"
          type="primary"
          :loading="generating"
          @click="emit('generate', { forceRegenerate: false, isRetry: false })"
        >
          生成智能摘要
        </el-button>
      </div>

      <!-- 已生成内容（生成中保持只读） -->
      <template v-else-if="content">
        <!-- 01 面试总结 -->
        <section class="rounded-xl border border-slate-200/80 bg-white p-4 space-y-2.5">
          <div class="flex items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <span class="rounded bg-indigo-50 px-1.5 py-0.5 text-[11px] font-semibold text-indigo-700 tabular-nums">
                01
              </span>
              <h3 class="m-0 text-sm font-semibold text-slate-900">面试总结</h3>
            </div>
            <el-button
              v-if="!editingOverview"
              size="small"
              link
              type="primary"
              :icon="Edit"
              :disabled="isReadOnly"
              @click="startEditOverview"
            >
              编辑
            </el-button>
          </div>

          <div v-if="editingOverview" class="space-y-2">
            <el-input
              v-model="overviewDraft"
              type="textarea"
              :autosize="{ minRows: 3, maxRows: 8 }"
              maxlength="1000"
              show-word-limit
            />
            <div class="flex justify-end gap-2">
              <el-button size="small" @click="editingOverview = false">取消</el-button>
              <el-button
                size="small"
                type="primary"
                :loading="saving"
                @click="saveOverview"
              >
                保存总结
              </el-button>
            </div>
          </div>
          <p v-else class="m-0 text-sm leading-relaxed text-slate-700 whitespace-pre-wrap">
            {{ content.overview }}
          </p>
        </section>

        <!-- 02 章节摘要 -->
        <section class="rounded-xl border border-slate-200/80 bg-white p-4 space-y-3">
          <div class="flex items-center gap-2">
            <span class="rounded bg-indigo-50 px-1.5 py-0.5 text-[11px] font-semibold text-indigo-700 tabular-nums">
              02
            </span>
            <h3 class="m-0 text-sm font-semibold text-slate-900">章节摘要</h3>
            <span class="text-xs text-slate-400">点击时间定位跳转原声与逐字稿</span>
          </div>

          <div class="space-y-2.5">
            <div
              v-for="ch in content.chapters"
              :key="ch.id"
              class="rounded-lg border border-slate-100 bg-slate-50/70 p-3 space-y-1.5 transition hover:border-indigo-200/80"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <button
                  type="button"
                  class="inline-flex items-center gap-1 rounded-full bg-indigo-50 px-2.5 py-0.5 text-xs font-medium text-indigo-700 tabular-nums hover:bg-indigo-100 transition cursor-pointer border-0"
                  @click="emit('jump-anchor', { startMs: ch.startMs, startSeqId: ch.startSeqId, endSeqId: ch.endSeqId })"
                >
                  <span>{{ formatRange(ch.startMs, ch.endMs) }}</span>
                </button>

                <el-button
                  v-if="editingChapterId !== ch.id"
                  size="small"
                  link
                  type="primary"
                  :icon="Edit"
                  :disabled="isReadOnly"
                  @click="startEditChapter(ch)"
                >
                  编辑
                </el-button>
              </div>

              <div v-if="editingChapterId === ch.id" class="space-y-2 pt-1">
                <el-input
                  v-model="chapterDraft.title"
                  size="small"
                  maxlength="128"
                  placeholder="章节标题"
                />
                <el-input
                  v-model="chapterDraft.summary"
                  type="textarea"
                  :autosize="{ minRows: 2, maxRows: 5 }"
                  maxlength="500"
                  placeholder="章节简介"
                />
                <div class="flex justify-end gap-2">
                  <el-button size="small" @click="editingChapterId = null">取消</el-button>
                  <el-button
                    size="small"
                    type="primary"
                    :loading="saving"
                    @click="saveChapter(ch.id)"
                  >
                    保存章节
                  </el-button>
                </div>
              </div>
              <template v-else>
                <div class="text-sm font-semibold text-slate-900">{{ ch.title }}</div>
                <p class="m-0 text-xs leading-relaxed text-slate-600">{{ ch.summary }}</p>
              </template>
            </div>
          </div>
        </section>

        <!-- 03 核心考察内容 -->
        <section class="rounded-xl border border-slate-200/80 bg-white p-4 space-y-3">
          <div class="flex items-center gap-2">
            <span class="rounded bg-indigo-50 px-1.5 py-0.5 text-[11px] font-semibold text-indigo-700 tabular-nums">
              03
            </span>
            <h3 class="m-0 text-sm font-semibold text-slate-900">核心考察内容</h3>
          </div>

          <div v-if="content.topicGroups.length === 0" class="text-xs text-slate-400">
            暂未归纳出独立知识主题
          </div>
          <div v-else class="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
            <div
              v-for="(group, idx) in content.topicGroups"
              :key="`${group.name}-${idx}`"
              class="rounded-lg border border-slate-100 bg-slate-50/70 p-3 space-y-2"
            >
              <div class="text-xs font-semibold text-slate-800">{{ group.name }}</div>
              <div class="flex flex-wrap gap-1.5">
                <span
                  v-for="(pt, pIdx) in group.points"
                  :key="`${pt}-${pIdx}`"
                  class="rounded-md border border-slate-200/80 bg-white px-2 py-0.5 text-xs text-slate-700"
                >
                  {{ pt }}
                </span>
              </div>
            </div>
          </div>
        </section>

        <!-- 04 后续关注事项 -->
        <section class="rounded-xl border border-slate-200/80 bg-white p-4 space-y-3">
          <div class="flex items-center gap-2">
            <span class="rounded bg-indigo-50 px-1.5 py-0.5 text-[11px] font-semibold text-indigo-700 tabular-nums">
              04
            </span>
            <h3 class="m-0 text-sm font-semibold text-slate-900">后续关注事项</h3>
          </div>

          <div
            v-if="
              content.followUps.explicitItems.length === 0 &&
              content.followUps.reviewClues.length === 0
            "
            class="text-xs text-slate-400"
          >
            本场面试未提取到明确的后续待办或薄弱复习线索
          </div>

          <!-- 面试中明确提及 -->
          <div v-if="content.followUps.explicitItems.length > 0" class="space-y-2">
            <div class="text-xs font-semibold text-slate-700">面试中明确提及</div>
            <div
              v-for="item in content.followUps.explicitItems"
              :key="item.id"
              class="flex items-start justify-between gap-2 rounded-lg border border-slate-100 bg-slate-50/70 px-3 py-2"
            >
              <div class="min-w-0 flex-1 space-y-1">
                <div class="text-xs leading-relaxed text-slate-800">{{ item.text }}</div>
                <button
                  v-if="item.startSeqId !== null"
                  type="button"
                  class="inline-flex items-center rounded bg-indigo-50 px-1.5 py-0.5 text-[11px] font-medium text-indigo-700 tabular-nums hover:bg-indigo-100 border-0 cursor-pointer"
                  @click="
                    emit('jump-anchor', {
                      startMs: item.startMs,
                      startSeqId: item.startSeqId,
                      endSeqId: item.endSeqId ?? item.startSeqId,
                    })
                  "
                >
                  定位原文 {{ formatRange(item.startMs, item.endMs) }}
                </button>
              </div>
              <el-button
                size="small"
                link
                type="danger"
                :icon="Delete"
                :disabled="isReadOnly || saving"
                title="删除此条（同步从导出中移除）"
                @click="deleteFollowUp(item.id)"
              />
            </div>
          </div>

          <!-- 复习线索（有原文依据） -->
          <div v-if="content.followUps.reviewClues.length > 0" class="space-y-2">
            <div class="flex items-center gap-1.5 text-xs font-semibold text-slate-700">
              <span>待确认复习线索</span>
              <span class="text-[11px] font-normal text-slate-400">基于原文卡顿/追问线索提取，可按需删除</span>
            </div>
            <div
              v-for="clue in content.followUps.reviewClues"
              :key="clue.id"
              class="flex items-start justify-between gap-2 rounded-lg border border-amber-100 bg-amber-50/40 px-3 py-2"
            >
              <div class="min-w-0 flex-1 space-y-1">
                <div class="text-xs font-medium leading-relaxed text-slate-800">{{ clue.text }}</div>
                <div class="text-[11px] leading-relaxed text-slate-500">
                  原文依据：{{ clue.evidence }}
                </div>
                <button
                  v-if="clue.startSeqId !== null"
                  type="button"
                  class="inline-flex items-center rounded bg-amber-100/80 px-1.5 py-0.5 text-[11px] font-medium text-amber-900 tabular-nums hover:bg-amber-200/80 border-0 cursor-pointer"
                  @click="
                    emit('jump-anchor', {
                      startMs: clue.startMs,
                      startSeqId: clue.startSeqId,
                      endSeqId: clue.endSeqId ?? clue.startSeqId,
                    })
                  "
                >
                  回听原声 {{ formatRange(clue.startMs, clue.endMs) }}
                </button>
              </div>
              <el-button
                size="small"
                link
                type="danger"
                :icon="Delete"
                :disabled="isReadOnly || saving"
                title="删除此条（同步从导出中移除）"
                @click="deleteFollowUp(clue.id)"
              />
            </div>
          </div>
        </section>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Delete, Edit } from '@element-plus/icons-vue'
import type {
  SmartSummaryView,
  SummaryChapter,
  UpdateSummaryPayload,
} from '@/types/interview'
import { formatMs } from '@/utils/format'

const props = defineProps<{
  summary: SmartSummaryView | null
  sceneLabel: string
  canGenerate: boolean
  generating: boolean
  saving: boolean
}>()

const emit = defineEmits<{
  (e: 'generate', options: { forceRegenerate: boolean; isRetry: boolean }): void
  (e: 'update', payload: UpdateSummaryPayload): void
  (
    e: 'jump-anchor',
    anchor: { startMs: number | null; startSeqId: number; endSeqId: number }
  ): void
}>()

const content = computed(() => props.summary?.content ?? null)
const isGenerating = computed(() => props.summary?.status === 'GENERATING')
const isReadOnly = computed(() => isGenerating.value || !props.summary?.hasContent)

const editingOverview = ref(false)
const overviewDraft = ref('')

const editingChapterId = ref<string | null>(null)
const chapterDraft = reactive({
  title: '',
  summary: '',
})

watch(isGenerating, (val) => {
  if (val) {
    editingOverview.value = false
    editingChapterId.value = null
  }
})

function formatRange(startMs: number | null, endMs: number | null): string {
  if (startMs === null) return ''
  if (endMs !== null && endMs >= startMs) {
    return `${formatMs(startMs)} – ${formatMs(endMs)}`
  }
  return formatMs(startMs)
}

function startEditOverview() {
  if (!content.value || isReadOnly.value) return
  overviewDraft.value = content.value.overview
  editingOverview.value = true
}

function saveOverview() {
  if (!props.summary) return
  const trimmed = overviewDraft.value.trim()
  if (!trimmed) {
    ElMessage.warning('面试总结不能为空')
    return
  }
  emit('update', {
    expectedSummaryVersion: props.summary.summaryVersion,
    overview: trimmed,
  })
  editingOverview.value = false
}

function startEditChapter(ch: SummaryChapter) {
  if (isReadOnly.value) return
  editingChapterId.value = ch.id
  chapterDraft.title = ch.title
  chapterDraft.summary = ch.summary
}

function saveChapter(chapterId: string) {
  if (!props.summary) return
  const title = chapterDraft.title.trim()
  const summary = chapterDraft.summary.trim()
  if (!title || !summary) {
    ElMessage.warning('章节标题和简介不能为空')
    return
  }
  emit('update', {
    expectedSummaryVersion: props.summary.summaryVersion,
    chapters: [{ id: chapterId, title, summary }],
  })
  editingChapterId.value = null
}

function deleteFollowUp(id: string) {
  if (!props.summary || isReadOnly.value) return
  emit('update', {
    expectedSummaryVersion: props.summary.summaryVersion,
    deletedFollowUpIds: [id],
  })
}
</script>

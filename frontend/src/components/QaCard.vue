<template>
  <article
    class="rounded-xl border bg-white p-4 shadow-sm transition"
    :class="active ? 'border-indigo-400 ring-1 ring-indigo-200' : 'border-slate-200/80 hover:border-slate-300'"
  >
    <!-- 顶部元信息与快捷操作 -->
    <div class="mb-2 flex flex-wrap items-center justify-between gap-2">
      <div class="flex flex-wrap items-center gap-2">
        <span class="font-mono text-xs font-semibold text-slate-400">Q{{ qa.sortOrder }}</span>
        <span
          class="rounded-md border px-2 py-0.5 text-[11px] font-medium"
          :class="CATEGORY_STYLE[qa.category]"
        >
          {{ qa.category }}
        </span>

        <!-- 时间锚点按钮 -->
        <button
          v-if="qa.startMs !== null"
          type="button"
          class="inline-flex cursor-pointer items-center gap-1 rounded-md border border-indigo-200 bg-indigo-50 px-2 py-0.5 font-mono text-[11px] font-medium text-indigo-700 transition hover:bg-indigo-100 tabular-nums"
          title="点击跳转对应录音时间点并定位逐字稿"
          @click="$emit('jump', qa)"
        >
          <el-icon :size="12"><VideoPlay /></el-icon>
          <span>{{ formatMs(qa.startMs) }}</span>
          <span v-if="qa.startSeqId !== null" class="text-indigo-400">
            (#{{ qa.startSeqId }}<template v-if="qa.endSeqId && qa.endSeqId !== qa.startSeqId">-{{ qa.endSeqId }}</template>)
          </span>
        </button>

        <span
          v-if="qa.source === 'MANUAL'"
          class="rounded bg-slate-100 px-1.5 py-0.5 text-[10px] text-slate-500"
        >
          手动添加
        </span>
      </div>

      <div class="flex items-center gap-1.5">
        <!-- 标星 -->
        <button
          type="button"
          class="cursor-pointer rounded-md border-0 bg-transparent p-1 transition hover:bg-amber-50"
          :title="qa.isStarred ? '取消标星' : '标星重点复盘'"
          @click="$emit('toggle-star', qa)"
        >
          <el-icon :size="16" :class="qa.isStarred ? 'text-amber-500' : 'text-slate-300 hover:text-amber-400'">
            <StarFilled v-if="qa.isStarred" />
            <Star v-else />
          </el-icon>
        </button>

        <!-- 掌握状态 -->
        <el-select
          :model-value="qa.masteryStatus"
          size="small"
          class="!w-24"
          @change="(val: MasteryStatus) => $emit('change-mastery', qa, val)"
        >
          <el-option label="待复盘" value="TODO" />
          <el-option label="已整理" value="ORGANIZED" />
          <el-option label="已掌握" value="MASTERED" />
        </el-select>

        <el-button size="small" link type="primary" @click="$emit('edit', qa)">编辑</el-button>
        <el-button size="small" link type="danger" @click="$emit('delete', qa)">删除</el-button>
      </div>
    </div>

    <!-- 问题标题 -->
    <h3 class="m-0 mb-2 text-[15px] font-semibold leading-snug text-slate-900">
      {{ qa.question }}
    </h3>

    <!-- 原始回答要点 -->
    <div v-if="qa.answerSummary" class="mb-2.5 rounded-lg bg-slate-50 px-3 py-2 text-xs leading-relaxed text-slate-700">
      <span class="font-medium text-slate-500">原始回答：</span>
      <span class="whitespace-pre-wrap">{{ qa.answerSummary }}</span>
    </div>

    <!-- 个人复盘笔记与补充参考/代码（快捷展开与内联编辑） -->
    <div class="space-y-2 border-t border-slate-100 pt-2.5">
      <div v-if="!inlineEditing" class="space-y-1.5">
        <div v-if="qa.userNotes" class="text-xs leading-relaxed text-slate-700">
          <span class="font-semibold text-indigo-700">复盘笔记：</span>
          <span class="whitespace-pre-wrap">{{ qa.userNotes }}</span>
        </div>
        <div v-if="qa.userReference" class="rounded-lg border border-slate-200 bg-slate-900 px-3 py-2 font-mono text-xs text-slate-100 overflow-x-auto">
          <pre class="m-0 whitespace-pre-wrap">{{ qa.userReference }}</pre>
        </div>
        <div>
          <el-button size="small" link type="primary" @click="startInlineEdit">
            {{ qa.userNotes || qa.userReference ? '修改笔记 / 补充参考' : '+ 添加复盘笔记或参考代码' }}
          </el-button>
        </div>
      </div>

      <div v-else class="space-y-2">
        <el-input
          v-model="draftNotes"
          type="textarea"
          :autosize="{ minRows: 2, maxRows: 5 }"
          placeholder="记录自己的复盘结论、卡壳点或改进方向..."
        />
        <el-input
          v-model="draftReference"
          type="textarea"
          :autosize="{ minRows: 2, maxRows: 6 }"
          placeholder="可选：补充题干、代码片段或参考思路..."
          class="font-mono"
        />
        <div class="flex justify-end gap-2">
          <el-button size="small" @click="inlineEditing = false">取消</el-button>
          <el-button size="small" type="primary" @click="saveInlineNotes">保存笔记</el-button>
        </div>
      </div>
    </div>
  </article>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { Star, StarFilled, VideoPlay } from '@element-plus/icons-vue'
import type { MasteryStatus, QaItem } from '@/types/interview'
import { CATEGORY_STYLE, formatMs } from '@/utils/format'

const props = defineProps<{
  qa: QaItem
  active?: boolean
}>()

const emit = defineEmits<{
  (e: 'jump', qa: QaItem): void
  (e: 'toggle-star', qa: QaItem): void
  (e: 'change-mastery', qa: QaItem, status: MasteryStatus): void
  (e: 'save-notes', qa: QaItem, payload: { userNotes: string; userReference: string }): void
  (e: 'edit', qa: QaItem): void
  (e: 'delete', qa: QaItem): void
}>()

const inlineEditing = ref(false)
const draftNotes = ref('')
const draftReference = ref('')

function startInlineEdit() {
  draftNotes.value = props.qa.userNotes || ''
  draftReference.value = props.qa.userReference || ''
  inlineEditing.value = true
}

function saveInlineNotes() {
  emit('save-notes', props.qa, {
    userNotes: draftNotes.value.trim(),
    userReference: draftReference.value.trim(),
  })
  inlineEditing.value = false
}
</script>

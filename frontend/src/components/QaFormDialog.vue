<template>
  <el-dialog
    :model-value="visible"
    :title="editingQa ? '编辑问答记录' : '手动新增问答'"
    width="560px"
    destroy-on-close
    @close="$emit('update:visible', false)"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top">
      <div class="grid grid-cols-2 gap-4">
        <el-form-item label="环节分类" prop="category">
          <el-select v-model="form.category" class="!w-full">
            <el-option v-for="cat in categoryOptions" :key="cat" :label="cat" :value="cat" />
          </el-select>
        </el-form-item>

        <el-form-item label="掌握状态" prop="masteryStatus">
          <el-select v-model="form.masteryStatus" class="!w-full">
            <el-option label="待复盘" value="TODO" />
            <el-option label="已整理" value="ORGANIZED" />
            <el-option label="已掌握" value="MASTERED" />
          </el-select>
        </el-form-item>
      </div>

      <el-form-item label="面试问题" prop="question">
        <el-input v-model="form.question" placeholder="输入提炼后的面试官提问" maxlength="512" />
      </el-form-item>

      <el-form-item label="原始回答要点">
        <el-input
          v-model="form.answerSummary"
          type="textarea"
          :autosize="{ minRows: 2, maxRows: 5 }"
          placeholder="概括当时回答的核心内容"
        />
      </el-form-item>

      <div v-if="!editingQa" class="grid grid-cols-2 gap-4">
        <el-form-item label="关联起始句序号（可选）">
          <el-input-number v-model="form.startSeqId" :min="1" controls-position="right" class="!w-full" />
        </el-form-item>
        <el-form-item label="关联结束句序号（可选）">
          <el-input-number v-model="form.endSeqId" :min="1" controls-position="right" class="!w-full" />
        </el-form-item>
      </div>

      <el-form-item label="个人复盘笔记">
        <el-input
          v-model="form.userNotes"
          type="textarea"
          :autosize="{ minRows: 2, maxRows: 4 }"
          placeholder="记录复盘结论、薄弱点与改进方向"
        />
      </el-form-item>

      <el-form-item :label="sceneMeta.referenceLabel">
        <el-input
          v-model="form.userReference"
          type="textarea"
          :autosize="{ minRows: 2, maxRows: 5 }"
          :placeholder="sceneMeta.referencePlaceholder"
        />
      </el-form-item>

      <el-checkbox v-model="form.isStarred">标星为重点复盘题目</el-checkbox>
    </el-form>

    <template #footer>
      <el-button @click="$emit('update:visible', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="handleSubmit">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import type {
  CreateQaPayload,
  InterviewType,
  MasteryStatus,
  QaCategory,
  QaItem,
  UpdateQaPayload,
} from '@/types/interview'
import { getSceneMeta } from '@/utils/format'

const props = defineProps<{
  visible: boolean
  editingQa: QaItem | null
  interviewType?: InterviewType
  saving?: boolean
}>()

const sceneMeta = computed(() => getSceneMeta(props.interviewType))
const categoryOptions = computed<QaCategory[]>(() => {
  const base = [...sceneMeta.value.categories]
  if (props.editingQa && !base.includes(props.editingQa.category)) {
    base.unshift(props.editingQa.category)
  }
  return base
})

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
  (e: 'create', payload: CreateQaPayload): void
  (e: 'update', qaId: number, payload: UpdateQaPayload): void
}>()

const formRef = ref<FormInstance>()

const form = reactive({
  category: '基础知识' as QaCategory,
  question: '',
  answerSummary: '',
  startSeqId: undefined as number | undefined,
  endSeqId: undefined as number | undefined,
  userNotes: '',
  userReference: '',
  masteryStatus: 'TODO' as MasteryStatus,
  isStarred: false,
})

const rules: FormRules = {
  category: [{ required: true, message: '请选择环节分类', trigger: 'change' }],
  question: [{ required: true, message: '请输入面试问题', trigger: 'blur' }],
}

watch(
  () => [props.visible, props.editingQa] as const,
  ([vis, qa]) => {
    if (!vis) return
    if (qa) {
      form.category = qa.category
      form.question = qa.question
      form.answerSummary = qa.answerSummary || ''
      form.startSeqId = qa.startSeqId ?? undefined
      form.endSeqId = qa.endSeqId ?? undefined
      form.userNotes = qa.userNotes || ''
      form.userReference = qa.userReference || ''
      form.masteryStatus = qa.masteryStatus
      form.isStarred = qa.isStarred
    } else {
      form.category = sceneMeta.value.defaultQaCategory
      form.question = ''
      form.answerSummary = ''
      form.startSeqId = undefined
      form.endSeqId = undefined
      form.userNotes = ''
      form.userReference = ''
      form.masteryStatus = 'TODO'
      form.isStarred = false
    }
  }
)

async function handleSubmit() {
  if (!formRef.value) return
  const ok = await formRef.value.validate().catch(() => false)
  if (!ok) return

  if (props.editingQa) {
    emit('update', props.editingQa.id, {
      category: form.category,
      question: form.question.trim(),
      answerSummary: form.answerSummary.trim(),
      userNotes: form.userNotes.trim(),
      userReference: form.userReference.trim(),
      masteryStatus: form.masteryStatus,
      isStarred: form.isStarred,
    })
  } else {
    emit('create', {
      category: form.category,
      question: form.question.trim(),
      answerSummary: form.answerSummary.trim() || undefined,
      startSeqId: form.startSeqId ?? null,
      endSeqId: form.endSeqId ?? null,
      userNotes: form.userNotes.trim() || undefined,
      userReference: form.userReference.trim() || undefined,
      masteryStatus: form.masteryStatus,
      isStarred: form.isStarred,
    })
  }
}
</script>

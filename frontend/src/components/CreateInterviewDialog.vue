<template>
  <el-dialog
    :model-value="visible"
    title="新建面试档案"
    width="560px"
    destroy-on-close
    :close-on-click-modal="!submitting"
    :close-on-press-escape="!submitting"
    :show-close="!submitting"
    :before-close="handleBeforeClose"
    @close="handleClose"
  >
    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      :disabled="submitting"
      label-position="top"
      class="space-y-1"
    >
      <div class="grid grid-cols-2 gap-4">
        <el-form-item label="公司名称" prop="company">
          <el-input v-model="form.company" placeholder="例如：字节跳动" maxlength="128" />
        </el-form-item>
        <el-form-item label="投递岗位" prop="position">
          <el-input v-model="form.position" placeholder="例如：Java 后端开发实习生" maxlength="128" />
        </el-form-item>
      </div>

      <div class="grid grid-cols-3 gap-4">
        <el-form-item label="面试轮次" prop="roundName">
          <el-input v-model="form.roundName" placeholder="如：一面 / 二面 / HR面" maxlength="64" />
        </el-form-item>
        <el-form-item label="面试时间" prop="interviewTime">
          <el-date-picker
            v-model="form.interviewTime"
            type="datetime"
            format="YYYY-MM-DD HH:mm"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选择面试时间"
            class="!w-full"
          />
        </el-form-item>
        <el-form-item label="面试结果" prop="resultStatus">
          <el-select v-model="form.resultStatus" class="!w-full">
            <el-option label="等待结果" value="PENDING" />
            <el-option label="通过" value="PASSED" />
            <el-option label="未通过" value="FAILED" />
          </el-select>
        </el-form-item>
      </div>

      <el-form-item label="上传面试录音（可选，支持创建后立即开始转写与 AI 预校对）">
        <div
          class="w-full rounded-xl border border-dashed border-slate-300 bg-slate-50/70 p-4 text-center transition hover:border-indigo-400 hover:bg-indigo-50/30"
          @dragover.prevent
          @drop.prevent="handleDrop"
        >
          <input
            ref="fileInputRef"
            type="file"
            class="hidden"
            accept=".mp3,.m4a,.wav,.aac,.flac,.ogg"
            @change="handleFileChange"
          />
          <div v-if="!selectedFile" class="space-y-1.5">
            <el-icon class="text-slate-400" :size="28"><UploadFilled /></el-icon>
            <div class="text-sm text-slate-600">
              拖拽录音文件到此处，或
              <button
                type="button"
                class="font-medium text-indigo-600 hover:underline bg-transparent border-0 cursor-pointer p-0"
                @click="fileInputRef?.click()"
              >
                点击选择文件
              </button>
            </div>
            <p class="m-0 text-xs text-slate-400">
              支持 .mp3 / .m4a / .wav / .aac / .flac / .ogg，单个文件不超过 200MB
            </p>
          </div>

          <div v-else class="space-y-2.5 text-left">
            <div class="flex items-center justify-between gap-3">
              <div class="min-w-0">
                <div class="truncate text-sm font-medium text-slate-800">{{ selectedFile.name }}</div>
                <div class="text-xs text-slate-500">
                  {{ formatMb(selectedFile.size) }} MB
                </div>
              </div>
              <el-button link type="danger" :disabled="submitting" @click="clearFile">移除</el-button>
            </div>

            <!-- 实时上传进度条 -->
            <div
              v-if="submitting"
              class="rounded-lg border border-indigo-200/80 bg-indigo-50/60 px-3 py-2.5 space-y-1.5"
            >
              <div class="flex items-center justify-between gap-2 text-xs">
                <span class="font-medium text-indigo-900">{{ uploadStatusText }}</span>
                <span class="shrink-0 tabular-nums font-semibold text-indigo-700">
                  {{ uploadPercent }}%
                </span>
              </div>
              <el-progress
                :percentage="uploadPercent"
                :stroke-width="8"
                :show-text="false"
                :striped="uploadPercent >= 100"
                :striped-flow="uploadPercent >= 100"
              />
              <div class="flex items-center justify-between text-[11px] text-indigo-700/80 tabular-nums">
                <span>
                  {{ formatMb(uploadedBytes) }} / {{ formatMb(uploadTotalBytes || selectedFile.size) }} MB
                </span>
                <span>上传期间已锁定弹窗，请勿关闭或刷新页面</span>
              </div>
            </div>
          </div>
        </div>
      </el-form-item>

      <!-- 隐私与第三方 AI 服务透明告知 -->
      <div class="rounded-lg border border-amber-200 bg-amber-50/80 px-3.5 py-2.5 text-xs leading-relaxed text-amber-900">
        <div class="font-semibold mb-0.5">隐私与外部处理说明</div>
        <div>
          录音文件将存储于你的个人私有阿里云 OSS（不公开访问），并通过临时签名链接交由
          <strong>阿里云百炼 Paraformer-v2</strong> 完成语音转写与说话人分离；转写文本将发送至
          <strong>DeepSeek</strong> 进行增量术语纠错与结构化问答提取。你可随时彻底删除全部录音与复盘数据。
        </div>
      </div>
    </el-form>

    <template #footer>
      <div class="flex items-center justify-end gap-2">
        <el-button :disabled="submitting" @click="handleClose">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">
          {{ submitButtonText }}
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onUnmounted, reactive, ref, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { UploadFilled } from '@element-plus/icons-vue'
import { interviewApi } from '@/api/interviews'
import type { ResultStatus } from '@/types/interview'
import { validateAudioFile } from '@/utils/format'

const props = defineProps<{
  visible: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
  (e: 'created', interviewId: number): void
}>()

const formRef = ref<FormInstance>()
const fileInputRef = ref<HTMLInputElement | null>(null)
const selectedFile = ref<File | null>(null)
const submitting = ref(false)
const uploadPhase = ref<'idle' | 'creating' | 'uploading'>('idle')
const uploadPercent = ref(0)
const uploadedBytes = ref(0)
const uploadTotalBytes = ref(0)
const createdInterviewId = ref<number | null>(null)

function formatMb(bytes: number): string {
  return (bytes / 1024 / 1024).toFixed(2)
}

const uploadStatusText = computed(() => {
  if (uploadPhase.value === 'creating') {
    return '正在创建面试档案...'
  }
  if (uploadPercent.value >= 100) {
    return '文件已传输至服务端，正在写入私有 OSS 并启动转码...'
  }
  return '正在上传面试录音...'
})

const submitButtonText = computed(() => {
  if (submitting.value && selectedFile.value) {
    if (uploadPhase.value === 'creating') return '创建档案中...'
    if (uploadPercent.value >= 100) return '正在写入 OSS...'
    return `上传中 ${uploadPercent.value}%`
  }
  return selectedFile.value ? '创建并上传解析' : '仅创建档案'
})

function handleBeforeUnload(e: BeforeUnloadEvent) {
  if (!submitting.value) return
  e.preventDefault()
  e.returnValue = ''
}

function setUnloadGuard(enabled: boolean) {
  if (typeof window === 'undefined') return
  if (enabled) {
    window.addEventListener('beforeunload', handleBeforeUnload)
  } else {
    window.removeEventListener('beforeunload', handleBeforeUnload)
  }
}

onUnmounted(() => {
  setUnloadGuard(false)
})

function defaultDateTime(): string {
  const d = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}:00`
}

const form = reactive({
  company: '',
  position: '',
  roundName: '一面',
  interviewTime: defaultDateTime(),
  resultStatus: 'PENDING' as ResultStatus,
})

const rules: FormRules = {
  company: [{ required: true, message: '请输入公司名称', trigger: 'blur' }],
  position: [{ required: true, message: '请输入投递岗位', trigger: 'blur' }],
  roundName: [{ required: true, message: '请输入面试轮次', trigger: 'blur' }],
  interviewTime: [{ required: true, message: '请选择面试时间', trigger: 'change' }],
}

watch(
  () => props.visible,
  (val) => {
    if (val) {
      form.company = ''
      form.position = ''
      form.roundName = '一面'
      form.interviewTime = defaultDateTime()
      form.resultStatus = 'PENDING'
      selectedFile.value = null
      uploadPhase.value = 'idle'
      uploadPercent.value = 0
      uploadedBytes.value = 0
      uploadTotalBytes.value = 0
      createdInterviewId.value = null
    }
  }
)

function acceptFile(file: File | undefined) {
  if (submitting.value || !file) return
  const err = validateAudioFile(file)
  if (err) {
    ElMessage.error(err)
    return
  }
  selectedFile.value = file
}

function handleFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  acceptFile(input.files?.[0])
  input.value = ''
}

function handleDrop(e: DragEvent) {
  acceptFile(e.dataTransfer?.files?.[0])
}

function clearFile() {
  if (submitting.value) return
  selectedFile.value = null
}

function handleBeforeClose(done: () => void) {
  if (submitting.value) {
    ElMessage.warning('录音正在上传中，请勿关闭弹窗')
    return
  }
  done()
}

function handleClose() {
  if (submitting.value) return
  emit('update:visible', false)
}

async function handleSubmit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  uploadPhase.value = 'creating'
  uploadPercent.value = 0
  uploadedBytes.value = 0
  uploadTotalBytes.value = selectedFile.value?.size ?? 0
  setUnloadGuard(Boolean(selectedFile.value))

  try {
    let id = createdInterviewId.value
    if (id === null) {
      const created = await interviewApi.createInterview({
        company: form.company.trim(),
        position: form.position.trim(),
        roundName: form.roundName.trim(),
        interviewTime: form.interviewTime,
        resultStatus: form.resultStatus,
      })
      id = created.id
      createdInterviewId.value = id
    }

    if (selectedFile.value) {
      uploadPhase.value = 'uploading'
      await interviewApi.uploadAudio(id, selectedFile.value, (progress) => {
        uploadPercent.value = progress.percent
        uploadedBytes.value = progress.loaded
        uploadTotalBytes.value = progress.total
      })
      ElMessage.success('已创建档案并开始异步转码与转写')
    } else {
      ElMessage.success('面试档案已创建')
    }

    createdInterviewId.value = null
    emit('update:visible', false)
    emit('created', id)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '创建失败')
  } finally {
    submitting.value = false
    uploadPhase.value = 'idle'
    setUnloadGuard(false)
  }
}
</script>

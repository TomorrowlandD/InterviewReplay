<template>
  <div class="flex h-screen flex-col overflow-hidden bg-slate-50">
    <!-- 顶部粘性头部 + 播放器 -->
    <header class="shrink-0 border-b border-slate-200/80 bg-white px-6 py-3 shadow-sm">
      <div class="mx-auto max-w-[1440px] space-y-3">
        <!-- 第一行：返回、标题、状态与主操作 -->
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div class="flex min-w-0 items-center gap-3">
            <el-button size="small" :icon="ArrowLeft" @click="goBack">返回列表</el-button>
            <div v-if="detail" class="flex min-w-0 flex-wrap items-center gap-2">
              <span
                class="rounded border px-1.5 py-0.5 text-[11px] font-medium"
                :class="sceneMeta.badgeClass"
              >
                {{ sceneMeta.label }}
              </span>
              <h1 class="m-0 truncate text-base font-semibold text-slate-900">
                {{ detail.company }} · {{ detail.position }}
              </h1>
              <span class="rounded bg-slate-100 px-2 py-0.5 text-xs font-medium text-slate-600">
                {{ detail.roundName }}
              </span>
              <StatusBadge :status="detail.analysisStatus" />
              <span
                v-if="demoActive"
                class="rounded bg-amber-100 px-1.5 py-0.5 text-[11px] font-medium text-amber-800"
              >
                Demo 模式
              </span>
            </div>
          </div>

          <div v-if="detail" class="flex flex-wrap items-center gap-2">
            <!-- 失败操作 -->
            <el-button
              v-if="isFailedStatus(detail.analysisStatus)"
              size="small"
              type="warning"
              :loading="actionLoading"
              @click="handleRetry"
            >
              断点重试
            </el-button>
            <el-button
              v-if="detail.analysisStatus === 'PROOFREAD_FAILED'"
              size="small"
              plain
              :loading="actionLoading"
              @click="handleSkipProofread"
            >
              跳过校对直接查看
            </el-button>

            <!-- 方案一核心动作：触发提取 / 重新提取 -->
            <el-button
              v-if="canExtractQa"
              size="small"
              type="primary"
              :loading="actionLoading || detail.analysisStatus === 'EXTRACTING'"
              @click="requestExtractQa(false)"
            >
              {{ detail.qaCount > 0 ? '重新提取问答' : '提取结构化问答' }}
            </el-button>

            <!-- 导出 Markdown -->
            <el-button
              size="small"
              :icon="Download"
              @click="handleExportMarkdown"
            >
              导出 Markdown
            </el-button>
          </div>
        </div>

        <!-- 失败提示条 -->
        <el-alert
          v-if="detail && isFailedStatus(detail.analysisStatus) && detail.lastErrorMessage"
          type="error"
          show-icon
          :closable="false"
          :title="`当前阶段异常：${detail.lastErrorMessage}`"
        />

        <!-- 第二行：音频播放器 -->
        <AudioPlayerBar
          v-if="detail"
          ref="playerRef"
          :interview-id="detail.id"
          :has-audio="detail.hasAudio"
          :duration-ms="detail.audioDurationMs"
          @time-update="currentAudioMs = $event"
        />
      </div>
    </header>

    <!-- 主体双栏工作区 -->
    <main class="min-h-0 flex-1 overflow-hidden px-6 py-4">
      <div v-if="loading" class="mx-auto max-w-[1440px]">
        <el-skeleton :rows="8" animated class="rounded-2xl bg-white p-6" />
      </div>

      <div
        v-else-if="detail"
        class="mx-auto grid h-full max-w-[1440px] grid-cols-1 gap-4 lg:grid-cols-12"
      >
        <!-- 左栏：逐字稿区 -->
        <div class="min-h-0 lg:col-span-5">
          <TranscriptPane
            ref="transcriptPaneRef"
            :segments="segments"
            :speaker-mapping="speakerMapping"
            :interview-type="detail.interviewType"
            :transcript-version="transcriptVersion"
            :qa-source-version="qaSourceVersion"
            :transcript-stale="transcriptStale"
            :current-audio-ms="currentAudioMs"
            :highlight-range="highlightRange"
            :disabled-edit="isRunningStatus(detail.analysisStatus)"
            :saving="savingTranscript"
            @seek="handleSeekFromTranscript"
            @save="handleSaveTranscript"
            @request-reextract="requestExtractQa(false)"
          />
        </div>

        <!-- 右栏：三 Tab 复盘工作区 -->
        <section class="flex min-h-0 flex-col overflow-hidden rounded-2xl border border-slate-200/80 bg-white shadow-sm lg:col-span-7">
          <div class="flex items-center justify-between border-b border-slate-100 px-4 pt-2">
            <el-tabs v-model="activeTab" class="detail-tabs flex-1">
              <el-tab-pane label="问答复盘" name="qas">
                <template #label>
                  <span class="inline-flex items-center gap-1.5 text-sm font-medium">
                    <span>问答复盘</span>
                    <span class="rounded-full bg-slate-100 px-2 py-0.5 text-xs text-slate-600 tabular-nums">
                      {{ detail.qaCount }}
                    </span>
                  </span>
                </template>
              </el-tab-pane>
              <el-tab-pane label="智能摘要" name="ai-summary">
                <template #label>
                  <span class="inline-flex items-center gap-1.5 text-sm font-medium">
                    <span>智能摘要</span>
                    <span
                      v-if="smartSummary?.status === 'GENERATING'"
                      class="h-2 w-2 rounded-full bg-indigo-500 animate-pulse"
                      title="正在生成"
                    />
                    <span
                      v-else-if="smartSummary?.status === 'FAILED'"
                      class="h-2 w-2 rounded-full bg-rose-500"
                      title="生成失败"
                    />
                    <span
                      v-else-if="smartSummary?.hasContent && smartSummary.summaryStale"
                      class="h-2 w-2 rounded-full bg-amber-500"
                      title="逐字稿已更新，摘要待更新"
                    />
                  </span>
                </template>
              </el-tab-pane>
              <el-tab-pane label="场次信息与笔记" name="meta" />
            </el-tabs>

            <el-button
              v-if="activeTab === 'qas'"
              size="small"
              type="primary"
              plain
              :icon="Plus"
              class="mb-2"
              @click="openCreateQa"
            >
              手动新增问答
            </el-button>
          </div>

          <!-- Tab 1: 问答复盘 -->
          <div v-if="activeTab === 'qas'" class="flex min-h-0 flex-1 flex-col overflow-hidden">
            <!-- 单场快速筛选条 -->
            <div class="flex flex-wrap items-center gap-2 border-b border-slate-100 bg-slate-50/60 px-4 py-2.5">
              <el-checkbox v-model="qaFilters.starredOnly" @change="fetchQas">
                仅看标星
              </el-checkbox>

              <el-select
                v-model="qaFilters.masteryStatus"
                size="small"
                placeholder="掌握状态"
                clearable
                class="!w-28"
                @change="fetchQas"
              >
                <el-option label="待复盘" value="TODO" />
                <el-option label="已整理" value="ORGANIZED" />
                <el-option label="已掌握" value="MASTERED" />
              </el-select>

              <el-select
                v-model="qaFilters.category"
                size="small"
                placeholder="环节分类"
                clearable
                class="!w-32"
                @change="fetchQas"
              >
                <el-option v-for="cat in sceneMeta.categories" :key="cat" :label="cat" :value="cat" />
              </el-select>

              <el-button
                v-if="qaFilters.starredOnly || qaFilters.masteryStatus || qaFilters.category"
                size="small"
                link
                @click="resetQaFilters"
              >
                重置筛选
              </el-button>

              <span class="ml-auto text-xs text-slate-400">
                显示 {{ qas.length }} / {{ detail.qaCount }} 题
              </span>
            </div>

            <!-- 问答卡片滚动区 -->
            <div class="flex-1 overflow-y-auto p-4 space-y-3">
              <!-- 待提取问答引导 -->
              <div
                v-if="qas.length === 0 && detail.analysisStatus === 'READY_FOR_EXTRACT'"
                class="rounded-xl border border-indigo-200 bg-indigo-50/50 p-6 text-center space-y-3"
              >
                <div class="text-sm font-semibold text-indigo-900">
                  逐字稿已就绪，请先在左侧全量查看或按需微调
                </div>
                <p class="m-0 text-xs text-indigo-700">
                  确认文稿无误后，点击下方按钮即可基于当前逐字稿提取整场面试的扁平结构化问答列表。
                </p>
                <el-button type="primary" :loading="actionLoading" @click="requestExtractQa(false)">
                  提取结构化问答
                </el-button>
              </div>

              <div
                v-else-if="qas.length === 0"
                class="py-16 text-center text-sm text-slate-400"
              >
                {{
                  detail.analysisStatus === 'EXTRACTING'
                    ? '正在提取整场结构化问答，请稍候...'
                    : '暂无符合条件的问答记录'
                }}
              </div>

              <QaCard
                v-for="qa in qas"
                :key="qa.id"
                :qa="qa"
                :active="activeQaId === qa.id"
                @jump="handleJumpFromQa"
                @toggle-star="handleToggleStar"
                @change-mastery="handleChangeMastery"
                @save-notes="handleSaveQaNotes"
                @edit="openEditQa"
                @delete="handleDeleteQa"
              />
            </div>
          </div>

          <!-- Tab 2: 智能摘要 -->
          <SmartSummaryPane
            v-else-if="activeTab === 'ai-summary'"
            :summary="smartSummary"
            :scene-label="sceneMeta.label"
            :can-generate="canGenerateSummary"
            :generating="summaryActionLoading"
            :saving="savingSummary"
            @generate="requestGenerateSummary"
            @update="handleUpdateSummary"
            @jump-anchor="handleJumpFromSummaryAnchor"
          />

          <!-- Tab 3: 场次信息与笔记 -->
          <div v-else class="flex-1 overflow-y-auto p-5 space-y-6">
            <el-form label-position="top" class="max-w-2xl space-y-2">
              <div class="flex flex-wrap items-center gap-4 rounded-xl border border-slate-200 bg-slate-50/70 px-4 py-2.5 text-xs text-slate-600">
                <div>
                  <span class="text-slate-400">面试场景：</span>
                  <span class="font-medium text-slate-800">{{ sceneMeta.label }}</span>
                </div>
                <div>
                  <span class="text-slate-400">ASR 说话人数：</span>
                  <span class="font-medium text-slate-800">{{ formatSpeakerCount(detail.expectedSpeakerCount) }}</span>
                </div>
                <span class="ml-auto text-[11px] text-slate-400">场景与说话人数建档后不可修改</span>
              </div>

              <div class="grid grid-cols-2 gap-4">
                <el-form-item :label="sceneMeta.companyLabel">
                  <el-input v-model="metaForm.company" />
                </el-form-item>
                <el-form-item :label="sceneMeta.positionLabel">
                  <el-input v-model="metaForm.position" />
                </el-form-item>
              </div>

              <div class="grid grid-cols-3 gap-4">
                <el-form-item :label="sceneMeta.roundLabel">
                  <el-input v-model="metaForm.roundName" />
                </el-form-item>
                <el-form-item :label="sceneMeta.timeLabel">
                  <el-date-picker
                    v-model="metaForm.interviewTime"
                    type="datetime"
                    format="YYYY-MM-DD HH:mm"
                    value-format="YYYY-MM-DDTHH:mm:ss"
                    class="!w-full"
                  />
                </el-form-item>
                <el-form-item :label="sceneMeta.resultLabel">
                  <el-select v-model="metaForm.resultStatus" class="!w-full">
                    <el-option label="等待结果" value="PENDING" />
                    <el-option :label="sceneMeta.passedResultLabel" value="PASSED" />
                    <el-option label="未通过" value="FAILED" />
                  </el-select>
                </el-form-item>
              </div>

              <el-form-item :label="sceneMeta.summaryLabel">
                <el-input
                  v-model="metaForm.summaryNotes"
                  type="textarea"
                  :autosize="{ minRows: 5, maxRows: 12 }"
                  :placeholder="sceneMeta.summaryPlaceholder"
                />
              </el-form-item>

              <div>
                <el-button type="primary" :loading="savingMeta" @click="handleSaveMeta">
                  保存场次信息与总结
                </el-button>
              </div>
            </el-form>

            <!-- 补传录音区（当尚未上传录音时） -->
            <div
              v-if="!detail.hasAudio"
              class="max-w-2xl rounded-xl border border-slate-200 bg-slate-50 p-4 space-y-3"
            >
              <div class="text-sm font-semibold text-slate-800">补传面试录音</div>
              <p class="m-0 text-xs text-slate-500">
                录音将上传至私有阿里云 OSS 并交由百炼 Paraformer-v2 转写、DeepSeek 增量预校对。
              </p>
              <input
                ref="reuploadInputRef"
                type="file"
                class="hidden"
                accept=".mp3,.m4a,.wav,.aac,.flac,.ogg"
                @change="handleUploadAudioInDetail"
              />
              <el-button
                type="primary"
                plain
                :loading="uploadingAudio"
                @click="reuploadInputRef?.click()"
              >
                {{
                  uploadingAudio
                    ? uploadPercent >= 100
                      ? '正在写入 OSS...'
                      : `上传中 ${uploadPercent}%`
                    : '选择录音文件并开始解析'
                }}
              </el-button>

              <!-- 实时上传进度条 -->
              <div
                v-if="uploadingAudio"
                class="rounded-lg border border-indigo-200/80 bg-indigo-50/60 px-3.5 py-2.5 space-y-1.5"
              >
                <div class="flex items-center justify-between gap-2 text-xs">
                  <span class="truncate font-medium text-indigo-900">
                    {{
                      uploadPercent >= 100
                        ? '文件已传输至服务端，正在写入私有 OSS 并启动转码...'
                        : `正在上传：${uploadingFileName}`
                    }}
                  </span>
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
                    {{ (uploadedBytes / 1024 / 1024).toFixed(2) }} /
                    {{ (uploadTotalBytes / 1024 / 1024).toFixed(2) }} MB
                  </span>
                  <span>上传期间请勿离开或刷新当前页面</span>
                </div>
              </div>
            </div>

            <!-- 解析任务日志信息 -->
            <div class="max-w-2xl rounded-xl border border-slate-200 bg-slate-50/70 p-4 text-xs text-slate-600 space-y-1.5">
              <div class="font-semibold text-slate-800">解析与版本信息</div>
              <div>当前状态：{{ ANALYSIS_STATUS_META[detail.analysisStatus].label }}（{{ detail.analysisStatus }}）</div>
              <div>逐字稿版本：v{{ transcriptVersion }} ｜ 当前问答基于版本：{{ qaSourceVersion ?? '尚未提取' }}</div>
              <div v-if="latestJob">
                最近任务：#{{ latestJob.id }} · {{ latestJob.jobType }} · {{ latestJob.status }}
                <span v-if="latestJob.errorMessage" class="text-rose-600">（{{ latestJob.errorMessage }}）</span>
              </div>
            </div>

            <!-- 危险操作区 -->
            <div class="max-w-2xl rounded-xl border border-rose-200 bg-rose-50/50 p-4 flex items-center justify-between gap-4">
              <div>
                <div class="text-sm font-semibold text-rose-800">彻底删除本场面试</div>
                <div class="text-xs text-rose-700/80">
                  阻断在途任务回写，并永久清理逐字稿、问答笔记及私有 OSS 录音文件。
                </div>
              </div>
              <el-button type="danger" plain @click="handleDeleteInterview">彻底删除</el-button>
            </div>
          </div>
        </section>
      </div>
    </main>

    <!-- 手动新增 / 编辑问答弹窗 -->
    <QaFormDialog
      v-model:visible="qaDialogVisible"
      :editing-qa="editingQa"
      :interview-type="detail?.interviewType"
      :saving="savingQa"
      @create="handleCreateQa"
      @update="handleUpdateQa"
    />

    <!-- 二次重提人工资产保护强确认弹窗 -->
    <el-dialog
      v-model="overwriteDialogVisible"
      title="确认覆盖现有问答列表？"
      width="480px"
    >
      <div class="space-y-3 text-sm leading-relaxed text-slate-700">
        <p class="m-0">
          检测到你已对当前场次的问答列表进行过<strong>人工编辑、笔记、标星或状态标记</strong>。
        </p>
        <p class="m-0 text-xs text-slate-500">
          重新提取期间旧问答仍保持可读；但新结果校验通过后将整体替换当前问答列表（若模型超时或失败，旧笔记会完好保留）。建议先导出 Markdown 备份再继续。
        </p>
      </div>
      <template #footer>
        <div class="flex items-center justify-between">
          <el-button plain :icon="Download" @click="handleExportMarkdown">
            先导出 Markdown 备份
          </el-button>
          <div class="flex gap-2">
            <el-button @click="overwriteDialogVisible = false">取消</el-button>
            <el-button
              type="warning"
              :loading="actionLoading"
              @click="confirmOverwriteExtract"
            >
              确认覆盖并重新提取
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>

    <!-- 智能摘要人工修改覆盖确认弹窗 -->
    <el-dialog
      v-model="summaryOverwriteDialogVisible"
      title="确认覆盖已人工修改的智能摘要？"
      width="480px"
    >
      <div class="space-y-3 text-sm leading-relaxed text-slate-700">
        <p class="m-0">
          检测到你已对当前智能摘要进行过<strong>人工编辑或条目删除</strong>。
        </p>
        <p class="m-0 text-xs text-slate-500">
          重新生成期间旧摘要将保持只读可见；仅在新结果校验通过后原子替换（若生成失败或逐字稿再次变更，原有摘要会完好保留）。建议先导出 Markdown 备份再继续。
        </p>
      </div>
      <template #footer>
        <div class="flex items-center justify-between">
          <el-button plain :icon="Download" @click="handleExportMarkdown">
            先导出 Markdown 备份
          </el-button>
          <div class="flex gap-2">
            <el-button @click="summaryOverwriteDialogVisible = false">取消</el-button>
            <el-button
              type="warning"
              :loading="summaryActionLoading"
              @click="confirmOverwriteSummary"
            >
              确认覆盖并重新生成
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Download, Plus } from '@element-plus/icons-vue'
import { ApiError } from '@/api/http'
import { interviewApi, isDemoMode } from '@/api/interviews'
import AudioPlayerBar from '@/components/AudioPlayerBar.vue'
import QaCard from '@/components/QaCard.vue'
import QaFormDialog from '@/components/QaFormDialog.vue'
import SmartSummaryPane from '@/components/SmartSummaryPane.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import TranscriptPane from '@/components/TranscriptPane.vue'
import {
  ERROR_CODES,
  type CreateQaPayload,
  type InterviewDetail,
  type LatestJobInfo,
  type MasteryStatus,
  type QaCategory,
  type QaItem,
  type ResultStatus,
  type SmartSummaryView,
  type TranscriptSegment,
  type UpdateQaPayload,
  type UpdateSummaryPayload,
  type UpdateTranscriptPayload,
} from '@/types/interview'
import {
  ANALYSIS_STATUS_META,
  formatSpeakerCount,
  getSceneMeta,
  isFailedStatus,
  isRunningStatus,
  validateAudioFile,
} from '@/utils/format'

const props = defineProps<{
  id: number
}>()

const router = useRouter()
const demoActive = ref(isDemoMode())

const playerRef = ref<InstanceType<typeof AudioPlayerBar> | null>(null)
const transcriptPaneRef = ref<InstanceType<typeof TranscriptPane> | null>(null)
const reuploadInputRef = ref<HTMLInputElement | null>(null)

const loading = ref(true)
const detail = ref<InterviewDetail | null>(null)
const latestJob = ref<LatestJobInfo | null>(null)

const segments = ref<TranscriptSegment[]>([])
const speakerMapping = ref<Record<string, string>>({})
const transcriptVersion = ref(0)
const qaSourceVersion = ref<number | null>(null)
const transcriptStale = ref(false)

const qas = ref<QaItem[]>([])
const smartSummary = ref<SmartSummaryView | null>(null)
const activeTab = ref<'qas' | 'ai-summary' | 'meta'>('qas')
const currentAudioMs = ref(0)
const activeQaId = ref<number | null>(null)
const highlightRange = ref<{ startSeqId: number; endSeqId: number } | null>(null)

const actionLoading = ref(false)
const summaryActionLoading = ref(false)
const savingSummary = ref(false)
const savingTranscript = ref(false)
const savingMeta = ref(false)
const savingQa = ref(false)
const uploadingAudio = ref(false)
const uploadPercent = ref(0)
const uploadedBytes = ref(0)
const uploadTotalBytes = ref(0)
const uploadingFileName = ref('')

const qaDialogVisible = ref(false)
const editingQa = ref<QaItem | null>(null)
const overwriteDialogVisible = ref(false)
const summaryOverwriteDialogVisible = ref(false)
const pendingSummaryForceRegenerate = ref(false)

const qaFilters = reactive({
  starredOnly: false,
  masteryStatus: '' as MasteryStatus | '',
  category: '' as QaCategory | '',
})

const metaForm = reactive({
  company: '',
  position: '',
  roundName: '',
  interviewTime: '',
  resultStatus: 'PENDING' as ResultStatus,
  summaryNotes: '',
})

const sceneMeta = computed(() => getSceneMeta(detail.value?.interviewType))

const canExtractQa = computed(() => {
  if (!detail.value) return false
  const s = detail.value.analysisStatus
  return s === 'READY_FOR_EXTRACT' || s === 'COMPLETED' || s === 'EXTRACTING'
})

const canGenerateSummary = computed(() => {
  if (!detail.value) return false
  const s = detail.value.analysisStatus
  return (
    transcriptVersion.value >= 1 &&
    (s === 'READY_FOR_EXTRACT' ||
      s === 'EXTRACTING' ||
      s === 'EXTRACT_FAILED' ||
      s === 'COMPLETED')
  )
})

let pollTimer: ReturnType<typeof setInterval> | null = null

function syncMetaForm(d: InterviewDetail) {
  metaForm.company = d.company
  metaForm.position = d.position
  metaForm.roundName = d.roundName
  metaForm.interviewTime = d.interviewTime
  metaForm.resultStatus = d.resultStatus
  metaForm.summaryNotes = d.summaryNotes || ''
}

async function fetchTranscript() {
  const res = await interviewApi.getTranscript(props.id)
  segments.value = res.segments
  speakerMapping.value = res.speakerMapping || {}
  transcriptVersion.value = res.transcriptVersion
  qaSourceVersion.value = res.qaSourceVersion
  transcriptStale.value = res.transcriptStale
}

async function fetchQas() {
  const res = await interviewApi.listQas(props.id, {
    category: qaFilters.category || undefined,
    starredOnly: qaFilters.starredOnly || undefined,
    masteryStatus: qaFilters.masteryStatus || undefined,
  })
  qas.value = res.items
  if (detail.value) {
    detail.value.qaCount = res.qaCount
    detail.value.qaManuallyModified = res.qaManuallyModified
  }
}

async function fetchSummary() {
  try {
    smartSummary.value = await interviewApi.getSummary(props.id)
  } catch {
    // 忽略摘要加载偶发错误，避免阻塞主详情页渲染
  }
}

async function fetchAll() {
  loading.value = true
  try {
    const [d, statusRes] = await Promise.all([
      interviewApi.getInterview(props.id),
      interviewApi.getAnalysisStatus(props.id),
    ])
    detail.value = d
    latestJob.value = statusRes.latestJob
    syncMetaForm(d)

    await Promise.all([fetchTranscript(), fetchQas(), fetchSummary()])
    syncPolling()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '加载面试详情失败')
  } finally {
    loading.value = false
  }
}

function syncPolling() {
  const mainRunning = detail.value ? isRunningStatus(detail.value.analysisStatus) : false
  const summaryRunning = smartSummary.value?.status === 'GENERATING'
  const running = mainRunning || summaryRunning
  if (running && !pollTimer) {
    pollTimer = setInterval(async () => {
      if (!detail.value) return
      try {
        const prevStatus = detail.value.analysisStatus
        const prevSummaryStatus = smartSummary.value?.status
        const [statusRes, summaryRes] = await Promise.all([
          interviewApi.getAnalysisStatus(props.id),
          interviewApi.getSummary(props.id),
        ])
        detail.value.analysisStatus = statusRes.analysisStatus
        detail.value.lastErrorMessage = statusRes.lastErrorMessage
        detail.value.qaCount = statusRes.qaCount
        detail.value.transcriptVersion = statusRes.transcriptVersion
        detail.value.qaSourceVersion = statusRes.qaSourceVersion
        detail.value.transcriptStale = statusRes.transcriptStale
        transcriptVersion.value = statusRes.transcriptVersion
        qaSourceVersion.value = statusRes.qaSourceVersion
        transcriptStale.value = statusRes.transcriptStale
        latestJob.value = statusRes.latestJob
        smartSummary.value = summaryRes

        if (prevStatus !== statusRes.analysisStatus && !isRunningStatus(statusRes.analysisStatus)) {
          await Promise.all([fetchTranscript(), fetchQas()])
          if (statusRes.analysisStatus === 'READY_FOR_EXTRACT') {
            ElMessage.success('转写与 AI 预校对完成，请在左侧查看或微调文稿后提取问答')
          } else if (statusRes.analysisStatus === 'COMPLETED') {
            ElMessage.success('结构化问答提取完成')
          }
        }
        if (prevSummaryStatus === 'GENERATING' && summaryRes.status !== 'GENERATING') {
          if (summaryRes.status === 'READY') {
            ElMessage.success('智能摘要已就绪')
          } else if (summaryRes.status === 'FAILED') {
            ElMessage.error(summaryRes.lastErrorMessage || '智能摘要生成失败')
          }
        }
        syncPolling()
      } catch {
        // 忽略偶发轮询网络抖动
      }
    }, 2000)
  } else if (!running && pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function handleBeforeUnload(e: BeforeUnloadEvent) {
  if (!uploadingAudio.value) return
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

function goBack() {
  if (uploadingAudio.value) {
    ElMessage.warning('录音正在上传中，请等待上传完成后再离开当前页面')
    return
  }
  router.push({ name: 'interview-list' })
}

onBeforeRouteLeave(() => {
  if (uploadingAudio.value) {
    ElMessage.warning('录音正在上传中，请等待上传完成后再离开当前页面')
    return false
  }
  return true
})

function handleSeekFromTranscript(ms: number) {
  playerRef.value?.seekToMs(ms, true)
}

function handleJumpFromQa(qa: QaItem) {
  activeQaId.value = qa.id
  if (qa.startMs !== null) {
    playerRef.value?.seekToMs(qa.startMs, true)
  }
  if (qa.startSeqId !== null) {
    highlightRange.value = {
      startSeqId: qa.startSeqId,
      endSeqId: qa.endSeqId ?? qa.startSeqId,
    }
    transcriptPaneRef.value?.scrollToSeq(qa.startSeqId)
  }
}

function handleJumpFromSummaryAnchor(anchor: {
  startMs: number | null
  startSeqId: number
  endSeqId: number
}) {
  if (anchor.startMs !== null) {
    playerRef.value?.seekToMs(anchor.startMs, true)
  }
  highlightRange.value = {
    startSeqId: anchor.startSeqId,
    endSeqId: anchor.endSeqId,
  }
  transcriptPaneRef.value?.scrollToSeq(anchor.startSeqId)
}

async function requestGenerateSummary(
  options: { forceRegenerate: boolean; isRetry?: boolean },
  confirmedOverwrite = false
) {
  if (!detail.value) return
  const { forceRegenerate, isRetry = false } = options

  // 1. 重确认：已人工修改过摘要时，直接走强确认弹窗（提供 Markdown 备份与版本号校验），避免重复弹窗
  if (smartSummary.value?.manuallyModified && !confirmedOverwrite) {
    pendingSummaryForceRegenerate.value = forceRegenerate
    summaryOverwriteDialogVisible.value = true
    return
  }

  // 2. 轻确认：已有摘要、未人工修改且非失败重试时，弹出精简确认防止误触消耗 Token
  if (
    !confirmedOverwrite &&
    !isRetry &&
    forceRegenerate &&
    smartSummary.value?.hasContent &&
    !smartSummary.value.manuallyModified
  ) {
    try {
      await ElMessageBox.confirm(
        '将重新调用大模型替换当前摘要（生成期间旧摘要保持只读，失败不会丢失），确认继续吗？',
        '重新生成智能摘要',
        {
          type: 'info',
          confirmButtonText: '确认重新生成',
          cancelButtonText: '取消',
        }
      )
    } catch {
      return
    }
  }

  summaryActionLoading.value = true
  try {
    const res = await interviewApi.generateSummary(props.id, {
      forceRegenerate,
      confirmedOverwrite,
      expectedSummaryVersion: confirmedOverwrite ? (smartSummary.value?.summaryVersion ?? null) : null,
    })
    summaryOverwriteDialogVisible.value = false
    if (res.reused && res.summary) {
      smartSummary.value = res.summary
      ElMessage.success('已复用当前逐字稿版本的智能摘要')
      return
    }
    await fetchSummary()
    ElMessage.success(
      res.alreadyRunning
        ? '智能摘要正在生成中，请稍候'
        : '已启动智能摘要生成，旧摘要在完成前保持只读可见'
    )
    syncPolling()
  } catch (err) {
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED) {
      pendingSummaryForceRegenerate.value = forceRegenerate
      await fetchSummary()
      summaryOverwriteDialogVisible.value = true
      return
    }
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFLICT_STATE) {
      summaryOverwriteDialogVisible.value = false
      await fetchSummary()
    }
    ElMessage.error(err instanceof Error ? err.message : '触发智能摘要生成失败')
  } finally {
    summaryActionLoading.value = false
  }
}

function confirmOverwriteSummary() {
  requestGenerateSummary({ forceRegenerate: pendingSummaryForceRegenerate.value, isRetry: true }, true)
}

async function handleUpdateSummary(payload: UpdateSummaryPayload) {
  savingSummary.value = true
  try {
    smartSummary.value = await interviewApi.updateSummary(props.id, payload)
    ElMessage.success('智能摘要已更新')
  } catch (err) {
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFLICT_STATE) {
      await fetchSummary()
    }
    ElMessage.error(err instanceof Error ? err.message : '更新智能摘要失败')
  } finally {
    savingSummary.value = false
  }
}

async function handleSaveTranscript(payload: UpdateTranscriptPayload) {
  savingTranscript.value = true
  try {
    const res = await interviewApi.updateTranscript(props.id, payload)
    transcriptVersion.value = res.transcriptVersion
    qaSourceVersion.value = res.qaSourceVersion
    transcriptStale.value = res.transcriptStale
    if (detail.value) {
      detail.value.transcriptVersion = res.transcriptVersion
      detail.value.qaSourceVersion = res.qaSourceVersion
      detail.value.transcriptStale = res.transcriptStale
    }
    await Promise.all([fetchTranscript(), fetchSummary()])
    ElMessage.success('逐字稿校对已保存')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存逐字稿失败')
  } finally {
    savingTranscript.value = false
  }
}

async function requestExtractQa(confirmedOverwrite: boolean) {
  if (!detail.value) return
  if (detail.value.qaManuallyModified && !confirmedOverwrite) {
    overwriteDialogVisible.value = true
    return
  }

  actionLoading.value = true
  try {
    const res = await interviewApi.extractQa(props.id, confirmedOverwrite)
    detail.value.analysisStatus = res.analysisStatus
    overwriteDialogVisible.value = false
    ElMessage.success('已启动结构化问答提取，旧列表在完成前仍保持可读')
    syncPolling()
  } catch (err) {
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED) {
      detail.value.qaManuallyModified = true
      overwriteDialogVisible.value = true
      return
    }
    ElMessage.error(err instanceof Error ? err.message : '触发问答提取失败')
  } finally {
    actionLoading.value = false
  }
}

function confirmOverwriteExtract() {
  requestExtractQa(true)
}

async function handleRetry() {
  if (!detail.value) return
  actionLoading.value = true
  try {
    const res = await interviewApi.retryJob(props.id)
    detail.value.analysisStatus = res.analysisStatus
    detail.value.lastErrorMessage = null
    ElMessage.success('已从失败阶段发起断点重试')
    syncPolling()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '重试失败')
  } finally {
    actionLoading.value = false
  }
}

async function handleSkipProofread() {
  if (!detail.value) return
  actionLoading.value = true
  try {
    const res = await interviewApi.skipProofread(props.id)
    detail.value.analysisStatus = res.analysisStatus
    detail.value.lastErrorMessage = null
    await fetchTranscript()
    ElMessage.success('已跳过 AI 校对，可直接查看并校对原始逐字稿')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '操作失败')
  } finally {
    actionLoading.value = false
  }
}

async function handleExportMarkdown() {
  if (!detail.value) return
  try {
    const filename = `${detail.value.company}-${detail.value.roundName}-${sceneMeta.value.exportSuffix}.md`
    await interviewApi.exportMarkdown(props.id, filename)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '导出失败')
  }
}

function resetQaFilters() {
  qaFilters.starredOnly = false
  qaFilters.masteryStatus = ''
  qaFilters.category = ''
  fetchQas()
}

function openCreateQa() {
  editingQa.value = null
  qaDialogVisible.value = true
}

function openEditQa(qa: QaItem) {
  editingQa.value = qa
  qaDialogVisible.value = true
}

async function handleCreateQa(payload: CreateQaPayload) {
  savingQa.value = true
  try {
    await interviewApi.createQa(props.id, payload)
    qaDialogVisible.value = false
    await fetchQas()
    ElMessage.success('已新增问答记录')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '新增失败')
  } finally {
    savingQa.value = false
  }
}

async function handleUpdateQa(qaId: number, payload: UpdateQaPayload) {
  savingQa.value = true
  try {
    await interviewApi.updateQa(props.id, qaId, payload)
    qaDialogVisible.value = false
    await fetchQas()
    ElMessage.success('问答已更新')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '更新失败')
  } finally {
    savingQa.value = false
  }
}

async function handleToggleStar(qa: QaItem) {
  try {
    await interviewApi.updateQa(props.id, qa.id, { isStarred: !qa.isStarred })
    await fetchQas()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '更新标星失败')
  }
}

async function handleChangeMastery(qa: QaItem, status: MasteryStatus) {
  try {
    await interviewApi.updateQa(props.id, qa.id, { masteryStatus: status })
    await fetchQas()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '更新掌握状态失败')
  }
}

async function handleSaveQaNotes(
  qa: QaItem,
  payload: { userNotes: string; userReference: string }
) {
  try {
    await interviewApi.updateQa(props.id, qa.id, payload)
    await fetchQas()
    ElMessage.success('笔记已保存')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存笔记失败')
  }
}

async function handleDeleteQa(qa: QaItem) {
  try {
    await ElMessageBox.confirm(`确认删除问答「${qa.question}」吗？`, '删除问答', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
    await interviewApi.deleteQa(props.id, qa.id)
    await fetchQas()
    ElMessage.success('已删除问答')
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(err instanceof Error ? err.message : '删除失败')
    }
  }
}

async function handleSaveMeta() {
  savingMeta.value = true
  try {
    const updated = await interviewApi.updateInterview(props.id, {
      company: metaForm.company.trim(),
      position: metaForm.position.trim(),
      roundName: metaForm.roundName.trim(),
      interviewTime: metaForm.interviewTime,
      resultStatus: metaForm.resultStatus,
      summaryNotes: metaForm.summaryNotes,
    })
    detail.value = updated
    syncMetaForm(updated)
    ElMessage.success('场次信息与总结已保存')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存失败')
  } finally {
    savingMeta.value = false
  }
}

async function handleUploadAudioInDetail(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !detail.value) return
  const errMsg = validateAudioFile(file)
  if (errMsg) {
    ElMessage.error(errMsg)
    return
  }
  uploadingAudio.value = true
  uploadingFileName.value = file.name
  uploadPercent.value = 0
  uploadedBytes.value = 0
  uploadTotalBytes.value = file.size
  setUnloadGuard(true)
  try {
    const res = await interviewApi.uploadAudio(props.id, file, (progress) => {
      uploadPercent.value = progress.percent
      uploadedBytes.value = progress.loaded
      uploadTotalBytes.value = progress.total
    })
    detail.value.hasAudio = true
    detail.value.analysisStatus = res.analysisStatus
    ElMessage.success('录音已上传并开始异步转码与转写')
    syncPolling()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '上传失败')
  } finally {
    uploadingAudio.value = false
    uploadingFileName.value = ''
    uploadPercent.value = 0
    uploadedBytes.value = 0
    uploadTotalBytes.value = 0
    setUnloadGuard(false)
  }
}

async function handleDeleteInterview() {
  if (!detail.value) return
  try {
    await ElMessageBox.confirm(
      `确认彻底删除「${detail.value.company} · ${detail.value.roundName}」吗？逐字稿、问答笔记与私有 OSS 录音文件都将被永久清除。`,
      '彻底删除面试档案',
      {
        type: 'warning',
        confirmButtonText: '确认彻底删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      }
    )
    await interviewApi.deleteInterview(props.id)
    ElMessage.success('已彻底删除该面试档案')
    goBack()
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(err instanceof Error ? err.message : '删除失败')
    }
  }
}

watch(
  () => props.id,
  () => {
    if (pollTimer) {
      clearInterval(pollTimer)
      pollTimer = null
    }
    highlightRange.value = null
    activeQaId.value = null
    fetchAll()
  }
)

onMounted(() => {
  fetchAll()
})

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer)
  setUnloadGuard(false)
})
</script>

<style scoped>
.detail-tabs :deep(.el-tabs__header) {
  margin-bottom: 0;
}
.detail-tabs :deep(.el-tabs__nav-wrap::after) {
  display: none;
}
</style>

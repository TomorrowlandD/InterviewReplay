<template>
  <div class="min-h-screen bg-slate-50">
    <!-- 顶部导航栏 -->
    <header class="sticky top-0 z-20 border-b border-slate-200/80 bg-white/90 backdrop-blur">
      <div class="mx-auto flex max-w-6xl items-center justify-between px-6 py-4">
        <div class="flex items-center gap-3">
          <div class="flex h-9 w-9 items-center justify-center rounded-xl bg-indigo-600 text-white shadow-sm">
            <el-icon :size="18"><Headset /></el-icon>
          </div>
          <div>
            <h1 class="m-0 text-lg font-semibold tracking-tight text-slate-900">InterviewReplay</h1>
            <p class="m-0 text-xs text-slate-500">面试录音结构化复盘与知识沉淀（技术求职 · 推免面试）</p>
          </div>
        </div>

        <div class="flex items-center gap-3">
          <el-tooltip
            v-if="staticDemoBuild"
            content="当前为静态在线 Demo（内置脱敏面试样例与模拟音频），所有修改仅保留在本次浏览器会话中"
            placement="bottom"
          >
            <el-tag type="warning" effect="light" round>
              在线 Demo 模式
            </el-tag>
          </el-tooltip>

          <el-tooltip
            v-else
            content="开启后使用内置模拟数据（含可播放测试音频），无需启动后端即可体验全部交互"
            placement="bottom"
          >
            <el-button
              size="small"
              :type="demoActive ? 'warning' : 'default'"
              plain
              @click="toggleDemoMode"
            >
              {{ demoActive ? 'Demo 模拟模式（点击切换真实后端）' : '切换 Demo 模拟数据' }}
            </el-button>
          </el-tooltip>

          <el-button type="primary" :icon="Plus" @click="createVisible = true">
            新建面试
          </el-button>
        </div>
      </div>
    </header>

    <!-- 主内容区 -->
    <main class="mx-auto max-w-6xl px-6 py-6">
      <!-- 搜索与筛选条 -->
      <section class="mb-5 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-200/80 bg-white p-4 shadow-sm">
        <div class="flex flex-1 flex-wrap items-center gap-3">
          <el-input
            v-model="filters.keyword"
            placeholder="搜索公司/院校、岗位/方向或轮次..."
            clearable
            class="!w-72"
            :prefix-icon="Search"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />

          <el-select
            v-model="filters.interviewType"
            placeholder="面试场景"
            clearable
            class="!w-32"
            @change="handleSearch"
          >
            <el-option label="技术求职" value="TECH_JOB" />
            <el-option label="推免面试" value="GRAD_RECOMMENDATION" />
          </el-select>

          <el-select
            v-model="filters.resultStatus"
            placeholder="面试结果"
            clearable
            class="!w-36"
            @change="handleSearch"
          >
            <el-option label="等待结果" value="PENDING" />
            <el-option label="通过" value="PASSED" />
            <el-option label="未通过" value="FAILED" />
          </el-select>

          <el-select
            v-model="filters.analysisStatus"
            placeholder="解析状态"
            clearable
            class="!w-40"
            @change="handleSearch"
          >
            <el-option
              v-for="(meta, key) in ANALYSIS_STATUS_META"
              :key="key"
              :label="meta.label"
              :value="key"
            />
          </el-select>

          <el-button @click="handleSearch">查询</el-button>
        </div>

        <div class="text-xs text-slate-500">
          共 <span class="font-semibold text-slate-800">{{ total }}</span> 场面试
        </div>
      </section>

      <!-- 后端未启动时的友好引导 -->
      <el-alert
        v-if="loadError"
        type="warning"
        show-icon
        :closable="false"
        class="!mb-4"
      >
        <template #title>
          <span>{{ loadError }}</span>
          <el-button
            v-if="!demoActive"
            link
            type="primary"
            class="ml-3"
            @click="toggleDemoMode"
          >
            立即切入 Demo 模式预览界面
          </el-button>
        </template>
      </el-alert>

      <!-- 列表骨架 / 空态 / 卡片网格 -->
      <div v-if="loading" class="space-y-3">
        <el-skeleton v-for="i in 3" :key="i" :rows="2" animated class="rounded-xl bg-white p-5" />
      </div>

      <div
        v-else-if="items.length === 0"
        class="rounded-2xl border border-dashed border-slate-300 bg-white py-16 text-center"
      >
        <el-empty description="还没有面试档案，点击右上角「新建面试」上传第一场录音吧">
          <el-button type="primary" :icon="Plus" @click="createVisible = true">新建面试</el-button>
        </el-empty>
      </div>

      <div v-else class="space-y-3">
        <article
          v-for="item in items"
          :key="item.id"
          class="group cursor-pointer rounded-xl border border-slate-200/80 bg-white p-5 shadow-sm transition hover:border-indigo-300 hover:shadow-md"
          @click="goDetail(item.id)"
        >
          <div class="flex flex-wrap items-start justify-between gap-4">
            <div class="min-w-0 flex-1 space-y-2">
              <div class="flex flex-wrap items-center gap-2.5">
                <span
                  class="rounded border px-1.5 py-0.5 text-[11px] font-medium"
                  :class="getSceneMeta(item.interviewType).badgeClass"
                >
                  {{ getSceneMeta(item.interviewType).shortLabel }}
                </span>
                <h2 class="m-0 text-base font-semibold text-slate-900 group-hover:text-indigo-600 transition">
                  {{ item.company }}
                </h2>
                <span class="text-sm text-slate-600">{{ item.position }}</span>
                <span class="rounded-md bg-slate-100 px-2 py-0.5 text-xs font-medium text-slate-600">
                  {{ item.roundName }}
                </span>
                <el-tag
                  :type="RESULT_STATUS_META[item.resultStatus].tagType"
                  size="small"
                  effect="plain"
                >
                  {{ RESULT_STATUS_META[item.resultStatus].label }}
                </el-tag>
                <StatusBadge :status="item.analysisStatus" />
              </div>

              <div class="flex flex-wrap items-center gap-5 text-xs text-slate-500 tabular-nums">
                <span class="inline-flex items-center gap-1">
                  <el-icon><Calendar /></el-icon>
                  {{ formatDateTime(item.interviewTime) }}
                </span>
                <span class="inline-flex items-center gap-1">
                  <el-icon><Timer /></el-icon>
                  {{ formatDurationLabel(item.audioDurationMs) }}
                </span>
                <span class="inline-flex items-center gap-1">
                  <el-icon><ChatDotSquare /></el-icon>
                  {{ item.qaCount }} 道结构化问答
                </span>
              </div>

              <!-- 失败原因提示 -->
              <div
                v-if="isFailedStatus(item.analysisStatus) && item.lastErrorMessage"
                class="mt-2 rounded-lg bg-rose-50 px-3 py-2 text-xs text-rose-700"
              >
                失败原因：{{ item.lastErrorMessage }}
              </div>
            </div>

            <!-- 右侧操作按钮 -->
            <div class="flex items-center gap-2" @click.stop>
              <el-button
                v-if="isFailedStatus(item.analysisStatus)"
                size="small"
                type="warning"
                plain
                :loading="retryingId === item.id"
                @click="handleRetry(item)"
              >
                断点重试
              </el-button>
              <el-button
                size="small"
                type="primary"
                plain
                @click="goDetail(item.id)"
              >
                进入复盘
              </el-button>
              <el-button
                size="small"
                type="danger"
                link
                @click="handleDelete(item)"
              >
                删除
              </el-button>
            </div>
          </div>
        </article>
      </div>

      <!-- 分页 -->
      <div v-if="total > pageSize" class="mt-6 flex justify-end">
        <el-pagination
          v-model:current-page="currentPage"
          :page-size="pageSize"
          :total="total"
          layout="prev, pager, next"
          background
          @current-change="fetchList"
        />
      </div>
    </main>

    <CreateInterviewDialog
      v-model:visible="createVisible"
      @created="handleCreated"
    />
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Calendar, ChatDotSquare, Headset, Plus, Search, Timer } from '@element-plus/icons-vue'
import { interviewApi, isDemoMode, isStaticDemoBuild, setDemoMode } from '@/api/interviews'
import StatusBadge from '@/components/StatusBadge.vue'
import CreateInterviewDialog from '@/components/CreateInterviewDialog.vue'
import type { AnalysisStatus, InterviewSummary, InterviewType, ResultStatus } from '@/types/interview'
import {
  ANALYSIS_STATUS_META,
  formatDateTime,
  formatDurationLabel,
  getSceneMeta,
  isFailedStatus,
  isRunningStatus,
  RESULT_STATUS_META,
} from '@/utils/format'

const router = useRouter()

const staticDemoBuild = isStaticDemoBuild()
const demoActive = ref(isDemoMode())
const loading = ref(false)
const loadError = ref<string | null>(null)
const items = ref<InterviewSummary[]>([])
const total = ref(0)
const currentPage = ref(1)
const pageSize = 20
const createVisible = ref(false)
const retryingId = ref<number | null>(null)

const filters = reactive({
  keyword: '',
  interviewType: '' as InterviewType | '',
  resultStatus: '' as ResultStatus | '',
  analysisStatus: '' as AnalysisStatus | '',
})

let pollTimer: ReturnType<typeof setInterval> | null = null

async function fetchList(silent = false) {
  if (!silent) loading.value = true
  loadError.value = null
  try {
    const res = await interviewApi.listInterviews({
      keyword: filters.keyword.trim() || undefined,
      interviewType: filters.interviewType || undefined,
      resultStatus: filters.resultStatus || undefined,
      analysisStatus: filters.analysisStatus || undefined,
      page: currentPage.value,
      size: pageSize,
    })
    items.value = res.items
    total.value = res.total
    syncPolling()
  } catch (err) {
    loadError.value =
      err instanceof Error
        ? `无法连接后端服务（${err.message}）。请确认后端已运行在 127.0.0.1:8080，或切换 Demo 模式体验。`
        : '加载面试列表失败'
  } finally {
    if (!silent) loading.value = false
  }
}

function syncPolling() {
  const hasRunning = items.value.some((i) => isRunningStatus(i.analysisStatus))
  if (hasRunning && !pollTimer) {
    pollTimer = setInterval(() => fetchList(true), 2500)
  } else if (!hasRunning && pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function handleSearch() {
  currentPage.value = 1
  fetchList()
}

function toggleDemoMode() {
  if (staticDemoBuild) return
  demoActive.value = !demoActive.value
  setDemoMode(demoActive.value)
  ElMessage.info(demoActive.value ? '已切换到 Demo 模拟数据模式' : '已切换到真实后端模式')
  currentPage.value = 1
  fetchList()
}

function goDetail(id: number) {
  router.push({ name: 'interview-detail', params: { id } })
}

function handleCreated(interviewId: number) {
  goDetail(interviewId)
}

async function handleRetry(item: InterviewSummary) {
  retryingId.value = item.id
  try {
    await interviewApi.retryJob(item.id)
    ElMessage.success('已发起断点重试')
    await fetchList(true)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '重试失败')
  } finally {
    retryingId.value = null
  }
}

async function handleDelete(item: InterviewSummary) {
  try {
    await ElMessageBox.confirm(
      `确认删除「${item.company} · ${item.roundName}」吗？删除后将阻断在途解析任务，并彻底清理逐字稿、问答笔记与私有 OSS 录音文件，且不可恢复。`,
      '彻底删除面试档案',
      {
        type: 'warning',
        confirmButtonText: '确认彻底删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      }
    )
    await interviewApi.deleteInterview(item.id)
    ElMessage.success('已删除面试档案')
    await fetchList()
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(err instanceof Error ? err.message : '删除失败')
    }
  }
}

onMounted(() => {
  fetchList()
})

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer)
})
</script>

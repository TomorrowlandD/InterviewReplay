<template>
  <el-tag :type="meta.tagType" effect="light" round size="small" class="!border-0 font-medium">
    <span class="inline-flex items-center gap-1.5">
      <span
        v-if="meta.pulse"
        class="inline-block h-1.5 w-1.5 rounded-full bg-indigo-600 animate-pulse"
      />
      <span>{{ meta.label }}</span>
    </span>
  </el-tag>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { AnalysisStatus } from '@/types/interview'
import { ANALYSIS_STATUS_META } from '@/utils/format'

const props = defineProps<{
  status: AnalysisStatus
}>()

const meta = computed(
  () => ANALYSIS_STATUS_META[props.status] || { label: props.status, tagType: 'info' as const }
)
</script>

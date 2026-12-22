<script setup lang="ts">
defineProps<{
  source?: string
  captureTime?: string | null
  stale?: string | null
  modelVersion?: string | null
}>()

function sourceLabel(value?: string) {
  if (value === 'LIVE') return '实时 LIVE'
  if (value === 'SIMULATED') return '模拟 SIMULATED'
  if (value === 'REPLAY') return '回放 REPLAY'
  return value || '来源未知'
}

function staleLabel(value?: string | null) {
  if (value === 'FRESH') return '新鲜'
  if (value === 'EXPIRED') return '已过期'
  if (value === 'UNKNOWN') return '未知'
  return value || ''
}
</script>

<template>
  <div class="source-badge">
    <el-tag v-if="source" size="small" type="info">{{ sourceLabel(source) }}</el-tag>
    <el-tag v-if="stale" size="small" :type="stale === 'FRESH' ? 'success' : 'warning'">
      {{ staleLabel(stale) }}
    </el-tag>
    <span v-if="captureTime" class="source-meta">采集：{{ captureTime }}</span>
    <span v-if="modelVersion" class="source-meta">模型：{{ modelVersion }}</span>
  </div>
</template>

<style scoped>
.source-badge {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.source-meta {
  color: var(--c-muted);
  font-size: 13px;
}
</style>

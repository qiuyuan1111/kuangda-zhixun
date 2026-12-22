<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import AsyncPanel from '@/components/AsyncPanel.vue'
import SourceBadge from '@/components/SourceBadge.vue'
import { ApiError } from '@/api/client'
import { fetchReplay, type ReplayData } from '../api'
import {
  DISPLAY_STATE_ORDER,
  campusDateTime,
  displayStateMeta,
  formatDateTime,
  normalizeReplayAt,
} from '../rules'
import SeatMapSvg from './SeatMapSvg.vue'

const route = useRoute()

const roomId = ref(typeof route.query.roomId === 'string' ? route.query.roomId : 'B2-B204')
const at = ref(
  typeof route.query.at === 'string' && normalizeReplayAt(route.query.at)
    ? route.query.at
    : campusDateTime(),
)
const loading = ref(false)
const errorMessage = ref('')
const replay = ref<ReplayData | null>(null)

let abort: AbortController | null = null

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '查询失败'
}

function abortRequest() {
  if (abort) {
    abort.abort()
    abort = null
  }
}

async function queryReplay() {
  if (loading.value) return
  const targetRoom = roomId.value.trim()
  if (!targetRoom) {
    errorMessage.value = '请填写教室编号，例如 B2-B204'
    replay.value = null
    return
  }
  const normalizedAt = normalizeReplayAt(at.value)
  if (!normalizedAt) {
    errorMessage.value = '请填写带时区的 ISO 历史时点，例如 2026-12-22T08:30:00+08:00'
    replay.value = null
    return
  }
  abortRequest()
  const controller = new AbortController()
  abort = controller
  loading.value = true
  errorMessage.value = ''
  try {
    const result = await fetchReplay(targetRoom, normalizedAt, { signal: controller.signal })
    if (controller.signal.aborted) return
    replay.value = result.data
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') return
    replay.value = null
    errorMessage.value = errorText(error)
  } finally {
    if (abort === controller) {
      loading.value = false
      abort = null
    }
  }
}

onMounted(() => {
  if (route.query.roomId || route.query.at) void queryReplay()
})

onBeforeUnmount(abortRequest)
</script>

<template>
  <div class="replay-page">
    <div class="page-card">
      <div class="page-head">
        <div>
          <h1 class="page-title">历史回放</h1>
          <p class="page-subtitle">
            UI-22 管理员历史回放：按精确历史时点查询 IF-D-03，只读展示历史布局与四态，不建立 SSE 连接、不影响实时状态。
          </p>
        </div>
        <el-tag size="small" type="warning">只读 · 历史隔离</el-tag>
      </div>

      <div class="query-bar">
        <label class="field-label" for="replay-room">教室</label>
        <el-input
          id="replay-room"
          v-model="roomId"
          size="small"
          placeholder="B2-B204"
          style="width: 150px"
          @keyup.enter="queryReplay"
        />
        <label class="field-label" for="replay-at">历史时点</label>
        <el-input
          id="replay-at"
          v-model="at"
          size="small"
          placeholder="YYYY-MM-DDTHH:mm:ss+08:00"
          style="width: 260px"
          @keyup.enter="queryReplay"
        />
        <el-button type="primary" size="small" :loading="loading" @click="queryReplay">
          查询回放
        </el-button>
      </div>

      <el-alert
        v-if="errorMessage"
        type="error"
        :title="errorMessage"
        :closable="false"
        show-icon
        class="notice"
      />

      <AsyncPanel :loading="loading" :error="''">
        <template v-if="replay">
          <div class="replay-banner" role="status">
            <el-tag type="warning" effect="dark" size="small">{{ replay.source }}</el-tag>
            <strong>{{ replay.replayBanner }}</strong>
            <span class="muted">历史回放只读，仅使用当时布局，与实时座位状态完全隔离。</span>
          </div>

          <div class="meta-row">
            <el-tag size="small" type="info">教室 {{ replay.roomId }}</el-tag>
            <el-tag size="small" type="info">布局版本 v{{ replay.layoutVersion }}</el-tag>
            <el-tag size="small" type="info">历史时点 {{ formatDateTime(replay.at) }}</el-tag>
            <SourceBadge :source="replay.source" />
          </div>

          <div class="legend" aria-label="四态图例">
            <div v-for="state in DISPLAY_STATE_ORDER" :key="state" class="legend-item">
              <span
                class="legend-chip"
                :style="{
                  borderColor: displayStateMeta(state).color,
                  color: displayStateMeta(state).color,
                }"
              >
                {{ displayStateMeta(state).icon }}
              </span>
              <span>{{ displayStateMeta(state).label }}</span>
            </div>
            <span class="muted">仅历史只读展示，不提供反馈入口与实时操作</span>
          </div>

          <SeatMapSvg :seats="replay.seats" :interactive="false" />
        </template>
        <el-empty v-else description="请输入教室与带时区的历史时点，查询历史回放记录" />
      </AsyncPanel>
    </div>
  </div>
</template>

<style scoped>
.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
}
.query-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
}
.field-label {
  font-size: 13px;
  color: var(--c-muted);
}
.notice {
  margin-bottom: 12px;
}
.replay-banner {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  padding: 10px 12px;
  margin-bottom: 12px;
  border: 1px solid #f0d7a8;
  border-radius: var(--radius);
  background: #fff7e6;
  color: #7a4a00;
  font-size: 13px;
}
.meta-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  align-items: center;
  padding: 10px 12px;
  border: 1px solid var(--c-border);
  border-radius: var(--radius);
  background: #fbfcfe;
  margin-bottom: 14px;
  font-size: 13px;
}
.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.legend-chip {
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 2px solid currentColor;
  border-radius: 6px;
  font-weight: 700;
  background: rgba(255, 255, 255, 0.7);
}
@media (max-width: 720px) {
  .page-head {
    flex-direction: column;
  }
}
</style>

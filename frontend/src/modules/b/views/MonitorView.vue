<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import AsyncPanel from '@/components/AsyncPanel.vue'
import SourceBadge from '@/components/SourceBadge.vue'
import { useSessionStore } from '@/stores/session'
import { getHistory, getLatest, ROOM_ID, seatLabels, seatSummary, type Frame } from '../api'

const session = useSessionStore()
const history = ref(false)
const frame = ref<Frame | null>(null)
const loading = ref(false)
const error = ref('')
const now = ref(Date.now())
const page = ref(1)
const total = ref(0)
const from = ref('')
const to = ref('')
let request: AbortController | undefined

const summary = computed(() =>
  frame.value ? seatSummary(frame.value, history.value, now.value) : null,
)

// 日期输入和展示均为北京时间，与浏览器所在时区无关。
function localTime(ms: number) {
  return new Date(ms + 8 * 3600_000).toISOString().slice(0, 19)
}

function withZone(value: string) {
  return value.length === 16 ? value + ':00+08:00' : value + '+08:00'
}

function explain(cause: unknown) {
  if (cause instanceof ApiError) {
    const messages: Record<number, string> = {
      40101: '身份验证失败，请检查登录状态。',
      40301: '没有该教室或所选时段的查询权限。',
      40302: '教室当前未开放，可切换到历史记录。',
      40401: '未找到该教室的监测快照。',
      50301: '暂时无法核实教室或座位信息，请稍后重试。',
    }
    const reason = messages[cause.code] ?? cause.message
    return cause.traceId ? `${reason}（请求编号 ${cause.traceId}）` : reason
  }
  return cause instanceof Error ? cause.message : '查询失败，请稍后重试。'
}

function reset() {
  request?.abort()
  error.value = ''
  loading.value = false
  frame.value = null
  total.value = 0
  page.value = 1
}

async function load(target = 1) {
  if (!session.isMonitorAdmin) return
  request?.abort()
  const controller = new AbortController()
  const { signal } = controller
  request = controller
  error.value = ''
  loading.value = true
  frame.value = null
  page.value = target
  try {
    if (history.value) {
      const result = await getHistory(
        { from: withZone(from.value), to: withZone(to.value), page: target }, signal,
      )
      if (signal.aborted) return
      frame.value = result.frame
      total.value = result.total
    } else {
      const latest = await getLatest(signal)
      if (signal.aborted) return
      now.value = Date.now()
      frame.value = latest
    }
  } catch (cause) {
    if (!signal.aborted) error.value = explain(cause)
  } finally {
    if (!signal.aborted) loading.value = false
  }
}

watch([() => session.isMonitorAdmin, history], ([allowed, past]) => {
  const capture = frame.value?.captureTime
  reset()
  if (!allowed) return
  if (past) {
    const end = capture ? Date.parse(capture) : Date.now()
    from.value = localTime(end - 10 * 60_000)
    to.value = localTime(end + 1000)
  }
  void load()
}, { immediate: true })

const timer = window.setInterval(() => {
  if (!history.value && frame.value) now.value = Date.now()
}, 1000)

onUnmounted(() => {
  request?.abort()
  window.clearInterval(timer)
})
</script>

<template>
  <el-result v-if="!session.isMonitorAdmin" icon="warning" title="仅监测管理员可查看此页面" />
  <section v-else class="page-card monitor" aria-label="座位监测">
    <header class="toolbar">
      <h1 class="page-title">座位监测</h1>
      <div class="tabs" role="group" aria-label="监测视图">
        <button :aria-pressed="!history" @click="history = false">最新状态</button>
        <button :aria-pressed="history" @click="history = true">历史记录</button>
      </div>
    </header>

    <div class="room">
      <h2>{{ ROOM_ID }}</h2>
      <span v-if="frame" class="muted">{{ frame.seats.length }} 个座位 · 布局 V{{ frame.layoutVersion }}</span>
      <el-button v-if="!history" type="primary" plain :loading="loading" @click="load()">
        <svg v-if="!loading" viewBox="0 0 24 24" aria-hidden="true">
          <path d="M20 10a8 8 0 1 0-1 7M20 4v6h-6" />
        </svg>
        刷新状态
      </el-button>
    </div>

    <form v-if="history" class="filters" @submit.prevent="load()">
      <label>开始时间（北京）<input v-model="from" type="datetime-local" step="1" required @input="reset" /></label>
      <label>结束时间（不含）<input v-model="to" type="datetime-local" step="1" required @input="reset" /></label>
      <el-button type="primary" native-type="submit" :loading="loading">查询</el-button>
    </form>

    <AsyncPanel
      :loading="loading" :error="error" :empty="!frame"
      :empty-text="history ? '暂无记录，请确认时间范围后查询' : '暂无监测快照'"
      @retry="load(page)"
    >
      <template v-if="frame && summary">
        <div v-if="history" class="pager">
          <span>共 {{ total }} 帧 · 按采集时间升序</span>
          <el-pagination
            v-if="total > 1" size="small" layout="prev, pager, next"
            :total="total" :page-size="1" :current-page="page" :pager-count="5"
            @current-change="load"
          />
        </div>
        <SourceBadge
          :source="frame.source"
          :capture-time="localTime(Date.parse(frame.captureTime)).replace('T', ' ') + '（北京时间）'"
          :model-version="frame.modelVersion"
        />

        <el-alert
          v-if="summary.expired || summary.allUnknown" type="warning" show-icon :closable="false"
          :title="summary.expired ? '采集时间已超出有效范围，请刷新状态。' : '本帧座位状态均未知，无法确认空闲数量。'"
        />
        <div class="totals" aria-label="座位状态统计">
          <div v-for="(label, state) in seatLabels" :key="state" :class="state">
            <span><i class="status-dot" />{{ label }}</span>
            <strong>{{ summary.allUnknown && state === 'AVAILABLE' ? '—' : summary.counts[state] }}</strong>
          </div>
        </div>
        <div class="bar" aria-hidden="true">
          <i v-for="(count, state) in summary.counts" :key="state" :class="state" :style="{ flex: count }" />
        </div>

        <div class="details">
          <h3>逐座状态</h3>
          <span>机位 {{ frame.cameraId }}</span>
        </div>
        <ul class="seats">
          <li v-for="seat in summary.seats" :key="seat.posId" :class="seat.status">
            <svg viewBox="0 0 32 32" aria-hidden="true">
              <path d="M6 16V8a4 4 0 0 1 4-4h12a4 4 0 0 1 4 4v8M7 24v4m18-4v4" />
              <path d="M5 14a3 3 0 0 1 3 3v2h16v-2a3 3 0 0 1 6 0v4a3 3 0 0 1-3 3H5a3 3 0 0 1-3-3v-4a3 3 0 0 1 3-3Z" />
            </svg>
            <div>
              <strong>{{ seat.posId }}</strong>
              <span>{{ seatLabels[seat.status] }}</span>
            </div>
          </li>
        </ul>
      </template>
    </AsyncPanel>
  </section>
</template>

<style scoped>
.monitor {
  padding: 0;
  overflow-wrap: anywhere;
  font-variant-numeric: tabular-nums;
}
.toolbar, .room, .details, .pager, .filters {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.toolbar, .pager, .details { justify-content: space-between; }
.toolbar {
  padding: 16px 24px;
  border-bottom: 1px solid var(--c-border);
}
h1, h2, h3 { margin: 0; }
h2 { font-size: 21px; }
h3 { color: var(--c-text); font-size: 16px; }
.tabs { display: flex; padding: 4px; border-radius: 8px; background: #edf2f8; }
.tabs button {
  background: transparent;
  color: #475569;
  font: inherit;
  font-size: 14px;
  border: 0;
  border-radius: 5px;
  padding: 6px 17px;
  cursor: pointer;
}
.tabs [aria-pressed="true"] {
  background: white;
  color: var(--c-primary);
  font-weight: 600;
  box-shadow: 0 1px 4px #17345b20;
}
.tabs button:hover { color: var(--c-primary); }
.room { padding: 20px 24px 10px; font-size: 14px; }
.room .el-button { margin-left: auto; }
svg {
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.room svg { width: 16px; height: 16px; margin-right: 6px; }
.filters { align-items: end; margin: 8px 24px 16px; }
.filters label { font-size: 13px; color: #475569; }
.filters input {
  display: block;
  width: 100%;
  min-height: 36px;
  margin-top: 4px;
  border: 1px solid var(--c-border);
  border-radius: 5px;
  font: inherit;
  color: var(--c-text);
  padding: 6px 8px;
}
.filters .el-button, .room .el-button { min-height: 36px; }
.async-panel { padding: 0 24px 24px; }
.source-badge { overflow-wrap: anywhere; }
.pager, .details { font-size: 13px; color: var(--c-muted); }
.pager { margin-bottom: 14px; }
.el-alert { margin-top: 12px; }
.AVAILABLE { --ink: var(--c-free); --tint: #eff9f4; }
.OCCUPIED { --ink: var(--c-occupied); --tint: #fff4f2; }
.RESERVED_BY_ITEM { --ink: var(--c-reserved); --tint: #fff8e8; }
.UNKNOWN { --ink: var(--c-unknown); --tint: #f4f6f9; }
.totals {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  margin-top: 22px;
  gap: 12px;
}
.totals div { display: grid; gap: 3px; }
.totals span { font-size: 14px; color: #475569; }
.totals i { color: var(--ink); }
.totals strong { font-size: 27px; line-height: 1.25; }
.bar {
  display: flex;
  height: 7px;
  border-radius: 8px;
  overflow: hidden;
  margin: 14px 0 26px;
}
.bar i { background: var(--ink); }
.seats {
  list-style: none;
  padding: 0;
  margin: 12px 0 0;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}
.seats li {
  display: flex;
  align-items: center;
  gap: 14px;
  border-radius: var(--radius);
  padding: 16px 20px;
  color: var(--ink);
  background: var(--tint);
  border: 1px solid color-mix(in srgb, var(--ink) 20%, white);
}
.seats svg { flex: none; width: 32px; height: 32px; }
.seats strong { display: block; font-size: 17px; color: var(--c-text); }
.seats span { font-size: 14px; }
@media (max-width: 900px) {
  .seats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 580px) {
  .toolbar, .room, .async-panel { padding-inline: 14px; }
  .filters { margin-inline: 14px; }
  .filters label { width: 100%; }
  .room .muted { width: 100%; order: 1; }
  .totals { grid-template-columns: repeat(2, 1fr); }
  .totals div { display: flex; align-items: center; justify-content: space-between; }
  .totals strong { font-size: 20px; }
  .seats { gap: 8px; }
  .seats li { padding: 12px 8px; gap: 8px; }
  .seats svg { width: 23px; height: 23px; }
  .seats span { font-size: 13px; }
  .seats strong { font-size: 15px; }
}
</style>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AsyncPanel from '@/components/AsyncPanel.vue'
import SourceBadge from '@/components/SourceBadge.vue'
import { ApiError, createIdempotencyKey } from '@/api/client'
import {
  fetchSeatDetail,
  issueFeedbackContext,
  streamSeatEvents,
  type InvalidInfo,
  type SeatDetailData,
  type SeatStreamEvent,
} from '../api'
import {
  DISPLAY_STATE_ORDER,
  displayStateMeta,
  feedbackContextIdempotencyKey,
  formatDateTime,
  invalidTypeLabel,
  isFeedbackEligible,
  remainingInvalidKeys,
  restrictionNote,
  seatPresentation,
  todayInCampus,
  type SeatPoint,
} from '../rules'
import SeatMapSvg from './SeatMapSvg.vue'

type ConnectionState = 'connecting' | 'connected' | 'reconnecting' | 'closed' | 'error'

const route = useRoute()
const router = useRouter()

const roomId = computed(() =>
  typeof route.params.roomId === 'string' && route.params.roomId.trim()
    ? route.params.roomId.trim()
    : 'B2-B204',
)
const date = ref(typeof route.query.date === 'string' ? route.query.date : todayInCampus())
const slot = ref(typeof route.query.slot === 'string' ? route.query.slot : 'S1')

const detail = ref<SeatDetailData | null>(null)
const seats = ref<SeatPoint[]>([])
const source = ref<'SIMULATED' | 'LIVE' | null>(null)
const latestCaptureTime = ref<string | null>(null)
const invalid = ref<InvalidInfo | null>(null)
const affectedInvalidKeys = ref<string[]>([])
const pageId = ref('')
const loading = ref(true)
const connection = ref<ConnectionState>('connecting')
const errorMessage = ref('')
const terminalMessage = ref('')
const selectedKey = ref<string | null>(null)
const feedbackBusy = ref(false)
const feedbackError = ref('')

let generation = 0
let activeAbort: AbortController | null = null
let reconnectTimer: ReturnType<typeof setTimeout> | null = null
let resolveDelay: (() => void) | null = null

const roomLabel = computed(() => {
  const room = detail.value?.room
  if (!room) return roomId.value
  const parts: string[] = []
  if (room.building) parts.push(room.building)
  if (room.floor !== null && room.floor !== undefined) parts.push(`${room.floor} 层`)
  if (room.roomNo) parts.push(room.roomNo)
  return parts.length ? parts.join(' ') : roomId.value
})

const selectedSeat = computed(
  () => seats.value.find((seat) => seat.seatKey === selectedKey.value) ?? null,
)
const canFeedback = computed(
  () =>
    Boolean(detail.value) &&
    connection.value !== 'closed' &&
    connection.value !== 'error' &&
    Boolean(pageId.value) &&
    isFeedbackEligible(selectedSeat.value),
)

const connectionLabel = computed(() => {
  switch (connection.value) {
    case 'connected':
      return '实时连接中'
    case 'connecting':
      return '连接中'
    case 'reconnecting':
      return '断线重连中'
    case 'closed':
      return '已关闭'
    default:
      return '连接失败'
  }
})

const connectionTagType = computed<'success' | 'info' | 'warning' | 'danger'>(() => {
  switch (connection.value) {
    case 'connected':
      return 'success'
    case 'connecting':
      return 'info'
    case 'reconnecting':
      return 'warning'
    default:
      return 'danger'
  }
})

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

function isTerminalApiError(error: unknown): boolean {
  return (
    error instanceof ApiError &&
    [40001, 40101, 40301, 40302, 40401, 42901].includes(error.code)
  )
}

function markSeatsUnconfirmed() {
  seats.value = seats.value.map((seat) => ({ ...seat, displayState: 'UNCONFIRMED' }))
}

function applyDetail(data: SeatDetailData) {
  detail.value = data
  seats.value = data.seats.map((seat) => ({ ...seat }))
  source.value = data.source
  latestCaptureTime.value = data.latestCaptureTime
  invalid.value = data.invalid
  affectedInvalidKeys.value = data.invalid
    ? data.seats
        .filter((seat) => seat.displayState === 'UNCONFIRMED')
        .map((seat) => seat.seatKey)
    : []
  if (selectedKey.value && !seats.value.some((seat) => seat.seatKey === selectedKey.value)) {
    selectedKey.value = null
    feedbackError.value = ''
  }
}

function handleStreamEvent(
  evt: SeatStreamEvent,
  page: string,
  stop: (reason: 'closed' | 'layout') => void,
) {
  switch (evt.event) {
    case 'state': {
      if (!detail.value || evt.data.layoutVersion !== detail.value.layoutVersion) return
      source.value = evt.data.source
      latestCaptureTime.value = evt.data.latestCaptureTime
      const changed = new Map(evt.data.seats.map((seat) => [seat.seatKey, seat.displayState]))
      seats.value = seats.value.map((seat) => {
        const next = changed.get(seat.seatKey)
        return next ? { ...seat, displayState: next } : seat
      })
      if (invalid.value) {
        affectedInvalidKeys.value = remainingInvalidKeys(affectedInvalidKeys.value, evt.data.seats)
        if (affectedInvalidKeys.value.length === 0) invalid.value = null
      }
      break
    }
    case 'invalid': {
      if (!detail.value || evt.data.layoutVersion !== detail.value.layoutVersion) return
      invalid.value = evt.data.invalid
      affectedInvalidKeys.value = [...new Set([...affectedInvalidKeys.value, ...evt.data.seatKeys])]
      const affected = new Set(evt.data.seatKeys)
      seats.value = seats.value.map((seat) =>
        affected.has(seat.seatKey) ? { ...seat, displayState: 'UNCONFIRMED' } : seat,
      )
      break
    }
    case 'restriction': {
      if (!detail.value || evt.data.layoutVersion !== detail.value.layoutVersion) return
      seats.value = seats.value.map((seat) =>
        seat.seatKey === evt.data.seatKey ? { ...seat, restricted: evt.data.restricted } : seat,
      )
      break
    }
    case 'closed': {
      pageId.value = ''
      terminalMessage.value = evt.data.message || '教室当前不可用'
      connection.value = 'closed'
      seats.value = []
      selectedKey.value = null
      invalid.value = null
      affectedInvalidKeys.value = []
      feedbackError.value = ''
      stop('closed')
      break
    }
    case 'layout': {
      if (detail.value && evt.data.layoutVersion !== detail.value.layoutVersion) {
        connection.value = 'reconnecting'
        errorMessage.value = '布局版本已更新，正在重新获取详情'
        markSeatsUnconfirmed()
        stop('layout')
      } else if (!detail.value) {
        pageId.value = page
      }
      break
    }
  }
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => {
    resolveDelay = resolve
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null
      resolveDelay = null
      resolve()
    }, ms)
  })
}

function cancelDelay() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer)
    reconnectTimer = null
  }
  if (resolveDelay) {
    const resolve = resolveDelay
    resolveDelay = null
    resolve()
  }
}

async function runLoop(gen: number) {
  let retryDelay = 1000
  while (gen === generation) {
    const controller = new AbortController()
    activeAbort = controller
    try {
      const snapshot = await fetchSeatDetail(roomId.value, {
        date: date.value,
        slot: slot.value,
        signal: controller.signal,
      })
      if (gen !== generation) return
      const pid = snapshot.headers.get('x-page-id')
      if (!pid) {
        throw new ApiError('D 服务未返回页面标识 X-Page-Id', 50301, snapshot.envelope.traceId, 503)
      }
      pageId.value = pid
      applyDetail(snapshot.data)
      loading.value = false
      errorMessage.value = ''
      connection.value = 'connected'
      retryDelay = 1000

      let stopReason: 'closed' | 'layout' | null = null
      let streamError: unknown = null
      try {
        await streamSeatEvents(
          roomId.value,
          pid,
          (evt) => {
            if (gen !== generation) return
            handleStreamEvent(evt, pid, (reason) => {
              stopReason = reason
              controller.abort()
            })
          },
          { signal: controller.signal, role: 'STUDENT' },
        )
      } catch (error) {
        if (!(error instanceof DOMException && error.name === 'AbortError')) {
          streamError = error
        }
      }
      if (gen !== generation) return
      if (stopReason === 'closed') return
      if (stopReason === 'layout') {
        connection.value = 'reconnecting'
        await delay(600)
        continue
      }
      if (isTerminalApiError(streamError)) {
        connection.value = 'error'
        errorMessage.value = errorText(streamError)
        markSeatsUnconfirmed()
        return
      }
      connection.value = 'reconnecting'
      errorMessage.value = streamError
        ? `实时连接异常（${errorText(streamError)}），正在重新获取快照并重连`
        : '实时连接已断开，正在重新获取快照并重连'
      markSeatsUnconfirmed()
      await delay(retryDelay)
      retryDelay = Math.min(2000, retryDelay + 500)
    } catch (error) {
      if (gen !== generation) return
      if (error instanceof DOMException && error.name === 'AbortError') return
      if (isTerminalApiError(error)) {
        loading.value = false
        connection.value = 'error'
        errorMessage.value = errorText(error)
        return
      }
      loading.value = false
      connection.value = 'reconnecting'
      errorMessage.value = detail.value
        ? `获取最新快照失败（${errorText(error)}），将继续重试`
        : errorText(error)
      await delay(retryDelay)
      retryDelay = Math.min(2000, retryDelay + 500)
    }
  }
}

function stopConnection() {
  generation += 1
  if (activeAbort) {
    activeAbort.abort()
    activeAbort = null
  }
  cancelDelay()
}

function startConnection() {
  stopConnection()
  const gen = generation
  terminalMessage.value = ''
  feedbackError.value = ''
  errorMessage.value = ''
  connection.value = 'connecting'
  loading.value = !detail.value
  void runLoop(gen)
}

function selectSeat(seat: SeatPoint) {
  selectedKey.value = seat.seatKey
  feedbackError.value = ''
}

async function openFeedback() {
  const seat = selectedSeat.value
  if (!seat || !detail.value || !canFeedback.value || feedbackBusy.value) return
  feedbackBusy.value = true
  feedbackError.value = ''
  try {
    const idempotencyKey = feedbackContextIdempotencyKey(
      pageId.value,
      seat.seatKey,
      createIdempotencyKey('nonce'),
    )
    const result = await issueFeedbackContext(
      roomId.value,
      seat.seatKey,
      detail.value.layoutVersion,
      pageId.value,
      idempotencyKey,
    )
    await router.push({
      path: '/feedback/new',
      query: {
        ctx: result.data.ctx,
        date: date.value,
        slot: slot.value,
        roomId: roomId.value,
      },
    })
  } catch (error) {
    feedbackError.value = errorText(error)
  } finally {
    feedbackBusy.value = false
  }
}

watch(roomId, () => {
  date.value = typeof route.query.date === 'string' ? route.query.date : todayInCampus()
  slot.value = typeof route.query.slot === 'string' ? route.query.slot : 'S1'
  detail.value = null
  seats.value = []
  selectedKey.value = null
  startConnection()
})

onMounted(startConnection)
onBeforeUnmount(stopConnection)
</script>

<template>
  <div class="seatmap-page">
    <div class="page-card">
      <div class="page-head">
        <div>
          <h1 class="page-title">座位分布 · {{ roomLabel }}</h1>
          <p class="page-subtitle">
            UI-21 实时四态座位图：SSE 增量同步，断线时先重新获取详情快照再重连。
          </p>
        </div>
        <el-tag :type="connectionTagType" size="small">{{ connectionLabel }}</el-tag>
      </div>

      <div class="toolbar">
        <span class="muted">日期</span>
        <el-date-picker
          v-model="date"
          type="date"
          size="small"
          value-format="YYYY-MM-DD"
          style="width: 150px"
        />
        <span class="muted">时段</span>
        <el-select v-model="slot" size="small" style="width: 90px">
          <el-option v-for="n in 12" :key="n" :label="`S${n}`" :value="`S${n}`" />
        </el-select>
        <el-button size="small" type="primary" plain :loading="loading" @click="startConnection">
          刷新并重连
        </el-button>
      </div>

      <AsyncPanel
        v-if="!detail"
        :loading="loading"
        :error="errorMessage"
        :empty="!loading && !errorMessage"
        empty-text="暂无教室状态"
        @retry="startConnection"
      >
        <span />
      </AsyncPanel>

      <template v-else>
        <el-alert
          v-if="terminalMessage"
          type="error"
          :closable="false"
          show-icon
          :title="terminalMessage"
          class="notice"
        />
        <el-alert
          v-else-if="invalid"
          type="warning"
          :closable="false"
          show-icon
          :title="`当前状态失效：${invalidTypeLabel(invalid.type)}`"
          :description="`起始时间：${formatDateTime(invalid.since)}。受影响座位已转为“暂未确认”，尚有 ${affectedInvalidKeys.length} 个座位未恢复新有效帧。`"
          class="notice"
        />
        <el-alert
          v-if="connection === 'reconnecting' && errorMessage"
          type="warning"
          :closable="false"
          show-icon
          :title="errorMessage"
          class="notice"
        />
        <el-alert
          v-else-if="connection === 'error' && errorMessage"
          type="error"
          :closable="false"
          show-icon
          :title="errorMessage"
          class="notice"
        />

        <div class="meta-row">
          <el-tag size="small" type="info">布局版本 v{{ detail.layoutVersion }}</el-tag>
          <el-tag size="small" type="info">公告时段 {{ detail.noticeSlot }}</el-tag>
          <SourceBadge
            :source="source ?? undefined"
            :capture-time="latestCaptureTime"
            :stale="invalid ? 'EXPIRED' : 'FRESH'"
          />
          <span v-if="!source" class="muted">暂无有效观测来源</span>
          <el-tag v-if="detail.highlightFlag" size="small" type="success">推荐教室</el-tag>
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
          <span class="muted">未知状态不计为空闲；失效时 1 秒内转为暂未确认</span>
        </div>

        <div class="seat-stage">
          <el-empty
            v-if="connection === 'closed' || seats.length === 0"
            description="教室当前不可用，座位图已清空并禁用反馈"
          />
          <SeatMapSvg
            v-else
            :seats="seats"
            :selected-key="selectedKey"
            interactive
            @select="selectSeat"
          />
        </div>

        <div class="selected-panel" aria-live="polite">
          <template v-if="selectedSeat">
            <div class="selected-head">
              <strong>已选座位</strong>
              <el-tag
                size="small"
                :style="{
                  color: seatPresentation(selectedSeat).color,
                  borderColor: seatPresentation(selectedSeat).color,
                }"
              >
                {{ seatPresentation(selectedSeat).icon }}
                {{ seatPresentation(selectedSeat).label }}
              </el-tag>
              <el-tag v-if="selectedSeat.restricted === true" size="small" type="danger">
                安全提示：暂停推荐
              </el-tag>
              <el-tag v-else-if="selectedSeat.restricted === undefined" size="small" type="warning">
                限制信息不可用/待核
              </el-tag>
            </div>
            <p v-if="restrictionNote(selectedSeat)" class="selected-note">
              {{ restrictionNote(selectedSeat) }}
            </p>
            <p class="muted">
              仅展示座位四态与限制提示，不展示内部位置编号；仅空闲且未暂停推荐的座位可进入反馈。
            </p>
            <div class="selected-actions">
              <el-button
                type="primary"
                size="small"
                :disabled="!canFeedback"
                :loading="feedbackBusy"
                @click="openFeedback"
              >
                反馈该座位
              </el-button>
              <span v-if="!canFeedback" class="muted">
                仅空闲且已确认未受限的座位可进入反馈
              </span>
            </div>
            <el-alert
              v-if="feedbackError"
              type="error"
              :title="feedbackError"
              :closable="false"
              show-icon
              class="notice"
            />
          </template>
          <p v-else class="muted">
            点击 SVG 座位可查看状态并进入反馈；断线时停止展示旧空闲状态并在重取快照后重连。
          </p>
        </div>
      </template>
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
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
}
.notice {
  margin-bottom: 12px;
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
.seat-stage {
  margin-bottom: 14px;
}
.selected-panel {
  border-top: 1px dashed var(--c-border);
  padding-top: 14px;
}
.selected-head {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-bottom: 6px;
}
.selected-note {
  color: #b42318;
  font-size: 13px;
  margin: 4px 0;
}
.selected-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-top: 10px;
}
@media (max-width: 720px) {
  .page-head {
    flex-direction: column;
  }
}
</style>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { accountStorage, useGuideAccount } from '../agent/v3/accountMemory'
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
  feedbackContextIdempotencyKey,
  formatDateTime,
  invalidTypeLabel,
  locationText,
  floorText,
  seatSummary,
  isFeedbackEligible,
  remainingInvalidKeys,
  restrictionNote,
  seatPresentation,
  todayInCampus,
  type SeatPoint,
} from '../rules'
import SeatMapSvg from './SeatMapSvg.vue'
import GuideAgentDrawer from './GuideAgentDrawer.vue'
import type { MapPlanOverlay } from '../planOverlay'
import type { PowerPointView } from '../agent/v3'
import { buildingName, clock, hasLauncher, slotText } from '@/studio/context'
import Glyph from '@/studio/Glyph.vue'
import './seatmap.css'

type ConnectionState = 'empty' | 'connecting' | 'connected' | 'reconnecting' | 'closed' | 'error'

const route = useRoute()
const router = useRouter()

const roomId = computed(() =>
  typeof route.params.roomId === 'string' && route.params.roomId.trim()
    ? route.params.roomId.trim()
    : 'B2-B204',
)
const date = ref(typeof route.query.date === 'string' ? route.query.date : todayInCampus())
const slot = ref(typeof route.query.slot === 'string' ? route.query.slot : 'S3')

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
// 普通浏览不启动助手。第一次主动点击才创建，收起后保留本页的草稿和进度。
const agentOpen = ref(false)
const agentStarted = ref(false)
const agentTrigger = ref<HTMLButtonElement | null>(null)
const repairTrigger = ref<HTMLButtonElement | null>(null)
let returnFocus: HTMLButtonElement | null = null

function openAgent() {
  returnFocus = agentTrigger.value
  agentStarted.value = true
  agentOpen.value = true
}

// 只挂载助手。原座由用户点选，签发和建单留到确认操作。
async function openSeatAssistant() {
  const key = selectedSeat.value?.seatKey
  const page = pageId.value
  if (!key || !page || connection.value !== 'connected' || feedbackBusy.value) return
  openAgent()
  returnFocus = repairTrigger.value
  await nextTick()
  if (agentOpen.value && page === pageId.value && key === selectedSeat.value?.seatKey) {
    drawerRef.value?.openRepairForSelected()
  }
}

function closeAgent() {
  agentOpen.value = false
  void nextTick(() => (returnFocus?.isConnected ? returnFocus : agentTrigger.value)?.focus({ preventScroll: true }))
}
const drawerRef = ref<InstanceType<typeof GuideAgentDrawer> | null>(null)
const agentMapState = ref<{
  plans: MapPlanOverlay[]
  avoided: string[]
  seated: string[]
  focus: string[]
  powerPoints: PowerPointView[]
  powerVisible: boolean
  selectedPowerPointId: string | null
  powerSeatKeys: string[]
}>({ plans: [], avoided: [], seated: [], focus: [], powerPoints: [], powerVisible: false, selectedPowerPointId: null, powerSeatKeys: [] })

function onAgentMapState(value: typeof agentMapState.value) {
  agentMapState.value = value
}

const account = useGuideAccount(() => {
  agentOpen.value = false
  agentStarted.value = false
  selectedKey.value = null
  feedbackError.value = ''
  agentMapState.value = { plans: [], avoided: [], seated: [], focus: [], powerPoints: [],
    powerVisible: false, selectedPowerPointId: null, powerSeatKeys: [] }
})
const memoryStorage = computed(() => {
  const owner = account.key.value
  return owner ? accountStorage(owner, () => account.active(owner)) : null
})

function onPowerClick(point: PowerPointView) {
  drawerRef.value?.handlePowerPointClick(point)
}

let generation = 0
let activeAbort: AbortController | null = null
let reconnectTimer: ReturnType<typeof setTimeout> | null = null
let resolveDelay: (() => void) | null = null

const room = computed(() => detail.value?.room)
const building = computed(() => buildingName(locationText(room.value?.building)))
const summary = computed(() => seatSummary(seats.value))
const fromMap = String(window.history.state?.back || '').startsWith('/boxue')
const selectedSeat = computed(
  () => seats.value.find((seat) => seat.seatKey === selectedKey.value) ?? null,
)
const canFeedback = computed(
  () =>
    Boolean(detail.value) &&
    connection.value === 'connected' &&
    Boolean(pageId.value) &&
    isFeedbackEligible(selectedSeat.value),
)

const connectionLabel = computed(() => {
  switch (connection.value) {
    case 'empty':
      return '暂无数据'
    case 'connected':
      return '实时更新中'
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

function clearDetail() {
  detail.value = null
  seats.value = []
  pageId.value = ''
  invalid.value = null
  affectedInvalidKeys.value = []
  selectedKey.value = null
  source.value = null
  latestCaptureTime.value = null
  feedbackError.value = ''
}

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
  drawerRef.value?.syncSnapshot({
    layoutVersion: data.layoutVersion,
    seats: seats.value,
    latestCaptureTime: data.latestCaptureTime,
  })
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
      if (detail.value) {
        drawerRef.value?.syncSeats({
          layoutVersion: detail.value.layoutVersion,
          seats: seats.value,
          latestCaptureTime: latestCaptureTime.value,
        }, 'state')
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
      drawerRef.value?.syncSeats({
        layoutVersion: detail.value.layoutVersion,
        seats: seats.value,
        latestCaptureTime: latestCaptureTime.value,
      }, 'invalid')
      break
    }
    case 'restriction': {
      if (!detail.value || evt.data.layoutVersion !== detail.value.layoutVersion) return
      seats.value = seats.value.map((seat) =>
        seat.seatKey === evt.data.seatKey ? { ...seat, restricted: evt.data.restricted } : seat,
      )
      drawerRef.value?.syncSeats({
        layoutVersion: detail.value.layoutVersion,
        seats: seats.value,
        latestCaptureTime: latestCaptureTime.value,
      }, 'restriction')
      break
    }
    case 'closed': {
      drawerRef.value?.handleClosed(evt.data.message || '教室当前不可用')
      clearDetail()
      terminalMessage.value = evt.data.message || '教室当前不可用'
      connection.value = 'closed'
      stop('closed')
      break
    }
    case 'layout': {
      if (detail.value && evt.data.layoutVersion !== detail.value.layoutVersion) {
        drawerRef.value?.handleLayoutChanged(evt.data.layoutVersion)
        connection.value = 'reconnecting'
        errorMessage.value = '布局版本已更新，正在重新获取详情'
        clearDetail()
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
      if (!snapshot.data?.seats?.length) {
        clearDetail()
        if (snapshot.data) detail.value = snapshot.data
        connection.value = 'empty'
        loading.value = false
        errorMessage.value = ''
        return
      }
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
            if (gen !== generation || controller.signal.aborted) return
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
        drawerRef.value?.handleStreamLost()
        clearDetail()
        connection.value = 'error'
        errorMessage.value = errorText(streamError)
        return
      }
      drawerRef.value?.handleStreamLost()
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
        drawerRef.value?.handleStreamLost()
        clearDetail()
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
  clearDetail()
  terminalMessage.value = ''
  errorMessage.value = ''
  connection.value = 'connecting'
  loading.value = true
  void runLoop(gen)
}

function selectSeat(seat: SeatPoint) {
  selectedKey.value = seat.seatKey
  feedbackError.value = ''
}

async function openFeedback() {
  const seat = selectedSeat.value
  if (!seat || !detail.value || !canFeedback.value || feedbackBusy.value) return
  const gen = generation
  const page = pageId.value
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
    // A closure, remap or new selection invalidates an in-flight handoff.
    if (gen !== generation || page !== pageId.value || selectedKey.value !== seat.seatKey || !canFeedback.value) return
    await router.push({
      path: '/feedback/new',
      query: {
        ctx: result.data.ctx,
        expiresAt: result.data.expiresAt,
        date: date.value,
        slot: slot.value,
        roomId: roomId.value,
      },
    })
  } catch (error) {
    if (page === pageId.value && selectedKey.value === seat.seatKey) feedbackError.value = errorText(error)
  } finally {
    feedbackBusy.value = false
  }
}

watch([roomId, () => route.query.date, () => route.query.slot], () => {
  if (!route.path.startsWith('/rooms/')) return
  agentOpen.value = false
  agentStarted.value = false
  date.value = typeof route.query.date === 'string' ? route.query.date : todayInCampus()
  slot.value = typeof route.query.slot === 'string' ? route.query.slot : 'S3'
  startConnection()
})

onMounted(startConnection)
onBeforeUnmount(stopConnection)

function back() {
  if (fromMap || String(window.history.state?.back || '').startsWith('/search')) router.back()
  else void router.push({ path: '/search', query: { date: date.value, slot: slot.value } })
}
</script>

<template>
  <div class="d-screen">
    <div class="room-heading">
      <div class="split actions">
        <button class="back" :aria-label="fromMap ? '返回博学楼' : '返回寻座'" @click="back">
          <Glyph name="Back" :size="18"/><span>{{ fromMap ? '返回博学楼' : '返回寻座' }}</span>
        </button>
        <button class="btn compact" aria-label="刷新" @click="startConnection">
          <Glyph name="Refresh" :size="17"/><span>刷新</span>
        </button>
      </div>
      <div class="split topline">
        <div class="room-info">
          <h1 v-if="detail" class="location">
            <span aria-label="教学楼" :class="{ missing: !room?.building?.trim() }">{{ building }}</span>
            <span aria-label="楼层" :class="{ missing: room?.floor == null }">{{ floorText(room?.floor) }}</span>
            <span aria-label="房间号" :class="{ missing: !room?.roomNo?.trim() }">{{ locationText(room?.roomNo) }}</span>
          </h1>
          <h1 v-else>座位分布</h1>
          <div class="context muted">
            <span><Glyph name="Calendar" :size="16"/>{{ date }}　{{ slotText(slot) }}</span>
            <span v-if="detail"><Glyph name="Clock" :size="16"/>公告时段 {{ locationText(detail.noticeSlot) }}</span>
          </div>
        </div>
        <div class="context">
          <span v-if="detail" class="source">
            {{ source === 'SIMULATED' ? (hasLauncher ? '模拟视频 · 实拍联调' : '模拟视频') : source === 'LIVE' ? '实时监测' : '暂无观测' }}
          </span>
          <span class="muted capture" v-if="detail">采集 {{ clock(latestCaptureTime) }}</span>
          <span class="chip" :class="{ warm: connection !== 'connected' }" role="status">
            <i class="dot"/>{{ connectionLabel }}
          </span>
        </div>
      </div>
    </div>
    <p v-if="errorMessage || terminalMessage" role="alert" class="alert">{{ terminalMessage || errorMessage }}</p>
    <p v-if="invalid" role="alert" class="alert">{{ invalidTypeLabel(invalid.type) }} · {{ formatDateTime(invalid.since) }}，受影响的座位暂未确认。</p>
    <div v-if="loading" class="panel blank" role="status">正在获取座位图…</div>
    <div v-else-if="connection === 'empty'" class="panel blank" role="status">
      <Glyph name="Grid" :size="30"/>暂无座位数据，请稍后刷新或查看其他教室。
    </div>
    <div v-else-if="detail && seats.length" class="room-layout">
      <section class="panel padded map">
        <div class="map-heading">
          <h2>座位分布 <span class="muted">共 {{ seats.length }} 座</span></h2>
          <span class="availability">可推荐空座 <b>{{ summary.available ?? '—' }}</b></span>
          <button
            :aria-expanded="agentOpen"
            type="button"
            class="agent-trigger"
            :class="{ hidden: agentOpen }"
            data-testid="agent-trigger"
            aria-haspopup="dialog"
            ref="agentTrigger"
            @click="openAgent"
          >
            <span class="agent-trigger-mark" aria-hidden="true">
              <svg viewBox="0 0 32 32" fill="none">
                <path d="M16 3.5 19.2 12l8.6 3.2-8.6 3.3L16 27l-3.2-8.5L4.2 15.2 12.8 12 16 3.5Z" fill="currentColor" />
                <circle cx="24.5" cy="7.5" r="2.6" fill="#F4CA7D" />
              </svg>
            </span>
            <span class="agent-trigger-text"><b>智选同行</b><small>选座助手</small></span>
          </button>
        </div>
        <SeatMapSvg
          :seats="seats"
          :selected-key="selectedKey"
          interactive
          :plans="agentOpen ? agentMapState.plans : []"
          :avoided-keys="agentOpen ? agentMapState.avoided : []"
          :seated-keys="agentOpen ? agentMapState.seated : []"
          :focus-keys="agentOpen ? agentMapState.focus : []"
          :power-points="agentOpen ? agentMapState.powerPoints : []"
          :power-visible="agentOpen && agentMapState.powerVisible"
          :selected-power-point-id="agentOpen ? agentMapState.selectedPowerPointId : null"
          :power-seat-keys="agentOpen ? agentMapState.powerSeatKeys : []"
          @select="selectSeat"
          @power-click="onPowerClick"
        />
      </section>
      <aside class="stack">
        <section class="panel padded stack selection" :class="{ active: selectedSeat }">
          <div class="split">
            <h2 class="flex"><Glyph name="Aim"/>{{ selectedSeat ? seatPresentation(selectedSeat).label : '座位详情' }}</h2>
            <button v-if="selectedSeat" class="back" @click="selectedKey = null">取消选择</button>
          </div>
          <template v-if="selectedSeat">
            <p v-if="restrictionNote(selectedSeat)" class="alert">{{ restrictionNote(selectedSeat) }}</p>
            <p v-else-if="!canFeedback" class="muted">仅已确认空闲且未暂停推荐的座位可反馈。</p>
            <div class="seat-actions">
              <button ref="repairTrigger" type="button" class="btn primary" data-testid="seat-assist-repair"
                aria-haspopup="dialog" :disabled="connection !== 'connected' || !pageId || feedbackBusy"
                @click="openSeatAssistant">
                <Glyph name="ChatDotSquare"/>智能报修与换座
              </button>
              <button type="button" class="manual-feedback" data-testid="manual-feedback"
                :disabled="!canFeedback || feedbackBusy" @click="openFeedback">
                {{ feedbackBusy ? '正在打开…' : '手动反馈此座位' }}
              </button>
            </div>
            <p v-if="feedbackError" role="alert" class="error-text">{{ feedbackError }}</p>
          </template>
          <p v-else class="muted">点选座位查看状态，遇到问题可报修或换座。</p>
        </section>
        <section class="panel padded stack">
          <h3 class="flex"><Glyph name="Clock"/>最近采集</h3>
          <p class="muted">{{ formatDateTime(latestCaptureTime) }}</p>
          <p class="muted">座位图仅供参考，点选不会预留座位。</p>
        </section>
      </aside>
    </div>
    <GuideAgentDrawer
      v-if="agentStarted"
      ref="drawerRef"
      :memory-storage="memoryStorage"
      :open="agentOpen"
      :room-id="roomId"
      :date="date"
      :slot="slot"
      :seats="seats"
      :layout-version="detail?.layoutVersion ?? null"
      :latest-capture-time="latestCaptureTime"
      :connection="connection"
      :selected-seat="selectedSeat"
      :page-id="pageId"
      @close="closeAgent"
      @map-state="onAgentMapState"
    />
  </div>
</template>

<style scoped>
.actions {margin: -8px 0 14px}
.location, .context, .context span {display: flex; align-items: center; flex-wrap: wrap}
.location {gap: 8px 16px}
.location .missing::before {content: attr(aria-label); display: block; font-size: 13px; font-weight: 400; color: var(--muted)}
.location span + span {border-left: 1px solid #cedcd5; padding-left: 16px}
.context {gap: 6px 16px}
.context span {gap: 6px}
.context.muted {margin-top: 8px}
.context .capture {display: none}
.source {font-size: 14px; font-weight: 600; color: var(--accent)}
.room-layout {display: grid; grid-template-columns: minmax(0, 1fr) 286px; gap: 20px; align-items: start}
.map, .stack {min-width: 0}
.map h2 span {font-weight: 400; margin-left: 8px}
.availability {font-size: 14px; color: var(--accent); display: inline-flex; gap: 7px; align-items: center}
.availability b {font-size: 24px; line-height: 1.3}
.alert {margin-bottom: 12px}
.selection .alert {margin-bottom: 0}
.selection .btn {transition: none}
.seat-actions {display: grid; gap: 4px}
.seat-actions button {min-height: 44px; font-size: 14px}
.manual-feedback {color: var(--accent); background: transparent; border: 0; cursor: pointer}
.manual-feedback:not(:disabled):hover {text-decoration: underline}
.manual-feedback:disabled {color: var(--muted); cursor: not-allowed}
.selection h2, .stack h3 {gap: 9px}
.stack .el-icon {color: var(--accent)}
.stack button .el-icon {color: inherit}
.map-heading {display: flex; align-items: center; flex-wrap: wrap; gap: 6px 14px}
.map-heading .availability {margin-left: auto}
.agent-trigger.hidden {visibility: hidden}
.agent-trigger {
  display: inline-flex; align-items: center; gap: 9px;
  min-height: 48px; padding: 8px 15px 8px 9px; border-radius: 999px;
  background: linear-gradient(145deg, #007d66, #005a49); color: #fff;
  border: 1px solid #005442; box-shadow: 0 10px 26px #0b3b3038;
  transition: transform .15s, box-shadow .15s;
}
.agent-trigger:hover {transform: translateY(-1px); box-shadow: 0 14px 30px #0b3b3045}
.agent-trigger:active {transform: translateY(0)}
.agent-trigger-mark {width: 30px; height: 30px; border-radius: 50%; display: grid; place-items: center; background: #ffffff1f; flex: 0 0 auto}
.agent-trigger-mark svg {width: 20px; height: 20px}
.agent-trigger-text {display: grid; gap: 0; text-align: left; line-height: 1.25}
.agent-trigger-text b {font-size: 14px; font-weight: 700; letter-spacing: .2px}
.agent-trigger-text small {font-size: 11px; color: #d9f2ea}
@media (max-width: 900px) {
  .map-heading {column-gap: 7px}
  .agent-trigger {min-height: 44px; gap: 4px; padding: 5px 9px; box-shadow: 0 3px 8px #0b3b301c}
  .agent-trigger-mark {width: 20px; height: 20px; background: none}
  .agent-trigger-text b {display: none}
  .agent-trigger-text small {font-size: 13px; font-weight: 600; color: white}
  .context .capture {display: flex}
  .room-layout {grid-template-columns: minmax(0, 1fr); gap: 12px}
  aside {grid-template-columns: repeat(2, minmax(0, 1fr))}
  .room-layout:has(.active) {padding-bottom: 155px}
  .selection.active {
    display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: center;
    position: fixed; bottom: 0; left: 0; right: 0; z-index: 20; border-radius: 16px 16px 0 0;
    padding: 10px 16px calc(10px + env(safe-area-inset-bottom)); gap: 6px 12px;
    box-shadow: 0 -8px 32px #173e351a; max-height: 45vh; overflow-y: auto;
  }
  .selection.active .split, .selection.active .seat-actions {grid-column: 1 / -1}
  .selection.active .seat-actions {grid-template-columns: minmax(0, 1fr) auto; align-items: center; gap: 8px}
  .selection.active p {grid-column: 1 / -1; font-size: 13px}
  .selection.active h2 {font-size: 16px}
  .selection.active .alert {padding: 6px 10px}
  .active .split {gap: 0 8px}
  .active .btn {padding: 8px 12px}
  .active .back {font-size: 13px}
}
@media (max-width: 600px) {
  .room-heading {display: grid; grid-template-columns: 44px minmax(0, 1fr) 44px; align-items: center;
    gap: 6px 3px; margin: -5px 0 10px}
  .actions, .topline, .room-info {display: contents}
  .actions button {padding: 0; width: 44px; background: white; color: var(--accent); border: 1px solid var(--line); border-radius: 10px}
  .actions button span {display: none}
  .actions .compact {grid-column: 3}
  .room-info h1 {grid-area: 1 / 2; text-align: center; font-size: clamp(16px, 5vw, 20px)}
  .location {justify-content: center; gap: 3px 9px}
  .location span + span {padding-left: 9px}
  .context {grid-column: 1 / -1; justify-content: center; gap: 4px 12px}
  .context.muted {margin-top: 0}
  .context .chip {padding: 4px 7px; gap: 4px}
  .d-screen > .alert {font-size: 14px; padding: 8px 10px; margin-bottom: 10px}
  .room-layout .map {padding: 10px}
  aside {grid-template-columns: minmax(0, 1fr)}
  .availability {font-size: 13px; gap: 4px}
  .availability b {font-size: 20px}
  .map h2 span {margin-left: 3px}
}
@media (max-width: 360px) {
  .location {column-gap: 5px}
  .location span + span {padding-left: 5px}
  .context {column-gap: 8px}
  .context span {gap: 4px}
  .context .source {font-size: 13px}
  .map .split {gap: 5px}
}
</style>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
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
  isFeedbackEligible,
  remainingInvalidKeys,
  restrictionNote,
  seatPresentation,
  todayInCampus,
  type SeatPoint,
} from '../rules'
import SeatMapSvg from './SeatMapSvg.vue'
import { hasLauncher, slotText } from '@/studio/context'

type ConnectionState = 'connecting' | 'connected' | 'reconnecting' | 'closed' | 'error'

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
    connection.value === 'connected' &&
    Boolean(pageId.value) &&
    isFeedbackEligible(selectedSeat.value),
)

const connectionLabel = computed(() => {
  switch (connection.value) {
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
        expiresAt: result.data.expiresAt,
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

watch([roomId, () => route.query.date, () => route.query.slot], () => {
  if (!route.path.startsWith("/rooms/")) return
  date.value = typeof route.query.date === 'string' ? route.query.date : todayInCampus()
  slot.value = typeof route.query.slot === 'string' ? route.query.slot : 'S3'
  detail.value = null
  seats.value = []
  selectedKey.value = null
  startConnection()
})

onMounted(startConnection)
onBeforeUnmount(stopConnection)
import Glyph from '@/studio/Glyph.vue'
const free=computed(()=>seats.value.filter(isFeedbackEligible).length)
function back() {
  if (String(window.history.state?.back || '').startsWith('/search')) router.back()
  else void router.push({path:'/search',query:{date:date.value,slot:slot.value}})
}
</script>
<template>
  <button class="back" @click="back"><Glyph name="Back" :size="16"/>返回寻座</button>
  <div class="split topline">
    <div><h1>{{roomLabel}}</h1><p class="muted context">{{date}}　{{slotText(slot)}}　·　{{source === 'SIMULATED' ? (hasLauncher ? '实拍推理 · 联调' : '模拟序列') : source === 'LIVE' ? '实时观测' : '等待观测'}}</p></div>
    <div class="flex">
      <span class="chip" :class="{warm:connectionTagType!=='success'}"><i class="dot"/>{{connectionLabel}}</span>
      <button class="btn compact" @click="startConnection"><Glyph name="Refresh" :size="15"/>刷新</button>
    </div>
  </div>
  <p class="alert" v-if="errorMessage || terminalMessage">{{terminalMessage || errorMessage}}</p>
  <p class="alert" v-if="invalid">{{invalidTypeLabel(invalid.type)}} · {{formatDateTime(invalid.since)}}</p>
  <div v-if="loading" class="panel blank">正在获取座位图…</div>
  <div v-else-if="seats.length && !terminalMessage" class="room-layout">
    <section class="panel padded">
      <div class="split seat-heading"><h2>座位分布</h2><span class="muted">共 {{seats.length}} 座</span></div>
      <SeatMapSvg :seats="seats" :selected-key="selectedKey" interactive @select="selectSeat"/>
    </section>
    <aside class="stack">
      <div class="totals panel">
        <span>可推荐空座</span>
        <p><b>{{seats.every(s=>s.displayState==='UNCONFIRMED'||s.restricted===undefined) ? '—' : free}}</b> / {{seats.length}}</p>
        <div class="flex"><Glyph name="Clock" :size="15"/>{{formatDateTime(latestCaptureTime)}}</div>
      </div>
      <section class="panel padded stack">
        <div class="flex"><Glyph name="Aim"/><h3>座位详情</h3></div>
        <template v-if="selectedSeat">
          <div class="split"><b>{{seatPresentation(selectedSeat).label}}</b><button class="back cancel" @click="selectedKey=null">取消选择</button></div>
          <p v-if="restrictionNote(selectedSeat)" class="alert">{{restrictionNote(selectedSeat)}}</p>
          <p class="muted">{{canFeedback?'如现场情况与座位图不符，或座椅、设施有损坏，请提交反馈。':'请选择已确认空闲且未暂停推荐的座位反馈。'}}</p>
          <button class="btn primary" :disabled="!canFeedback || feedbackBusy" @click="openFeedback"><Glyph name="ChatDotSquare"/>反馈此座位</button>
          <p v-if="feedbackError" class="error-text">{{feedbackError}}</p>
        </template>
        <p v-else class="muted">点选座位查看当前状态，选中空闲座位后可以反馈问题。</p>
      </section>
      <p class="muted small note">座位图仅供参考，点选不会预留座位。</p>
    </aside>
  </div>
</template>
<style scoped>
.room-layout{display:grid;grid-template-columns:minmax(0,1fr) 295px;gap:22px;align-items:start;margin-top:12px}
.context{margin-top:6px}.seat-heading{margin-bottom:17px}.totals{padding:23px 26px;background:#075e50;color:white;position:relative;overflow:hidden}
.totals:after{content:'';position:absolute;border:1px solid #ffffff32;border-radius:50%;width:205px;height:205px;right:-103px;top:-62px;box-shadow:0 0 0 16px #fff1,0 0 0 33px #fff1}
.totals p{font-size:16px;color:#c2ded4;margin:5px 0 11px}.totals b{font-size:44px;color:white;line-height:1.25}.totals .flex{font-size:13px;color:#d1e8e2;gap:7px}
.note{padding:0 10px}.cancel{margin:0}.alert{margin-bottom:12px}
@media(max-width:900px){.room-layout{grid-template-columns:1fr;gap:12px}aside{grid-template-columns:1fr 1.6fr}.note{grid-column:1/-1}}
@media(max-width:600px){aside{grid-template-columns:1fr}.totals{display:flex;align-items:center;gap:10px;padding:10px 13px}.totals .flex{margin-left:auto;font-size:11px;width:108px}.totals b{font-size:23px}.totals p{margin:0;font-size:12px}}
</style>

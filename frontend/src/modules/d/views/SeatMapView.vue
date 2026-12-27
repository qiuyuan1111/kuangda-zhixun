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
import type { MapPlanOverlay } from '../planOverlay'
import { buildingName, clock, hasLauncher, slotText } from '@/studio/context'
import Glyph from '@/studio/Glyph.vue'
import {
  PLAN_KIND_LABELS,
  ROW_ZONES,
  COL_ZONES,
  SeatPlanAgent,
  learningNotes,
  loadMemory,
  saveMemory,
  zoneIdOf,
  zoneLabel,
  type AgentView,
  type PlanKind,
  type PreferenceMemory,
  type RelaxedKind,
  type TracePhase,
  type ZoneId,
} from '../agent'
import RepairSheet from '../repair/RepairSheet.vue'
import { createRepairApiAdapter } from '../repair/api'
import { RepairSession, type RepairView } from '../repair/repairSession'
import {
  problemTypeLabel,
  ticketStatusLabel,
  type BindingValidation,
  type RepairBindingSnapshot,
} from '../repair/types'
import './seatmap.css'

type ConnectionState = 'empty' | 'connecting' | 'connected' | 'reconnecting' | 'closed' | 'error'
type StartReason = 'initial' | 'refresh' | 'stale' | 'reset' | 'reopen' | 'restart'

const PHASE_LABELS: Record<TracePhase, string> = {
  PERCEIVE: '感知',
  CHECK: '校验',
  DECIDE: '决策',
  ACT: '行动',
  MEMORY: '记忆',
}

const route = useRoute()
const router = useRouter()
const storage = typeof window !== 'undefined' && window.localStorage ? window.localStorage : null

const roomId = computed(() =>
  typeof route.params.roomId === 'string' && route.params.roomId.trim()
    ? route.params.roomId.trim()
    : 'B2-B204',
)
const date = ref(typeof route.query.date === 'string' ? route.query.date : todayInCampus())
const slot = ref(typeof route.query.slot === 'string' ? route.query.slot : 'S3')
const fromMap = String(window.history.state?.back || '').startsWith('/boxue')

function createAgent(): SeatPlanAgent {
  return new SeatPlanAgent({
    roomId: roomId.value,
    date: date.value,
    slot: slot.value,
    memory: loadMemory(storage),
    onMemoryChange: (memory: PreferenceMemory) => {
      saveMemory(storage, memory)
    },
  })
}

let agent: SeatPlanAgent = createAgent()
const agentView = ref<AgentView>(agent.getView())

function syncAgent() {
  agentView.value = agent.getView()
}

function createRepairSession(): RepairSession {
  return new RepairSession({ api: createRepairApiAdapter() })
}

let repairSession: RepairSession = createRepairSession()
const repairView = ref<RepairView>(repairSession.getView())
const repairOpen = ref(false)
const repairActionError = ref('')

function syncRepair() {
  repairView.value = repairSession.getView()
}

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

const traceExpanded = ref(false)
const staleTriggered = ref(false)

let generation = 0
let activeAbort: AbortController | null = null
let reconnectTimer: ReturnType<typeof setTimeout> | null = null
let resolveDelay: (() => void) | null = null
let staleTimer: number | undefined

const room = computed(() => detail.value?.room)
const building = computed(() => buildingName(locationText(room.value?.building)))
const summary = computed(() => seatSummary(seats.value))
const selectedSeat = computed(
  () => seats.value.find(seat => seat.seatKey === selectedKey.value) ?? null,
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
const sourceLabel = computed(() =>
  source.value === 'SIMULATED'
    ? hasLauncher
      ? '模拟视频 · 实拍联调'
      : '模拟视频'
    : source.value === 'LIVE'
      ? '实时监测'
      : '暂无观测',
)

// 展示前再次核对：方案座位必须在当前页、当前版本、当前修订号下仍为可推荐空座，防止短暂误选。
const planOverlay = computed<MapPlanOverlay | null>(() => {
  const view = agentView.value
  const plan = view.plan
  if (!plan || !detail.value || !pageId.value) return null
  if (plan.layoutVersion !== detail.value.layoutVersion) return null
  if (view.planMode === 'PENDING' && plan.revision !== view.revision) return null
  const byKey = new Map(seats.value.map(seat => [seat.seatKey, seat]))
  const valid =
    plan.seatKeys.length === 3 &&
    plan.seatKeys.every(key => {
      const seat = byKey.get(key)
      return Boolean(seat) && isFeedbackEligible(seat)
    })
  if (!valid) return null
  return {
    seatKeys: plan.seatKeys,
    mode: view.planMode === 'PENDING' ? 'PENDING' : 'ACTIVE',
    kindLabel: PLAN_KIND_LABELS[plan.kind],
  }
})

const zoneRows = computed(() =>
  ROW_ZONES.map(row => ({
    label: row.label,
    cells: COL_ZONES.map(col => {
      const id = zoneIdOf(row.zone, col.zone)
      return {
        id,
        label: zoneLabel(id),
        short: `${row.label.slice(0, 1)}·${col.label.slice(0, 1)}`,
      }
    }),
  })),
)
const currentPreferenceLabel = computed(() => zoneLabel(agentView.value.objective.preferenceZone))
const learningList = computed(() => learningNotes(agentView.value.memory))
const traceShown = computed(() =>
  traceExpanded.value ? agentView.value.trace : agentView.value.trace.slice(0, 4),
)
const showCounts = computed(
  () => !['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.value.state),
)
const countsDisplay = computed(() => {
  const counts = agentView.value.decision.counts
  const format = (value: number) => (showCounts.value ? String(value) : '—')
  return {
    eligible: format(counts.eligible),
    pending: format(counts.pending),
    strict: format(counts.strict),
    gap: format(counts.gap),
    split: format(counts.split),
  }
})

const mapStatusText = computed(() => {
  const view = agentView.value
  if (!view.plan) return view.explanation.title
  const kicker =
    view.planMode === 'PENDING'
      ? '待确认方案'
      : view.plan.status === 'accepted'
        ? '已采用方案'
        : '建议方案'
  return `${kicker}：${PLAN_KIND_LABELS[view.plan.kind]} · ${view.plan.zoneText}`
})

const resultKicker = computed(() => {
  const view = agentView.value
  switch (view.state) {
    case 'IDLE':
      return '等待快照'
    case 'ACTIVE':
      return view.plan?.status === 'accepted' ? '方案已采用' : '已找到方案'
    case 'NEGOTIATING':
      return '需要你的确认'
    case 'WAITING':
      return '持续监测中'
    case 'SUSPENDED':
      return '方案已撤回'
    case 'LAYOUT_UNSUPPORTED':
      return '自动选座已停用'
    case 'ENDED':
      return '任务已结束'
    default:
      return ''
  }
})

const plannerAvailable = computed(() =>
  ['ACTIVE', 'NEGOTIATING', 'WAITING'].includes(agentView.value.state),
)
const plannerUnavailableReason = computed(() => {
  switch (agentView.value.state) {
    case 'IDLE':
      return '座位数据尚未就绪，暂不能避开换座；仍可稍后上报或单座反馈。'
    case 'SUSPENDED':
      return '实时数据已挂起或正在重连，恢复并核对原座后可避开换座。'
    case 'LAYOUT_UNSUPPORTED':
      return '当前布局无法确认连座，自动选座已停用，仅可上报或返回普通座位图。'
    case 'ENDED':
      return '同行规划已结束；仍可只上报，或重新开始规划后再避开换座。'
    default:
      return ''
  }
})
const repairOriginalSeat = computed(() => {
  const active = repairView.value.active
  if (!active) return null
  return seats.value.find(seat => seat.seatKey === active.originalSeatKey) ?? null
})
const repairAvoided = computed(() => {
  const active = repairView.value.active
  return Boolean(active) && agentView.value.avoidedCellIds.includes(active!.originalCellId)
})
const canAvoidRepair = computed(() => {
  const active = repairView.value.active
  if (!active || !plannerAvailable.value || active.requiresRebind) return false
  const cellId = agent.cellIdForSeatKey(active.originalSeatKey)
  return Boolean(cellId) && cellId === active.originalCellId
})
const repairReportEligibility = computed<{ eligible: boolean; reason: string }>(() => {
  const active = repairView.value.active
  if (!active) return { eligible: false, reason: '尚未选择原故障座位。' }
  if (active.requiresRebind) {
    return {
      eligible: false,
      reason: active.bindingWarning ?? '页面已变化，请重新点选原故障座位确认报修对象。',
    }
  }
  if (connection.value !== 'connected') {
    return { eligible: false, reason: '实时连接未就绪或正在重连，请等待恢复后再上报。' }
  }
  if (
    !detail.value ||
    !pageId.value ||
    active.pageId !== pageId.value ||
    active.layoutVersion !== detail.value.layoutVersion ||
    active.roomId !== roomId.value ||
    active.date !== date.value ||
    active.slot !== slot.value
  ) {
    return {
      eligible: false,
      reason: '页面已换代或布局版本变化，请重新点选原故障座位确认报修对象。',
    }
  }
  const capture = latestCaptureTime.value ? Date.parse(latestCaptureTime.value) : Number.NaN
  if (!Number.isFinite(capture) || Date.now() - capture > 90_000) {
    return { eligible: false, reason: '当前观测已超过 90 秒有效期，请等待新的有效快照后再上报。' }
  }
  const seatReason = repairEligibilityReason(repairOriginalSeat.value)
  if (seatReason) return { eligible: false, reason: seatReason }
  return { eligible: true, reason: '' }
})
const repairCanConfirm = computed(() => {
  const active = repairView.value.active
  if (!active) return false
  if (!['EDITING', 'FAILED'].includes(active.submission.status)) return false
  if (!active.draftReady) return false
  return repairReportEligibility.value.eligible
})
const repairConfirmBlockReason = computed(() => {
  const active = repairView.value.active
  if (!active) return ''
  if (!repairReportEligibility.value.eligible) return repairReportEligibility.value.reason
  if (!active.draftReady) return active.draftValidationMessage ?? ''
  return ''
})
const repairDock = computed(() => {
  const view = repairView.value
  const active = view.active
  if (active) {
    const submission = active.submission
    let title = active.type ? `${problemTypeLabel(active.type)} · 草稿待确认` : '报修草稿 · 待整理'
    let tone = 'warn'
    if (submission.status === 'ACCEPTED') {
      title = `报修已受理 · ${ticketStatusLabel(submission.ticketStatus)}`
      tone = 'good'
    } else if (submission.status === 'UNKNOWN') {
      title = '报修结果待核实 · 请勿另起新单'
    } else if (submission.status === 'SENDING' || submission.status === 'SIGNING') {
      title = '正在上报 · 请稍候'
      tone = 'info'
    } else if (submission.status === 'FAILED') {
      title = '报修草稿 · 上报未完成'
    }
    const needsReconfirm = active.requiresRebind && submission.status !== 'ACCEPTED'
    const subtitle =
      submission.status === 'ACCEPTED'
        ? `工单 ${submission.ticketNo ?? '—'} · 原座 ${active.originalLabel}`
        : `原座 ${active.originalLabel} · 未创建工单${repairAvoided.value ? ' · 已主动避开' : ''}`
    return {
      taskMode: true,
      title,
      subtitle,
      tone,
      action: needsReconfirm ? `请重新点选原座（${active.originalLabel}）` : '继续核对 / 查看报修',
      canOpen: !needsReconfirm,
    }
  }
  if (view.myTickets.length > 0) {
    const latest = view.myTickets[0]!
    return {
      taskMode: false,
      title: `我的上报 · ${view.myTickets.length} 条`,
      subtitle: `最近 ${latest.ticketNo} · ${ticketStatusLabel(latest.status)} · ${problemTypeLabel(latest.type)}`,
      tone: 'info',
      action: '查看进度',
      canOpen: true,
    }
  }
  return null
})

function kindLabel(kind: PlanKind): string {
  return PLAN_KIND_LABELS[kind]
}

function phaseLabel(phase: TracePhase): string {
  return PHASE_LABELS[phase] ?? phase
}

function traceTime(at: string): string {
  return clock(at)
}

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

function isTerminalApiError(error: unknown): boolean {
  return (
    error instanceof ApiError && [40001, 40101, 40301, 40302, 40401, 42901].includes(error.code)
  )
}

function repairEligibilityReason(seat: SeatPoint | null): string {
  if (!seat) return '原座不在当前页面中，请重新点选确认报修对象。'
  if (seat.displayState === 'OCCUPIED') {
    return '原座当前显示“有人就座”，仅已确认空闲且未受限的原座可上报；可先避开或换座。'
  }
  if (seat.displayState === 'RESERVED_BY_ITEM') {
    return '原座当前为“物品占座”，仅已确认空闲且未受限的原座可上报；可先避开或换座。'
  }
  if (seat.displayState === 'UNCONFIRMED') {
    return '原座当前“暂未确认”，需等待新的有效观测后才可上报；可先避开或换座。'
  }
  if (seat.restricted === true) {
    return '原座已被平台暂停推荐，暂不可上报（已锁不代表本人已有工单）；可先避开或换座。'
  }
  if (typeof seat.restricted !== 'boolean') {
    return '原座限制信息待核，暂不可上报；可先避开或换座。'
  }
  return ''
}

function closeRepairIfBindingInvalidated() {
  const active = repairView.value.active
  if (repairOpen.value && active && active.submission.status !== 'ACCEPTED') {
    repairOpen.value = false
  }
}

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

function markSeatsUnconfirmed() {
  seats.value = seats.value.map(seat => ({ ...seat, displayState: 'UNCONFIRMED' }))
}

function applyDetail(data: SeatDetailData) {
  detail.value = data
  seats.value = data.seats.map(seat => ({ ...seat }))
  source.value = data.source
  latestCaptureTime.value = data.latestCaptureTime
  invalid.value = data.invalid
  staleTriggered.value = data.invalid?.type === 'STALE'
  affectedInvalidKeys.value = data.invalid
    ? data.seats.filter(seat => seat.displayState === 'UNCONFIRMED').map(seat => seat.seatKey)
    : []
  if (selectedKey.value && !seats.value.some(seat => seat.seatKey === selectedKey.value)) {
    selectedKey.value = null
    feedbackError.value = ''
  }
}

function syncSnapshotToAgent(data: SeatDetailData) {
  agent.onSnapshot({
    layoutVersion: data.layoutVersion,
    seats: seats.value,
    latestCaptureTime: latestCaptureTime.value,
  })
  syncAgent()
}

function notifySeatsChanged(cause: 'state' | 'invalid' | 'restriction') {
  if (!detail.value) return
  agent.onSeatsChanged(
    {
      layoutVersion: detail.value.layoutVersion,
      seats: seats.value,
      latestCaptureTime: latestCaptureTime.value,
      cause,
    },
    Date.now(),
  )
  syncAgent()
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
      const changed = new Map(evt.data.seats.map(seat => [seat.seatKey, seat.displayState]))
      seats.value = seats.value.map(seat => {
        const next = changed.get(seat.seatKey)
        return next ? { ...seat, displayState: next } : seat
      })
      if (invalid.value) {
        affectedInvalidKeys.value = remainingInvalidKeys(affectedInvalidKeys.value, evt.data.seats)
        if (affectedInvalidKeys.value.length === 0) invalid.value = null
      }
      notifySeatsChanged('state')
      break
    }
    case 'invalid': {
      if (!detail.value || evt.data.layoutVersion !== detail.value.layoutVersion) return
      invalid.value = evt.data.invalid
      affectedInvalidKeys.value = [...new Set([...affectedInvalidKeys.value, ...evt.data.seatKeys])]
      const affected = new Set(evt.data.seatKeys)
      seats.value = seats.value.map(seat =>
        affected.has(seat.seatKey) ? { ...seat, displayState: 'UNCONFIRMED' } : seat,
      )
      notifySeatsChanged('invalid')
      break
    }
    case 'restriction': {
      if (!detail.value || evt.data.layoutVersion !== detail.value.layoutVersion) return
      seats.value = seats.value.map(seat =>
        seat.seatKey === evt.data.seatKey ? { ...seat, restricted: evt.data.restricted } : seat,
      )
      notifySeatsChanged('restriction')
      break
    }
    case 'closed': {
      const message = evt.data.message || '教室当前不可用'
      repairSession.invalidatePageBinding('ROOM_CLOSED')
      syncRepair()
      closeRepairIfBindingInvalidated()
      agent.onClosed(message)
      syncAgent()
      clearDetail()
      staleTriggered.value = false
      terminalMessage.value = message
      connection.value = 'closed'
      stop('closed')
      break
    }
    case 'layout': {
      if (detail.value && evt.data.layoutVersion !== detail.value.layoutVersion) {
        connection.value = 'reconnecting'
        errorMessage.value = '布局版本已更新，正在重新获取详情'
        repairSession.invalidatePageBinding('LAYOUT_CHANGED')
        syncRepair()
        closeRepairIfBindingInvalidated()
        agent.onLayoutChanged(evt.data.layoutVersion)
        syncAgent()
        clearDetail()
        staleTriggered.value = false
        stop('layout')
      } else if (!detail.value) {
        pageId.value = page
      }
      break
    }
  }
}

function delay(ms: number): Promise<void> {
  return new Promise(resolve => {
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
        agent.onClosed('教室暂无座位数据')
        syncAgent()
        return
      }
      const pid = snapshot.headers.get('x-page-id')
      if (!pid) {
        throw new ApiError('D 服务未返回页面标识 X-Page-Id', 50301, snapshot.envelope.traceId, 503)
      }
      pageId.value = pid
      applyDetail(snapshot.data)
      syncSnapshotToAgent(snapshot.data)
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
          evt => {
            if (gen !== generation || controller.signal.aborted) return
            handleStreamEvent(evt, pid, reason => {
              stopReason = reason
              controller.abort()
            })
          },
          { signal: controller.signal, role: 'STUDENT' },
        )
      } catch (error) {
        if (!(error instanceof DOMException && error.name === 'AbortError')) streamError = error
      }
      if (gen !== generation) return
      if (stopReason === 'closed') return
      if (stopReason === 'layout') {
        connection.value = 'reconnecting'
        await delay(600)
        continue
      }
      if (isTerminalApiError(streamError)) {
        repairSession.invalidatePageBinding(
          streamError instanceof ApiError && streamError.code === 40302
            ? 'ROOM_CLOSED'
            : 'DISCONNECTED',
        )
        syncRepair()
        closeRepairIfBindingInvalidated()
        clearDetail()
        staleTriggered.value = false
        connection.value = 'error'
        errorMessage.value = errorText(streamError)
        terminalMessage.value =
          streamError instanceof ApiError ? streamError.message : '教室当前不可用'
        agent.onClosed(terminalMessage.value)
        syncAgent()
        return
      }
      // 断线：立即撤回建议与旧空闲状态，再重取快照并重连。
      repairSession.invalidatePageBinding('DISCONNECTED')
      syncRepair()
      closeRepairIfBindingInvalidated()
      agent.onStreamLost()
      syncAgent()
      connection.value = 'reconnecting'
      errorMessage.value = streamError
        ? `实时连接异常（${errorText(streamError)}），正在重新获取快照并重连`
        : '实时连接已断开，正在重新获取最新快照并重连'
      markSeatsUnconfirmed()
      await delay(retryDelay)
      retryDelay = Math.min(2000, retryDelay + 500)
    } catch (error) {
      if (gen !== generation) return
      if (error instanceof DOMException && error.name === 'AbortError') return
      if (isTerminalApiError(error)) {
        repairSession.invalidatePageBinding(
          error instanceof ApiError && error.code === 40302 ? 'ROOM_CLOSED' : 'DISCONNECTED',
        )
        syncRepair()
        closeRepairIfBindingInvalidated()
        clearDetail()
        staleTriggered.value = false
        loading.value = false
        connection.value = 'error'
        errorMessage.value = errorText(error)
        terminalMessage.value = error instanceof ApiError ? error.message : '教室当前不可用'
        agent.onClosed(terminalMessage.value)
        syncAgent()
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

function startConnection(reason: StartReason = 'initial') {
  stopConnection()
  if (!['initial', 'reset', 'stale'].includes(reason)) {
    repairSession.invalidatePageBinding(
      reason === 'refresh' ? 'REFRESH' : reason === 'reopen' ? 'ROOM_CLOSED' : 'REBOUND',
    )
    syncRepair()
    closeRepairIfBindingInvalidated()
  }
  if (
    reason !== 'reset' &&
    agent.getState() === 'ENDED' &&
    agentView.value.endedReason !== 'CANCELLED'
  ) {
    if (agent.beginNewTask()) syncAgent()
  }
  if (reason === 'refresh' && ['ACTIVE', 'NEGOTIATING', 'WAITING'].includes(agent.getState())) {
    agent.onStreamLost()
    syncAgent()
  }
  const gen = generation
  clearDetail()
  staleTriggered.value = false
  terminalMessage.value = ''
  errorMessage.value = ''
  connection.value = 'connecting'
  loading.value = true
  void runLoop(gen)
}

function checkStale(now = Date.now()) {
  if (!detail.value || !latestCaptureTime.value) return
  if (connection.value !== 'connected') return
  const capture = Date.parse(latestCaptureTime.value)
  if (!Number.isFinite(capture)) return
  if (now - capture <= 90_000) {
    staleTriggered.value = false
    return
  }
  if (staleTriggered.value) return
  staleTriggered.value = true
  repairSession.invalidatePageBinding('STALE')
  syncRepair()
  closeRepairIfBindingInvalidated()
  const expiredAt = new Date(capture + 90_000).toISOString()
  if (invalid.value?.type !== 'STALE') invalid.value = { type: 'STALE', since: expiredAt }
  affectedInvalidKeys.value = seats.value.map(seat => seat.seatKey)
  markSeatsUnconfirmed()
  agent.onStale(now)
  syncAgent()
  // 撤回后立即重取快照；服务端超龄快照全部为暂未确认，恢复有效数据后再自动重评。
  startConnection('stale')
}

function onVisibilityChange() {
  if (!document.hidden) checkStale()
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
    // 闭室、换版或选择变更时放弃已失效的跳转。
    if (
      gen !== generation ||
      page !== pageId.value ||
      selectedKey.value !== seat.seatKey ||
      !canFeedback.value
    )
      return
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
    if (page === pageId.value && selectedKey.value === seat.seatKey)
      feedbackError.value = errorText(error)
  } finally {
    feedbackBusy.value = false
  }
}

// ------------------------------ AG-04～06 报修与换座 ------------------------------

function validateRepairBinding(binding: RepairBindingSnapshot): BindingValidation {
  if (binding.requiresRebind) {
    return {
      pageValid: false,
      pageInvalidReason: '页面已变化，请重新点选原故障座位确认报修对象。',
      eligible: false,
    }
  }
  if (
    connection.value !== 'connected' ||
    !detail.value ||
    !pageId.value ||
    binding.pageId !== pageId.value ||
    binding.layoutVersion !== detail.value.layoutVersion ||
    binding.roomId !== roomId.value ||
    binding.date !== date.value ||
    binding.slot !== slot.value
  ) {
    return {
      pageValid: false,
      pageInvalidReason: '页面连接、教室、日期、时段或布局版本已变化，请重新核对原座。',
      eligible: false,
    }
  }
  const capture = latestCaptureTime.value ? Date.parse(latestCaptureTime.value) : Number.NaN
  if (!Number.isFinite(capture) || Date.now() - capture > 90_000) {
    return {
      pageValid: false,
      pageInvalidReason: '当前观测已超过 90 秒有效期，请等待新的有效快照后再上报。',
      eligible: false,
    }
  }
  const seat = seats.value.find(item => item.seatKey === binding.originalSeatKey)
  if (!seat) {
    return {
      pageValid: false,
      pageInvalidReason: '原座临时键已失效，请重新点选原故障座位确认报修对象。',
      eligible: false,
    }
  }
  const reason = repairEligibilityReason(seat)
  if (reason) {
    return { pageValid: true, eligible: false, eligibilityReason: reason }
  }
  return { pageValid: true, eligible: true }
}

function openRepairForSelected() {
  const seat = selectedSeat.value
  if (!seat || !detail.value || !pageId.value) return
  const mappedCellId = agent.cellIdForSeatKey(seat.seatKey)
  const cellId = mappedCellId ?? `xy:${seat.x.toFixed(6)}:${seat.y.toFixed(6)}`
  const zoneText = agent.zoneTextForSeatKey(seat.seatKey)
  const opened = repairSession.openForSeat({
    seatKey: seat.seatKey,
    cellId,
    label: zoneText ? `${zoneText} · 原故障座` : '当前教室座位',
    pageId: pageId.value,
    layoutVersion: detail.value.layoutVersion,
    roomId: roomId.value,
    date: date.value,
    slot: slot.value,
  })
  if (!opened) return
  repairActionError.value = ''
  syncRepair()
  repairOpen.value = true
  void repairSession.refreshMine().then(syncRepair)
}

function openRepairDock() {
  const dock = repairDock.value
  if (!dock || !dock.canOpen) return
  repairActionError.value = ''
  repairOpen.value = true
  if (!dock.taskMode) void repairSession.refreshMine().then(syncRepair)
}

async function analyzeRepairInput() {
  repairActionError.value = ''
  await repairSession.analyzeInput()
  syncRepair()
}

function onRepairInput(value: string) {
  repairSession.setInputText(value)
  syncRepair()
}

function onRepairSelectType(type: Parameters<RepairSession['selectType']>[0]) {
  repairSession.selectType(type)
  syncRepair()
}

function onRepairDescription(value: string) {
  repairSession.setDescription(value)
  syncRepair()
}

function onRepairToggleKeepPeers(value: boolean) {
  repairActionError.value = ''
  const changed = repairSession.setKeepPeers(value)
  if (changed) syncRepair()
  if (repairAvoided.value && plannerAvailable.value) {
    if (agent.setKeepPeers(value)) syncAgent()
  }
}

async function confirmRepairReport() {
  repairActionError.value = ''
  await repairSession.confirmAndReport(binding => validateRepairBinding(binding))
  syncRepair()
}

async function retryRepairUnknown() {
  repairActionError.value = ''
  await repairSession.retryUnknown()
  syncRepair()
}

async function verifyRepairUnknown() {
  repairActionError.value = ''
  await repairSession.verifyUnknown()
  syncRepair()
}

async function refreshRepairMine() {
  repairActionError.value = ''
  await repairSession.refreshMine()
  syncRepair()
}

function onRepairAvoidAndSwitch() {
  const active = repairView.value.active
  if (!active) return
  repairActionError.value = ''
  if (repairAvoided.value) {
    repairOpen.value = false
    return
  }
  if (!plannerAvailable.value) {
    repairActionError.value =
      plannerUnavailableReason.value || '当前未启用连座规划，仅可上报或返回普通座位图。'
    return
  }
  const cellId = agent.cellIdForSeatKey(active.originalSeatKey)
  if (!cellId || cellId !== active.originalCellId) {
    repairActionError.value = '原座在当前页面无法重新定位，请关闭后重新点选原故障座位。'
    return
  }
  const changed = agent.avoidSeat(cellId, { keepPeers: active.keepPeers })
  syncAgent()
  if (!changed) {
    repairActionError.value = '未能更新本次避开集合，请刷新页面后重试。'
    return
  }
  // 收起面板让出 Agent 协商视图；草稿与后续上报不受影响，仍通过底部草稿条继续。
  repairOpen.value = false
}

function onRepairUndoAvoid() {
  const active = repairView.value.active
  if (!active) return
  repairActionError.value = ''
  if (!plannerAvailable.value) {
    repairActionError.value = plannerUnavailableReason.value || '当前无法撤销避开标记。'
    return
  }
  const cellId = agent.cellIdForSeatKey(active.originalSeatKey) ?? active.originalCellId
  const changed = agent.unavoidSeat(cellId)
  syncAgent()
  if (!changed) {
    repairActionError.value = '当前任务中未找到该座位的避开标记，可能已随任务重置。'
  }
}

function onRepairDiscard() {
  if (repairSession.discardActiveTask()) {
    syncRepair()
    repairOpen.value = false
    repairActionError.value = ''
  }
}

function rebuildRepairSession() {
  repairSession = createRepairSession()
  repairOpen.value = false
  repairActionError.value = ''
  syncRepair()
  void repairSession.refreshMine().then(syncRepair)
}

function rebuildAgent() {
  stopConnection()
  agent = createAgent()
  traceExpanded.value = false
  selectedKey.value = null
  syncAgent()
  rebuildRepairSession()
}

watch([roomId, () => route.query.date, () => route.query.slot], () => {
  if (!route.path.startsWith('/rooms/')) return
  date.value = typeof route.query.date === 'string' ? route.query.date : todayInCampus()
  slot.value = typeof route.query.slot === 'string' ? route.query.slot : 'S3'
  rebuildAgent()
  startConnection('initial')
})

onMounted(() => {
  syncAgent()
  syncRepair()
  void repairSession.refreshMine().then(syncRepair)
  startConnection('initial')
  staleTimer = window.setInterval(() => {
    if (!document.hidden) checkStale()
  }, 250)
  document.addEventListener('visibilitychange', onVisibilityChange)
})

onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', onVisibilityChange)
  if (staleTimer) window.clearInterval(staleTimer)
  stopConnection()
  if (agent.getState() !== 'ENDED') agent.cancelTask()
})

function back() {
  if (fromMap || String(window.history.state?.back || '').startsWith('/search')) router.back()
  else void router.push({ path: '/search', query: { date: date.value, slot: slot.value } })
}

// ------------------------------ Agent 交互 ------------------------------

function onAcknowledge() {
  agent.acknowledgeActive()
  syncAgent()
}

function onAcceptPending() {
  agent.acceptPending()
  syncAgent()
}

function onReject(mode: 'candidate' | 'strict_only') {
  agent.rejectPending(mode)
  syncAgent()
}

function onSelectAlternative(signature: string) {
  agent.selectAlternative(signature)
  syncAgent()
}

function onPreference(zone: ZoneId) {
  if (zone === agentView.value.objective.preferenceZone) return
  agent.setPreferenceZone(zone)
  syncAgent()
}

function onToggleKind(kind: RelaxedKind) {
  const objective = agentView.value.objective
  const next = { GAP: objective.allowGap, SPLIT: objective.allowSplit }
  next[kind] = !next[kind]
  if (agent.setAllowedKinds(next)) syncAgent()
}

function onToggleRemember(event: Event) {
  const target = event.target as HTMLInputElement
  if (agent.setRemember(target.checked)) syncAgent()
}

function onResetMemory() {
  agent.resetPreferences()
  syncAgent()
}

function onCancelTask() {
  if (agent.cancelTask()) syncAgent()
}

function onRestartTask() {
  if (!agent.beginNewTask()) return
  syncAgent()
  startConnection('restart')
}

function onRecheckClosed() {
  startConnection('refresh')
}
</script>

<template>
  <div class="d-screen room-page">
    <div class="room-heading">
      <div class="heading-actions">
        <button
          class="back"
          type="button"
          :aria-label="fromMap ? '返回博学楼' : '返回寻座'"
          @click="back"
        >
          <Glyph name="Back" :size="18" /><span>{{ fromMap ? '返回博学楼' : '返回寻座' }}</span>
        </button>
        <button
          class="btn compact"
          type="button"
          aria-label="刷新当前教室"
          @click="startConnection('refresh')"
        >
          <Glyph name="Refresh" :size="16" /><span>刷新</span>
        </button>
      </div>
      <div class="heading-main">
        <div class="room-info">
          <p class="eyebrow">D 模块 · 教室内同行选座</p>
          <h1 v-if="detail" class="location">
            <span>{{ building }}</span>
            <span>{{ floorText(room?.floor) }}</span>
            <span>{{ locationText(room?.roomNo) }}</span>
          </h1>
          <h1 v-else>座位分布</h1>
          <div class="context muted">
            <span><Glyph name="Calendar" :size="15" />{{ date }}　{{ slotText(slot) }}</span>
            <span v-if="detail"
              ><Glyph name="Clock" :size="15" />公告时段 {{ locationText(detail.noticeSlot) }}</span
            >
          </div>
        </div>
        <div class="heading-meta">
          <span v-if="detail" class="badge warn"><i class="mini-dot" />{{ sourceLabel }}</span>
          <span v-if="detail" class="badge muted">布局 v{{ detail.layoutVersion }}</span>
          <span v-if="detail" class="capture muted" :data-capture="latestCaptureTime ?? ''"
            >采集 {{ clock(latestCaptureTime) }}</span
          >
          <span class="chip" :class="{ warm: connection !== 'connected' }" role="status"
            ><i class="dot" />{{ connectionLabel }}</span
          >
        </div>
      </div>
    </div>

    <p v-if="errorMessage || terminalMessage" role="alert" class="alert room-alert">
      {{ terminalMessage || errorMessage }}
    </p>
    <p v-if="invalid" role="alert" class="alert room-alert">
      <b>{{ invalidTypeLabel(invalid.type) }}</b> ·
      {{
        formatDateTime(invalid.since)
      }}，受影响的座位暂未确认；只有在新的有效数据到达后才会恢复推荐。
    </p>

    <div class="workspace">
      <section class="panel padded map-panel" aria-label="教室座位分布与组合高亮">
        <div v-if="loading" class="blank map-blank" role="status">正在获取座位图与布局模板…</div>
        <div v-else-if="connection === 'empty'" class="blank map-blank" role="status">
          <Glyph name="Grid" :size="30" />暂无座位数据，请稍后刷新或查看其他教室。
        </div>
        <div v-else-if="!detail || !seats.length" class="blank map-blank" role="status">
          <Glyph name="OfficeBuilding" :size="30" />
          <p>{{ terminalMessage || errorMessage || '暂时无法显示座位图' }}</p>
          <button class="btn" type="button" @click="startConnection('refresh')">
            重新检查教室
          </button>
        </div>
        <template v-else>
          <div class="split map-top">
            <div>
              <h2>
                座位分布 <span class="muted">共 {{ seats.length }} 座</span>
              </h2>
              <p class="muted map-sub">
                四态与限制来自 D 服务；组合外框由 Agent 叠加，不改变四态统计。
              </p>
            </div>
            <span class="availability"
              >可推荐空座 <b>{{ summary.available ?? '—' }}</b></span
            >
          </div>
          <div
            class="map-status"
            :class="'tone-' + agentView.stateTone"
            role="status"
            aria-live="polite"
          >
            <i />
            <span>{{ mapStatusText }}</span>
            <small v-if="agentView.plan"
              >3 席 · {{ agentView.planMode === 'PENDING' ? '确认前不采用' : '不预留座位' }}</small
            >
          </div>
          <div
            v-if="repairDock"
            class="repair-dock"
            :class="'tone-' + repairDock.tone"
            data-testid="repair-dock"
            role="status"
          >
            <span class="dock-mark" aria-hidden="true">修</span>
            <div class="dock-text">
              <b>{{ repairDock.title }}</b>
              <small>{{ repairDock.subtitle }}</small>
            </div>
            <button
              v-if="repairDock.canOpen"
              type="button"
              class="btn compact dock-btn"
              data-testid="repair-dock-open"
              @click="openRepairDock"
            >
              {{ repairDock.action }}
            </button>
            <span v-else class="dock-note">{{ repairDock.action }}</span>
          </div>
          <SeatMapSvg
            :seats="seats"
            :selected-key="selectedKey"
            :plan="planOverlay"
            :avoided-keys="agentView.avoidedSeatKeys"
            interactive
            @select="selectSeat"
          />
        </template>
      </section>

      <aside class="agent-column" aria-label="同行选座 Agent 面板">
        <section class="panel agent-panel">
          <header class="agent-head">
            <div class="agent-mark" aria-hidden="true">
              <svg viewBox="0 0 32 32" fill="none">
                <path
                  d="M16 3.5 19.2 12l8.6 3.2-8.6 3.3L16 27l-3.2-8.5L4.2 15.2 12.8 12 16 3.5Z"
                  fill="currentColor"
                />
                <circle cx="24.5" cy="7.5" r="2.6" fill="#F4CA7D" />
              </svg>
            </div>
            <div class="agent-title">
              <p class="eyebrow">Multi-seat Planning Agent</p>
              <h2>同行选座 Agent</h2>
            </div>
            <span class="state-pill" :class="'tone-' + agentView.stateTone" role="status"
              ><i />{{ agentView.stateLabel }}</span
            >
          </header>
          <p class="state-detail">
            <span class="group-badge"><Glyph name="User" :size="13" />3 人同行</span>
            {{ agentView.stateDetail }}
          </p>

          <div class="prefs">
            <div class="pref-block">
              <div class="pref-title">
                <span>偏好区域</span><b>{{ currentPreferenceLabel }}</b>
              </div>
              <div class="zone-grid" role="group" aria-label="偏好区域">
                <span class="zone-corner" aria-hidden="true"></span>
                <span v-for="col in COL_ZONES" :key="col.zone" class="zone-col-label">{{
                  col.label
                }}</span>
                <template v-for="row in zoneRows" :key="row.label">
                  <span class="zone-row-label">{{ row.label }}</span>
                  <button
                    v-for="cell in row.cells"
                    :key="cell.id"
                    type="button"
                    class="zone-cell"
                    :class="{ chosen: agentView.objective.preferenceZone === cell.id }"
                    :aria-label="'偏好区域：' + cell.label"
                    :aria-pressed="agentView.objective.preferenceZone === cell.id"
                    :title="cell.label"
                    @click="onPreference(cell.id)"
                  >
                    {{ cell.short }}
                  </button>
                </template>
              </div>
              <button
                type="button"
                class="zone-any"
                :class="{ chosen: agentView.objective.preferenceZone === 'ANY' }"
                :aria-pressed="agentView.objective.preferenceZone === 'ANY'"
                @click="onPreference('ANY')"
              >
                不限区域（按固定行列顺序）
              </button>
            </div>

            <div class="pref-block">
              <div class="pref-title">
                <span>可协商的替代坐法</span><small>仅无三连座时询问</small>
              </div>
              <div class="kind-toggles" role="group" aria-label="允许的替代坐法">
                <button
                  type="button"
                  class="kind-toggle"
                  :class="{ on: agentView.objective.allowGap }"
                  :aria-pressed="agentView.objective.allowGap"
                  @click="onToggleKind('GAP')"
                >
                  <span class="toggle-box"
                    ><Glyph v-if="agentView.objective.allowGap" name="Check" :size="12"
                  /></span>
                  <span><b>同排隔一席</b><small>4 连真实座位中隔 1 席</small></span>
                </button>
                <button
                  type="button"
                  class="kind-toggle"
                  :class="{ on: agentView.objective.allowSplit }"
                  :aria-pressed="agentView.objective.allowSplit"
                  @click="onToggleKind('SPLIT')"
                >
                  <span class="toggle-box"
                    ><Glyph v-if="agentView.objective.allowSplit" name="Check" :size="12"
                  /></span>
                  <span><b>前后排 2+1</b><small>相邻两排 L 形三席</small></span>
                </button>
              </div>
            </div>
          </div>

          <div class="result-card" :class="'tone-' + agentView.stateTone" aria-live="polite">
            <div class="result-top">
              <span class="result-kicker">{{ resultKicker }}</span>
              <span
                v-if="agentView.plan"
                class="kind-chip"
                :class="{ pending: agentView.planMode === 'PENDING' }"
              >
                <i />{{ kindLabel(agentView.plan.kind) }}
              </span>
            </div>
            <h3>{{ agentView.explanation.title }}</h3>
            <p class="result-summary">{{ agentView.explanation.summary }}</p>
            <ul v-if="agentView.explanation.reasons.length" class="reasons">
              <li v-for="(reason, index) in agentView.explanation.reasons" :key="index">
                {{ reason }}
              </li>
            </ul>
            <p v-if="agentView.explanation.compareNote" class="compare-note">
              {{ agentView.explanation.compareNote }}
            </p>
            <p v-if="agentView.explanation.memoryNote" class="memory-note">
              <Glyph name="CollectionTag" :size="14" />{{ agentView.explanation.memoryNote }}
            </p>

            <div v-if="agentView.state === 'ACTIVE' && agentView.plan" class="result-actions">
              <button
                v-if="agentView.plan.status === 'recommended'"
                type="button"
                class="btn primary"
                @click="onAcknowledge"
              >
                <Glyph name="Check" :size="16" />确认采用这个方案
              </button>
              <span v-else class="adopted-chip"
                ><Glyph name="CircleCheck" :size="16" />已确认采用 · 仅确认意向，不预留座位</span
              >
            </div>

            <template v-if="agentView.state === 'NEGOTIATING' && agentView.plan">
              <div class="result-actions negotiation">
                <button type="button" class="btn primary" @click="onAcceptPending">
                  <Glyph name="Check" :size="16" />采用这个方案
                </button>
                <button type="button" class="btn" @click="onReject('strict_only')">
                  只等同排三连座
                </button>
                <button type="button" class="btn ghost reject-one" @click="onReject('candidate')">
                  不接受这组
                </button>
              </div>
              <div v-if="agentView.alternatives.length > 1" class="alternatives">
                <p class="sub-label">
                  其他可行坐法（共 {{ agentView.alternatives.length }} 组，点选切换待确认提议）
                </p>
                <button
                  v-for="alt in agentView.alternatives"
                  :key="alt.signature"
                  type="button"
                  class="alt-row"
                  :class="{ selected: alt.selected }"
                  :disabled="alt.selected"
                  @click="onSelectAlternative(alt.signature)"
                >
                  <span class="alt-rank">{{ alt.rank }}</span>
                  <span class="alt-text"
                    ><b>{{ alt.kindLabel }}</b
                    ><small>{{ alt.zoneText }} · 保留 {{ alt.overlap }} 席</small></span
                  >
                  <span class="alt-state">{{ alt.selected ? '当前提议' : '换成这组' }}</span>
                </button>
              </div>
            </template>

            <div v-if="agentView.state === 'ENDED'" class="result-actions">
              <button
                v-if="agentView.endedReason === 'CANCELLED'"
                type="button"
                class="btn primary"
                @click="onRestartTask"
              >
                <Glyph name="Refresh" :size="15" />重新开始规划
              </button>
              <button v-else type="button" class="btn primary" @click="onRecheckClosed">
                <Glyph name="Refresh" :size="15" />重新检查教室
              </button>
            </div>
          </div>

          <div class="counts-strip" aria-label="本轮求解统计">
            <div>
              <b>{{ countsDisplay.eligible }}</b
              ><span>明确可用</span>
            </div>
            <div>
              <b>{{ countsDisplay.pending }}</b
              ><span>待确认</span>
            </div>
            <div>
              <b>{{ countsDisplay.strict }}</b
              ><span>三连</span>
            </div>
            <div>
              <b>{{ countsDisplay.gap }}</b
              ><span>隔位</span>
            </div>
            <div>
              <b>{{ countsDisplay.split }}</b
              ><span>前后排</span>
            </div>
          </div>

          <details class="memory-box">
            <summary>
              <span><Glyph name="CollectionTag" :size="15" />偏好记忆</span>
              <small>{{
                agentView.memory.remember ? '仅保存在本机浏览器' : '仅本次会话，不落盘'
              }}</small>
            </summary>
            <div class="memory-body">
              <label class="remember-row">
                <input
                  type="checkbox"
                  :checked="agentView.memory.remember"
                  @change="onToggleRemember"
                />
                <span>在本机记住偏好与协商反馈（不含身份信息）</span>
              </label>
              <div v-if="learningList.length" class="learned-list">
                <span v-for="note in learningList" :key="note.kind" class="learn-chip">{{
                  note.text
                }}</span>
              </div>
              <p v-else class="muted small">
                还没有接受或拒绝记录。你的协商反馈会成为未来候选并列时的轻量排序参考，不会永久封禁某种坐法。
              </p>
              <button type="button" class="link-btn" @click="onResetMemory">重置为默认偏好</button>
            </div>
          </details>

          <div class="trace-box">
            <div class="trace-head">
              <h3><Glyph name="DataAnalysis" :size="16" />决策轨迹</h3>
              <button
                v-if="agentView.trace.length > 4"
                type="button"
                class="link-btn"
                @click="traceExpanded = !traceExpanded"
              >
                {{ traceExpanded ? '收起' : `展开全部 ${agentView.trace.length} 条` }}
              </button>
            </div>
            <ol class="trace-list">
              <li v-for="entry in traceShown" :key="entry.id" :class="'trace-' + entry.tone">
                <span class="phase-tag" :class="'phase-' + entry.phase">{{
                  phaseLabel(entry.phase)
                }}</span>
                <div class="trace-text">
                  <b>{{ entry.title }}</b>
                  <p>{{ entry.detail }}</p>
                </div>
                <time :datetime="entry.at">{{ traceTime(entry.at) }}</time>
              </li>
              <li v-if="!agentView.trace.length" class="trace-empty">
                收到有效快照后，这里会记录每一步感知、校验、决策与行动。
              </li>
            </ol>
          </div>

          <div class="agent-foot">
            <button
              v-if="agentView.state !== 'ENDED'"
              type="button"
              class="link-btn subtle"
              @click="onCancelTask"
            >
              结束本次规划
            </button>
            <span>只提供建议与确认，不预留座位、不自动提交反馈</span>
          </div>
        </section>
      </aside>

      <section
        v-if="detail && seats.length"
        class="panel padded selection"
        :class="{ active: Boolean(selectedSeat) }"
        aria-label="单座反馈入口"
      >
        <template v-if="selectedSeat">
          <div class="selection-main">
            <div class="selection-head">
              <p class="eyebrow">已选单座 · 反馈入口</p>
              <h3>
                <Glyph name="Aim" :size="18" />{{
                  selectedSeat ? seatPresentation(selectedSeat).label : ''
                }}
              </h3>
            </div>
            <div class="selection-buttons">
              <button
                type="button"
                class="btn primary repair-btn"
                data-testid="open-repair"
                :disabled="connection !== 'connected' || !pageId || !detail"
                @click="openRepairForSelected"
              >
                <Glyph name="Warning" :size="16" />{{
                  connection !== 'connected' || !pageId ? '连接恢复后可报修' : '位置有问题'
                }}
              </button>
              <button
                type="button"
                class="btn feedback-btn"
                :disabled="!canFeedback || feedbackBusy"
                @click="openFeedback"
              >
                <Glyph name="ChatDotSquare" :size="17" />{{
                  feedbackBusy ? '正在打开…' : '反馈此座位'
                }}
              </button>
              <button type="button" class="link-btn" @click="selectedKey = null">取消选择</button>
            </div>
          </div>
          <p v-if="restrictionNote(selectedSeat)" class="alert compact-alert">
            {{ restrictionNote(selectedSeat) }}
          </p>
          <p v-else-if="!canFeedback" class="muted selection-tip">
            仅已确认可推荐空座可以反馈；当前连接或数据状态不允许签发反馈上下文。
          </p>
          <p v-else class="muted selection-tip">
            “位置有问题”可整理现场描述、上报或本次避开换座；旧版单座反馈仍保留。两者都由你确认后才会提交，Agent
            不会自动发起。
          </p>
          <p v-if="feedbackError" role="alert" class="error-text">{{ feedbackError }}</p>
        </template>
        <div v-else class="selection-placeholder">
          <span class="sel-icon"><Glyph name="ChatDotSquare" :size="19" /></span>
          <div>
            <b>点选图上的座位，可报修现场问题、避开换座或发起单座反馈</b>
            <p class="muted">
              座位图仅供参考，不预留座位。只有已确认空闲且未受限的单座可上报；已锁或有人占用的座位可先避开换座。
            </p>
          </div>
        </div>
      </section>

      <section v-if="agentView.state === 'LAYOUT_UNSUPPORTED'" class="panel padded note-panel">
        <p class="eyebrow">普通教室视图</p>
        <h3>当前布局尚未校准连座模型</h3>
        <p class="muted">
          这里保留 D 模块的普通座位图、单座反馈与现场报修流程。Agent
          不会按屏幕距离或座位总数猜测相邻关系，因此自动选座保持停用；已校准的教室可体验三人同行规划、避让与协商。
        </p>
      </section>
    </div>

    <RepairSheet
      v-if="repairOpen && (repairView.hasActiveTask || repairView.myTickets.length > 0)"
      :view="repairView"
      :seats="seats"
      :original-seat="repairOriginalSeat"
      :avoided="repairAvoided"
      :planner-available="plannerAvailable"
      :avoid-unavailable-reason="plannerUnavailableReason"
      :can-avoid="canAvoidRepair"
      :report-eligible="repairReportEligibility.eligible"
      :report-eligible-reason="repairReportEligibility.reason"
      :can-confirm="repairCanConfirm"
      :confirm-block-reason="repairConfirmBlockReason"
      :action-error="repairActionError"
      :history-only="!repairView.hasActiveTask"
      @close="repairOpen = false"
      @input-text="onRepairInput"
      @analyze="analyzeRepairInput"
      @select-type="onRepairSelectType"
      @edit-description="onRepairDescription"
      @toggle-keep-peers="onRepairToggleKeepPeers"
      @confirm-report="confirmRepairReport"
      @retry-same="retryRepairUnknown"
      @verify-unknown="verifyRepairUnknown"
      @avoid-and-switch="onRepairAvoidAndSwitch"
      @undo-avoid="onRepairUndoAvoid"
      @discard-draft="onRepairDiscard"
      @refresh-mine="refreshRepairMine"
    />
  </div>
</template>

<style scoped>
.room-page {
  padding-bottom: 8px;
}
.room-heading {
  display: grid;
  gap: 10px;
  margin-bottom: 14px;
}
.heading-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}
.heading-actions .back {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 44px;
  margin: 0;
  padding: 4px 4px 4px 0;
  background: none;
  color: #496860;
  font-size: 14px;
  font-weight: 500;
}
.heading-actions .back:hover {
  color: var(--teal);
}
.heading-main {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 10px 20px;
}
.room-info {
  min-width: 0;
}
.location {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  margin-top: 3px;
  font-size: 28px;
  letter-spacing: -0.03em;
}
.location span + span {
  border-left: 1px solid #cbdad4;
  padding-left: 14px;
}
.context {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  margin-top: 5px;
  font-size: 13.5px;
}
.context span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.heading-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.heading-meta .capture {
  font-size: 13px;
}
.mini-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.room-alert {
  margin-bottom: 12px;
  line-height: 1.6;
}

.workspace {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 398px;
  grid-template-areas: 'map agent' 'selection agent';
  gap: 16px 18px;
  align-items: start;
}
.map-panel {
  grid-area: map;
  min-width: 0;
  display: grid;
  gap: 4px;
  align-content: start;
}
.map-blank {
  min-height: 280px;
}
.map-top {
  align-items: flex-start;
  gap: 10px;
}
.map-top h2 {
  font-size: 20px;
}
.map-top h2 span {
  font-weight: 400;
  margin-left: 7px;
  font-size: 14px;
}
.map-sub {
  margin-top: 3px;
  font-size: 12.5px !important;
}
.availability {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  color: #0b5b4d;
  font-size: 13.5px;
  font-weight: 600;
  white-space: nowrap;
}
.availability b {
  font-size: 26px;
  line-height: 1.1;
  font-weight: 750;
  letter-spacing: -0.02em;
}
.map-status {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 8px;
  padding: 7px 10px;
  border-radius: 10px;
  background: #f1f7f5;
  color: #315c54;
  font-size: 13px;
  font-weight: 600;
  border: 1px solid #e0ebe7;
}
.map-status i {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #2c8d78;
  flex-shrink: 0;
}
.map-status small {
  font-weight: 400;
  color: var(--muted);
  margin-left: auto;
  font-size: 12px;
}
.map-status.tone-good {
  background: #e9f8f1;
  border-color: #c5e7d7;
  color: #075c49;
}
.map-status.tone-good i {
  background: #0b8a6a;
  box-shadow: 0 0 0 3px #0b8a6a1f;
}
.map-status.tone-warn {
  background: #fff5e6;
  border-color: #f0d6ab;
  color: #84480a;
}
.map-status.tone-warn i {
  background: #ce7a16;
  box-shadow: 0 0 0 3px #ce7a161f;
}
.map-status.tone-info {
  background: #eef5fc;
  border-color: #d3e1f2;
  color: #2b5788;
}
.map-status.tone-info i {
  background: #4678b4;
}
.map-status.tone-danger {
  background: #fdefea;
  border-color: #f0c9be;
  color: #953b28;
}
.map-status.tone-danger i {
  background: #b64a34;
}
.map-status.tone-muted {
  background: #f1f4f4;
  color: #5d6e6f;
}
.map-status.tone-muted i {
  background: #869797;
}
.repair-dock {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 10px;
  border-radius: 11px;
  border: 1px solid #edd0a4;
  background: #fff8ed;
  color: #7d440b;
  font-size: 12.5px;
}
.repair-dock.tone-good {
  border-color: #bfe5d5;
  background: #eefaf4;
  color: #065c48;
}
.repair-dock.tone-info {
  border-color: #cbdcf0;
  background: #eff6fd;
  color: #2b5788;
}
.dock-mark {
  display: grid;
  place-items: center;
  width: 26px;
  height: 26px;
  border-radius: 8px;
  background: #b45309;
  color: white;
  font-size: 12px;
  font-weight: 750;
  flex-shrink: 0;
}
.repair-dock.tone-good .dock-mark {
  background: #0b7a5f;
}
.repair-dock.tone-info .dock-mark {
  background: #3b6da4;
}
.dock-text {
  display: grid;
  gap: 1px;
  min-width: 0;
  flex: 1;
}
.dock-text b {
  font-size: 12.5px;
  font-weight: 700;
  line-height: 1.4;
}
.dock-text small {
  font-size: 11px;
  line-height: 1.45;
  color: #7a6a55;
  overflow-wrap: anywhere;
}
.repair-dock.tone-good .dock-text small,
.repair-dock.tone-info .dock-text small {
  color: #5c756e;
}
.dock-btn {
  min-height: 44px;
  padding: 5px 10px;
  font-size: 12px;
  white-space: nowrap;
  flex-shrink: 0;
}
.dock-note {
  font-size: 11.5px;
  font-weight: 600;
  max-width: 46%;
  text-align: right;
  line-height: 1.4;
}

.agent-column {
  grid-area: agent;
  min-width: 0;
  position: sticky;
  top: 88px;
}
.agent-panel {
  padding: 18px;
  display: grid;
  gap: 13px;
  max-height: calc(100vh - 106px);
  overflow-y: auto;
  scrollbar-width: thin;
  scrollbar-color: #b9cdc7 transparent;
}
.agent-head {
  display: flex;
  align-items: center;
  gap: 10px;
}
.agent-mark {
  width: 40px;
  height: 40px;
  flex-shrink: 0;
  display: grid;
  place-items: center;
  border-radius: 13px;
  background: linear-gradient(145deg, #0b6d5a, #004f41);
  color: #d7f4e8;
  box-shadow: 0 6px 14px -8px #004f41aa;
}
.agent-mark svg {
  width: 25px;
  height: 25px;
}
.agent-title {
  min-width: 0;
  display: grid;
  gap: 1px;
}
.agent-title .eyebrow {
  font-size: 9.5px;
  letter-spacing: 0.11em;
}
.agent-title h2 {
  font-size: 19px;
  letter-spacing: -0.02em;
}
.state-pill {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 9px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
  background: #eef3f2;
  color: #52676a;
}
.state-pill i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.state-pill.tone-good {
  background: #def5e9;
  color: #076048;
}
.state-pill.tone-warn {
  background: #fff0d8;
  color: #8a4908;
}
.state-pill.tone-info {
  background: #e7f0fb;
  color: #2b5a8c;
}
.state-pill.tone-danger {
  background: #fdeae4;
  color: #9a3723;
}
.state-detail {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;
  margin-top: -4px;
  color: #5d706d;
  font-size: 12.5px;
}
.group-badge {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 7px;
  border-radius: 6px;
  background: #edf4f1;
  color: #315f56;
  font-size: 11.5px;
  font-weight: 650;
}
.prefs {
  display: grid;
  gap: 11px;
  padding: 12px;
  border-radius: 14px;
  background: #f7faf9;
  border: 1px solid #e3ece9;
}
.pref-block {
  display: grid;
  gap: 6px;
  min-width: 0;
}
.pref-title {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  font-size: 12.5px;
  font-weight: 700;
  color: #3e5b55;
}
.pref-title b {
  color: var(--teal);
  font-size: 12.5px;
}
.pref-title small {
  font-weight: 400;
  color: var(--muted);
  font-size: 11.5px;
}
.zone-grid {
  display: grid;
  grid-template-columns: 32px repeat(3, minmax(0, 1fr));
  gap: 4px;
  align-items: center;
}
.zone-corner {
  width: 100%;
  height: 100%;
}
.zone-col-label,
.zone-row-label {
  font-size: 11px;
  color: #738581;
  text-align: center;
}
.zone-row-label {
  text-align: left;
  padding-left: 2px;
  font-weight: 600;
}
.zone-cell {
  min-height: 38px;
  border-radius: 9px;
  background: white;
  border: 1px solid #d9e6e1;
  color: #48625c;
  font-size: 12.5px;
  font-weight: 600;
  transition: all 0.12s;
}
.zone-cell:hover {
  border-color: #8ebfaf;
  color: #075746;
}
.zone-cell.chosen {
  background: var(--teal);
  border-color: var(--teal);
  color: white;
  box-shadow: 0 4px 10px -6px #006d59;
}
.zone-any {
  min-height: 36px;
  padding: 5px 8px;
  border-radius: 9px;
  border: 1px dashed #c7d9d3;
  background: transparent;
  color: #5c716c;
  font-size: 12px;
  font-weight: 500;
}
.zone-any:hover {
  border-color: #7eb5a4;
}
.zone-any.chosen {
  border-style: solid;
  border-color: var(--teal);
  background: #e5f4ee;
  color: #075c4b;
  font-weight: 650;
}
.kind-toggles {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
}
.kind-toggle {
  display: flex;
  align-items: center;
  gap: 7px;
  min-height: 46px;
  padding: 6px 8px;
  border-radius: 10px;
  border: 1px solid #dbe7e3;
  background: white;
  text-align: left;
  color: #556a65;
}
.kind-toggle:hover {
  border-color: #96c4b4;
}
.kind-toggle.on {
  border-color: #a9d3c5;
  background: #eef8f4;
  color: #0b5748;
}
.toggle-box {
  width: 18px;
  height: 18px;
  border-radius: 5px;
  border: 1.5px solid #9bb4ad;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: white;
  color: white;
}
.kind-toggle.on .toggle-box {
  background: var(--teal);
  border-color: var(--teal);
}
.kind-toggle b {
  display: block;
  font-size: 12.5px;
  font-weight: 650;
  line-height: 1.3;
}
.kind-toggle small {
  display: block;
  font-size: 10.5px;
  color: #6f827e;
  margin-top: 1px;
  line-height: 1.35;
}

.result-card {
  display: grid;
  gap: 7px;
  padding: 14px;
  border-radius: 15px;
  border: 1px solid #d9e8e2;
  background: linear-gradient(165deg, #ffffff 0%, #f6fbf9 100%);
}
.result-card.tone-good {
  border-color: #bfe5d5;
  background: linear-gradient(165deg, #f8fffc 0%, #ebf9f3 100%);
}
.result-card.tone-warn {
  border-color: #f0d3a3;
  background: linear-gradient(165deg, #fffdf9 0%, #fff4e2 100%);
}
.result-card.tone-info {
  border-color: #cbdcef;
  background: linear-gradient(165deg, #fbfdff 0%, #eff5fc 100%);
}
.result-card.tone-danger {
  border-color: #efc7bd;
  background: linear-gradient(165deg, #fffbf9 0%, #fdf0eb 100%);
}
.result-card.tone-muted {
  border-color: #dbe4e3;
  background: #f7f9f9;
}
.result-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.result-kicker {
  font-size: 11px;
  font-weight: 750;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: #5f7771;
}
.result-card.tone-good .result-kicker {
  color: #087159;
}
.result-card.tone-warn .result-kicker {
  color: #a65a0b;
}
.result-card.tone-danger .result-kicker {
  color: #a43e2a;
}
.kind-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border-radius: 999px;
  background: white;
  border: 1px solid #cfe2db;
  font-size: 11.5px;
  font-weight: 700;
  color: #0d5b4c;
  white-space: nowrap;
}
.kind-chip i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.kind-chip.pending {
  border-color: #e5bd82;
  color: #8a4b09;
  background: #fffaf0;
}
.result-card h3 {
  font-size: 17px;
  line-height: 1.38;
  letter-spacing: -0.015em;
}
.result-summary {
  font-size: 13.5px;
  line-height: 1.65;
  color: #2f4a45;
}
.reasons {
  margin: 0;
  padding: 0;
  list-style: none;
  display: grid;
  gap: 4px;
}
.reasons li {
  position: relative;
  padding-left: 12px;
  font-size: 12px;
  line-height: 1.55;
  color: #566d68;
}
.reasons li::before {
  content: '';
  position: absolute;
  left: 2px;
  top: 7px;
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: #79a396;
}
.compare-note {
  padding-top: 6px;
  border-top: 1px dashed #d3e2dd;
  font-size: 11.5px;
  color: #657b76;
  line-height: 1.5;
}
.memory-note {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  padding: 6px 8px;
  border-radius: 8px;
  background: #ffffffb8;
  font-size: 11.5px;
  color: #5c716b;
  line-height: 1.5;
}
.memory-note :deep(.el-icon) {
  margin-top: 2px;
  flex-shrink: 0;
  color: var(--teal);
}
.result-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  margin-top: 3px;
}
.result-actions .btn {
  min-height: 40px;
  padding: 8px 12px;
  font-size: 13px;
}
.result-actions.negotiation .primary {
  flex: 1 1 100%;
  min-height: 44px;
}
.result-actions.negotiation .btn:not(.primary) {
  flex: 1 1 45%;
}
.result-actions .reject-one {
  flex-basis: 100% !important;
  min-height: 34px !important;
  padding: 3px 8px !important;
  font-size: 12px !important;
}
.adopted-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  padding: 8px 10px;
  border-radius: 10px;
  background: #e2f5ec;
  color: #075d48;
  font-size: 12.5px;
  font-weight: 650;
}
.alternatives {
  display: grid;
  gap: 5px;
  padding-top: 8px;
  border-top: 1px dashed #e2cda9;
}
.sub-label {
  font-size: 11.5px;
  color: #7a5a2d;
  font-weight: 600;
}
.alt-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-height: 44px;
  padding: 6px 8px;
  border-radius: 10px;
  border: 1px solid #e4d3b8;
  background: #fffdf8;
  text-align: left;
  color: #4c5f5a;
}
.alt-row:hover:not(:disabled) {
  border-color: #bd975a;
  background: #fff9ee;
}
.alt-row.selected {
  border-color: #d09a4e;
  background: #fff5e3;
  opacity: 1;
}
.alt-row:disabled {
  cursor: default;
}
.alt-rank {
  width: 22px;
  height: 22px;
  border-radius: 7px;
  display: grid;
  place-items: center;
  background: #f1e5d1;
  color: #7d5118;
  font-size: 11px;
  font-weight: 750;
  flex-shrink: 0;
}
.alt-row.selected .alt-rank {
  background: #c68024;
  color: white;
}
.alt-text {
  display: grid;
  gap: 1px;
  flex: 1;
  min-width: 0;
}
.alt-text b {
  font-size: 12.5px;
  font-weight: 650;
}
.alt-text small {
  font-size: 11px;
  color: #72827e;
}
.alt-state {
  font-size: 11px;
  font-weight: 650;
  color: #95540d;
  white-space: nowrap;
}

.counts-strip {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 4px;
  padding: 8px 6px;
  border-radius: 12px;
  background: #f5f9f8;
  border: 1px solid #e4eeeb;
}
.counts-strip div {
  display: grid;
  justify-items: center;
  gap: 1px;
  min-width: 0;
}
.counts-strip b {
  font-size: 17px;
  line-height: 1.2;
  font-weight: 750;
  color: #173f37;
  font-variant-numeric: tabular-nums;
}
.counts-strip span {
  font-size: 10.5px;
  color: #738581;
  white-space: nowrap;
}
.memory-box {
  border: 1px solid #e2ece9;
  border-radius: 12px;
  background: #fbfdfc;
  overflow: hidden;
}
.memory-box summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 9px 11px;
  cursor: pointer;
  list-style: none;
  min-height: 42px;
}
.memory-box summary::-webkit-details-marker {
  display: none;
}
.memory-box summary > span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 700;
  color: #385a53;
}
.memory-box summary small {
  font-size: 11px;
  color: var(--muted);
}
.memory-box summary::after {
  content: '＋';
  font-size: 12px;
  color: #76918a;
}
.memory-box[open] summary::after {
  content: '－';
}
.memory-body {
  display: grid;
  gap: 8px;
  padding: 0 11px 11px;
}
.remember-row {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  font-size: 12px;
  line-height: 1.5;
  color: #536a64;
  cursor: pointer;
}
.remember-row input {
  width: 16px;
  height: 16px;
  margin-top: 1px;
  accent-color: var(--teal);
  flex-shrink: 0;
}
.learned-list {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.learn-chip {
  padding: 3px 7px;
  border-radius: 7px;
  background: #eaf4ef;
  color: #175b4c;
  font-size: 11.5px;
  font-weight: 600;
}

.trace-box {
  display: grid;
  gap: 7px;
}
.trace-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.trace-head h3 {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13.5px;
}
.trace-head .link-btn {
  min-height: 30px;
  font-size: 12px;
}
.trace-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 0;
  max-height: 250px;
  overflow-y: auto;
  scrollbar-width: thin;
}
.trace-list li {
  position: relative;
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: 6px 8px;
  align-items: flex-start;
  padding: 7px 0;
  border-bottom: 1px dashed #e7efec;
}
.trace-list li:last-child {
  border-bottom: 0;
}
.phase-tag {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 34px;
  padding: 2px 5px;
  border-radius: 6px;
  font-size: 10.5px;
  font-weight: 700;
  background: #eef3f2;
  color: #506864;
  margin-top: 1px;
}
.phase-PERCEIVE {
  background: #e8f1fb;
  color: #2f5f93;
}
.phase-CHECK {
  background: #fff1dd;
  color: #8a5411;
}
.phase-DECIDE {
  background: #e9f5ef;
  color: #17604f;
}
.phase-ACT {
  background: #e2f5eb;
  color: #07624d;
}
.phase-MEMORY {
  background: #f0eafa;
  color: #604384;
}
.trace-text {
  min-width: 0;
}
.trace-text b {
  display: block;
  font-size: 12px;
  font-weight: 650;
  color: #29433e;
  line-height: 1.45;
}
.trace-text p {
  margin-top: 1px;
  font-size: 11.5px;
  line-height: 1.5;
  color: #6b7f7a;
  overflow-wrap: anywhere;
}
.trace-list time {
  font-size: 10.5px;
  color: #8d9d99;
  font-variant-numeric: tabular-nums;
  margin-top: 2px;
}
.trace-empty {
  display: block !important;
  padding: 10px 2px;
  color: #83938f;
  font-size: 12px;
  line-height: 1.6;
}
.agent-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 4px 10px;
  padding-top: 6px;
  border-top: 1px solid #eef3f1;
  color: #8a9996;
  font-size: 11px;
  line-height: 1.45;
}
.agent-foot .link-btn {
  min-height: 30px;
  font-size: 12px;
}

.selection {
  grid-area: selection;
  min-width: 0;
  display: grid;
  gap: 7px;
  padding: 15px 18px !important;
}
.selection-placeholder {
  display: flex;
  align-items: center;
  gap: 11px;
}
.sel-icon {
  width: 36px;
  height: 36px;
  flex-shrink: 0;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: #eaf4f0;
  color: var(--teal);
}
.selection-placeholder b {
  display: block;
  font-size: 13.5px;
  font-weight: 650;
}
.selection-placeholder p {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.55;
}
.selection-main {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
}
.selection-head .eyebrow {
  font-size: 10px;
}
.selection-head h3 {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 2px;
  font-size: 17px;
}
.selection-buttons {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
}
.selection-buttons .link-btn {
  min-height: 44px;
  padding-inline: 6px;
}
.feedback-btn,
.repair-btn {
  min-height: 44px;
  padding: 8px 13px;
  font-size: 13.5px;
}
.repair-btn {
  background: #a84a0a;
  border-color: #a84a0a;
}
.repair-btn:hover:not(:disabled) {
  background: #8e3d06;
  border-color: #8e3d06;
}
.repair-btn:disabled {
  background: #c7b29f;
  border-color: #c7b29f;
  color: #fff9f2;
}
.selection-tip {
  font-size: 12px;
  line-height: 1.55;
}
.compact-alert {
  margin: 0 !important;
  padding: 7px 10px !important;
  font-size: 12.5px;
}

.note-panel {
  display: grid;
  gap: 6px;
}
.note-panel h3 {
  font-size: 16px;
}
.note-panel p {
  font-size: 12.5px;
  line-height: 1.65;
}

@media (max-width: 1120px) {
  .workspace {
    grid-template-columns: minmax(0, 1fr) 360px;
  }
  .agent-panel {
    padding: 15px;
  }
}
@media (max-width: 1000px) {
  .workspace {
    grid-template-columns: minmax(0, 1fr);
    grid-template-areas: 'map' 'agent' 'selection';
  }
  .agent-column {
    position: static;
  }
  .agent-panel {
    max-height: none;
    overflow: visible;
  }
}
@media (max-width: 760px) {
  .room-heading {
    gap: 6px;
    margin-bottom: 10px;
  }
  .heading-main {
    align-items: flex-start;
  }
  .location {
    font-size: 22px;
    gap: 3px 9px;
  }
  .location span + span {
    padding-left: 9px;
  }
  .heading-meta {
    gap: 6px;
  }
  .heading-meta .capture {
    display: none;
  }
  .room-alert {
    font-size: 13px;
    padding: 9px 11px;
    margin-bottom: 10px;
  }
  .workspace {
    gap: 11px;
  }
  .map-panel {
    padding: 12px !important;
  }
  .map-top {
    flex-wrap: wrap;
  }
  .map-status small {
    margin-left: 0;
  }
  .agent-panel {
    padding: 14px !important;
    gap: 11px;
  }
  .prefs {
    padding: 10px;
  }
  .zone-cell {
    min-height: 44px;
  }
  .zone-any {
    min-height: 44px;
  }
  .kind-toggle {
    min-height: 48px;
  }
  .result-actions .btn {
    min-height: 44px;
  }
  .result-actions .reject-one {
    min-height: 40px !important;
  }
  .dock-btn {
    min-height: 44px;
  }
  .repair-dock {
    align-items: flex-start;
    flex-wrap: wrap;
  }
  .repair-dock .dock-text {
    flex-basis: calc(100% - 40px);
  }
  .dock-btn {
    margin-left: 35px;
  }
  .room-page:has(.selection.active) {
    padding-bottom: 132px;
  }
  .selection {
    padding: 13px 14px !important;
  }
  .selection.active {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    z-index: 35;
    border-radius: 16px 16px 0 0;
    padding: 10px 12px calc(10px + env(safe-area-inset-bottom)) !important;
    box-shadow: 0 -8px 30px #173e3526;
    max-height: 46vh;
    overflow-y: auto;
    border-bottom: 0;
    background: #fffffff7;
    backdrop-filter: blur(10px);
  }
  .selection.active .selection-main {
    flex-wrap: nowrap;
    align-items: center;
    gap: 6px;
  }
  .selection.active .selection-head {
    flex: 1 1 44px;
    min-width: 0;
  }
  .selection.active .selection-head .eyebrow {
    display: none;
  }
  .selection.active .selection-head h3 {
    margin: 0;
    font-size: 14px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .selection.active .selection-buttons {
    flex-wrap: nowrap;
    flex-shrink: 0;
    gap: 5px;
  }
  .selection.active .selection-tip {
    display: none;
  }
  .selection.active .feedback-btn,
  .selection.active .repair-btn {
    min-height: 44px;
    padding: 7px 9px;
    font-size: 12.5px;
    white-space: nowrap;
    gap: 3px;
  }
  .selection.active .selection-buttons :deep(.el-icon) {
    display: none;
  }
  .selection.active .selection-buttons .link-btn {
    min-height: 44px;
    padding-inline: 2px;
    font-size: 12px;
  }
  .selection.active .compact-alert {
    margin-top: 2px !important;
  }
}
@media (max-width: 380px) {
  .agent-head {
    flex-wrap: wrap;
  }
  .state-pill {
    margin-left: 0;
  }
  .kind-toggles {
    grid-template-columns: minmax(0, 1fr);
  }
  .counts-strip b {
    font-size: 15px;
  }
}
</style>

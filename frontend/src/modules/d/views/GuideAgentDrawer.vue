<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import { useSessionStore } from '@/stores/session'
import Glyph from '@/studio/Glyph.vue'
import {
  REGION_OPTIONS,
  SeatGuideAgent,
  createSeatGuideAgent,
  loadGuideMemory,
  saveGuideMemory,
  type GuideMemory,
  type GuidePlanView,
  type GuideQuestionOptionId,
  type GuideTraceEntry,
  type GuideView,
  type PriorityLevel,
  type RegionPreference,
} from '../agent/v3'
import {
  fetchModelStatus,
  parseModelPreference,
  parseModelRepair,
  testModelConnection,
  type ModelStatusData,
} from '../modelApi'
import { buildPreferencePreview, type PreferencePreview } from '../modelPreference'
import RepairSheet from '../repair/RepairSheet.vue'
import { createRepairApiAdapter } from '../repair/api'
import { analyzeIssueText } from '../repair/issueParser'
import { sanitizeIssueDescription } from '../repair/sanitize'
import { RepairSession, type RepairView } from '../repair/repairSession'
import { isFeedbackEligible, seatPresentation, type SeatPoint } from '../rules'
import { ticketStatusLabel, type BindingValidation, type RepairBindingSnapshot } from '../repair/types'
import type { MapPlanOverlay } from '../planOverlay'

export interface GuideSnapshotInput {
  layoutVersion: number
  seats: SeatPoint[]
  latestCaptureTime: string | null
}

const props = defineProps<{
  open: boolean
  roomId: string
  date: string
  slot: string
  seats: SeatPoint[]
  layoutVersion: number | null
  latestCaptureTime: string | null
  connection: 'empty' | 'connecting' | 'connected' | 'reconnecting' | 'closed' | 'error'
  selectedSeat: SeatPoint | null
  pageId: string
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'map-state', value: { plans: MapPlanOverlay[]; avoided: string[]; seated: string[]; focus: string[] }): void
}>()

const session = useSessionStore()
const storage = typeof window !== 'undefined' && window.localStorage ? window.localStorage : null

function createAgent(memory?: GuideMemory): SeatGuideAgent {
  return createSeatGuideAgent({
    roomId: props.roomId,
    date: props.date,
    slot: props.slot,
    memory: memory ?? loadGuideMemory(storage),
    onMemoryChange: (next: GuideMemory) => {
      saveGuideMemory(storage, next)
    },
  })
}

let agent: SeatGuideAgent = createAgent()
const agentView = ref<GuideView>(agent.getView())
const objective = computed(() => agentView.value.objective)
let latestCapture = ref<string | null>(null)

function syncAgent() {
  agentView.value = agent.getView()
}

const modelEnabled = ref(false)
const modelStatus = ref<ModelStatusData>({ configured: false, reason: 'MISSING' })
let modelEndpointMissing = false
const modelTesting = ref(false)
const modelTestNotice = ref('')
const modelTestError = ref('')
const preferenceBusy = ref(false)
const pendingPreference = ref<PreferencePreview | null>(null)
const pendingPreferenceText = ref('')
let preferenceModelSeq = 0
let preferenceAbort: AbortController | null = null
let repairModelAbort: AbortController | null = null

function resetPendingPreference(): void {
  pendingPreference.value = null
  pendingPreferenceText.value = ''
}

function cancelPreferenceModel(): void {
  preferenceModelSeq += 1
  if (preferenceAbort) {
    preferenceAbort.abort()
    preferenceAbort = null
  }
  preferenceBusy.value = false
}

async function refreshModelStatus(): Promise<void> {
  if (modelEndpointMissing) return
  try {
    const { data } = await fetchModelStatus()
    modelEndpointMissing = false
    modelStatus.value = data
  } catch (error) {
    if (error instanceof ApiError && [403, 404, 405].includes(error.status)) {
      modelEndpointMissing = true
    }
    modelStatus.value = { configured: false, reason: 'MISSING' }
  }
}

function modelFailureText(error: unknown): string {
  return error instanceof ApiError ? error.message : error instanceof Error ? error.message : '模型服务暂不可用'
}

function onToggleModel(): void {
  if (!modelStatus.value.configured) return
  const next = !modelEnabled.value
  modelEnabled.value = next
  modelTestNotice.value = ''
  modelTestError.value = ''
  if (!next) {
    cancelPreferenceModel()
    resetPendingPreference()
    if (repairModelAbort) {
      repairModelAbort.abort()
      repairModelAbort = null
    }
  }
}

async function onTestModel(): Promise<void> {
  if (modelTesting.value || !modelStatus.value.configured) return
  modelTesting.value = true
  modelTestNotice.value = ''
  modelTestError.value = ''
  try {
    const { data } = await testModelConnection()
    modelTestNotice.value = `连接正常（${data.durationMs} ms）`
  } catch (error) {
    modelTestError.value = `连接失败：${modelFailureText(error)}`
  } finally {
    modelTesting.value = false
  }
}

async function analyzeRepairForModelMode(sanitizedText: string) {
  if (!(modelEnabled.value && modelStatus.value.configured)) return analyzeIssueText(sanitizedText)
  const controller = new AbortController()
  repairModelAbort = controller
  const timer = setTimeout(() => controller.abort(), 2800)
  try {
    return await analyzeIssueText(sanitizedText, {
      adapter: {
        name: 'local-model-proxy',
        async parse(text: string) {
          const { data } = await parseModelRepair(text, controller.signal)
          if (!(modelEnabled.value && modelStatus.value.configured)) throw new Error('模型增强已关闭')
          return data
        },
      },
      timeoutMs: 3000,
    })
  } finally {
    clearTimeout(timer)
    if (repairModelAbort === controller) repairModelAbort = null
  }
}

function createRepairSession(): RepairSession {
  return new RepairSession({
    api: createRepairApiAdapter(),
    analyzer: (text: string) => analyzeRepairForModelMode(text),
  })
}

let repairSession: RepairSession = createRepairSession()
const repairView = ref<RepairView>(repairSession.getView())
const repairOpen = ref(false)
const repairActionError = ref('')

function syncRepair() {
  repairView.value = repairSession.getView()
}

const prefText = ref('')
const prefMessage = ref('')
const prefError = ref('')
const groupInput = ref(String(agentView.value.objective.groupSize))
const groupError = ref('')
const seatedInput = ref(String(agentView.value.objective.seatedCount))
const seatedError = ref('')
const actionError = ref('')
const focusKeys = ref<string[]>([])
const compactMode = ref(false)
const locateLabel = ref('')
let traceExpanded = ref(false)

watch(() => agentView.value.objective.groupSize, (value) => {
  groupInput.value = String(value)
})
watch(() => agentView.value.objective.seatedCount, (value) => {
  seatedInput.value = String(value)
})
watch(prefText, (value) => {
  if (pendingPreference.value && value.trim() !== pendingPreferenceText.value) resetPendingPreference()
})

function selectedCellId(): string | null {
  void agentView.value.revision
  return props.selectedSeat ? agent.cellIdForSeatKey(props.selectedSeat.seatKey) : null
}
const selectedAvoided = computed(() => {
  const seat = props.selectedSeat
  return Boolean(seat && agentView.value.avoidedSeatKeys.includes(seat.seatKey))
})
const selectedSeated = computed(() => {
  const seat = props.selectedSeat
  return Boolean(seat && agentView.value.seatedSeatKeys.includes(seat.seatKey))
})
const plannerAvailable = computed(() => ['ACTIVE', 'COMPARING', 'NEGOTIATING', 'WAITING'].includes(agentView.value.state))
const canToggleAvoid = computed(() => plannerAvailable.value && Boolean(props.selectedSeat) && Boolean(selectedCellId()))
const canToggleSeated = computed(() =>
  !['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.value.state) &&
  Boolean(props.selectedSeat) && Boolean(selectedCellId()),
)
const repairOriginalSeat = computed(() => {
  const active = repairView.value.active
  if (!active) return null
  return props.seats.find((seat) => seat.seatKey === active.originalSeatKey) ?? null
})
const repairAvoided = computed(() => {
  const active = repairView.value.active
  return Boolean(active) && agentView.value.avoidedCellIds.includes(active?.originalCellId ?? '')
})
const repairReportEligibility = computed<{ eligible: boolean; reason: string }>(() => {
  const active = repairView.value.active
  if (!active) return { eligible: false, reason: '尚未选择原故障座位。' }
  if (active.requiresRebind) {
    return { eligible: false, reason: active.bindingWarning ?? '页面已变化，请重新点选原故障座位确认报修对象。' }
  }
  if (props.connection !== 'connected' || !props.layoutVersion || !props.pageId) {
    return { eligible: false, reason: '实时连接未就绪或正在重连，请等待恢复后再上报。' }
  }
  if (
    active.pageId !== props.pageId ||
    active.layoutVersion !== props.layoutVersion ||
    active.roomId !== props.roomId ||
    active.date !== props.date ||
    active.slot !== props.slot
  ) {
    return { eligible: false, reason: '页面已换代或布局版本变化，请重新点选原故障座位确认报修对象。' }
  }
  const capture = props.latestCaptureTime ? Date.parse(props.latestCaptureTime) : Number.NaN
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
    if (active.submission.status === 'ACCEPTED') {
      return { label: `报修已受理 · ${ticketStatusLabel(active.submission.ticketStatus)}`, action: '查看报修' }
    }
    return { label: `报修草稿 · ${active.originalLabel}`, action: '继续核对' }
  }
  if (view.myTickets.length > 0) {
    const latest = view.myTickets[0]!
    return { label: `我的上报 ${latest.ticketNo} · ${ticketStatusLabel(latest.status)}`, action: '查看进度' }
  }
  return null
})

function repairEligibilityReason(seat: SeatPoint | null): string {
  if (!seat) return '原座不在当前页面中，请重新点选确认报修对象。'
  if (seat.displayState === 'OCCUPIED') return '原座当前显示“有人就座”，仅已确认空闲且未受限的原座可上报；可先避开或换座。'
  if (seat.displayState === 'RESERVED_BY_ITEM') return '原座当前为“物品占座”，仅已确认空闲且未受限的原座可上报；可先避开或换座。'
  if (seat.displayState === 'UNCONFIRMED') return '原座当前“暂未确认”，请等待新的有效观测后再上报；可先避开或换座。'
  if (seat.restricted === true) return '原座已被平台暂停推荐，暂不可上报（已锁不代表本人已有工单）；可先避开或换座。'
  if (typeof seat.restricted !== 'boolean') return '原座限制信息待核，暂不可上报；可先避开或换座。'
  return ''
}

function validateRepairBinding(binding: RepairBindingSnapshot): BindingValidation {
  if (binding.requiresRebind) {
    return { pageValid: false, pageInvalidReason: '页面已变化，请重新点选原故障座位确认报修对象。', eligible: false }
  }
  if (
    props.connection !== 'connected' || !props.layoutVersion || !props.pageId ||
    binding.pageId !== props.pageId || binding.layoutVersion !== props.layoutVersion ||
    binding.roomId !== props.roomId || binding.date !== props.date || binding.slot !== props.slot
  ) {
    return { pageValid: false, pageInvalidReason: '页面连接、教室、日期、时段或布局版本已变化，请重新核对原座。', eligible: false }
  }
  const capture = props.latestCaptureTime ? Date.parse(props.latestCaptureTime) : Number.NaN
  if (!Number.isFinite(capture) || Date.now() - capture > 90_000) {
    return { pageValid: false, pageInvalidReason: '当前观测已超过 90 秒有效期，请等待新的有效快照后再上报。', eligible: false }
  }
  const seat = props.seats.find((item) => item.seatKey === binding.originalSeatKey)
  if (!seat) return { pageValid: false, pageInvalidReason: '原座临时键已失效，请重新点选原故障座位。', eligible: false }
  const reason = repairEligibilityReason(seat)
  if (reason) return { pageValid: true, eligibilityReason: reason, eligible: false }
  return { pageValid: true, eligible: true }
}

function openRepairForSelected() {
  const seat = props.selectedSeat
  if (!seat || !props.layoutVersion || !props.pageId) return
  const cellId = selectedCellId() ?? `xy:${seat.x.toFixed(6)}:${seat.y.toFixed(6)}`
  const zone = agent.zoneTextForSeatKey(seat.seatKey)
  const opened = repairSession.openForSeat({
    seatKey: seat.seatKey,
    cellId,
    label: zone ? `${zone} · 原故障座` : '当前教室座位',
    pageId: props.pageId,
    layoutVersion: props.layoutVersion,
    roomId: props.roomId,
    date: props.date,
    slot: props.slot,
  })
  if (!opened) return
  repairActionError.value = ''
  syncRepair()
  repairOpen.value = true
  void repairSession.refreshMine().then(syncRepair)
}

function openRepairDock() {
  if (!repairDock.value) return
  repairActionError.value = ''
  repairOpen.value = true
  if (!repairView.value.hasActiveTask) void repairSession.refreshMine().then(syncRepair)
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
  await repairSession.confirmAndReport((binding) => validateRepairBinding(binding))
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
    repairActionError.value = '当前状态暂时无法避开换座。'
    return
  }
  const cellId = agent.cellIdForSeatKey(active.originalSeatKey)
  if (!cellId || cellId !== active.originalCellId) {
    repairActionError.value = '原座在当前页面无法重新定位，请关闭后重新点选。'
    return
  }
  agent.setKeepPeers(active.keepPeers)
  if (!agent.avoidSeat(cellId)) {
    repairActionError.value = '未能更新本次避开集合，请刷新后重试。'
    return
  }
  syncAgent()
  repairOpen.value = false
}

function onRepairUndoAvoid() {
  const active = repairView.value.active
  if (!active) return
  repairActionError.value = ''
  const cellId = agent.cellIdForSeatKey(active.originalSeatKey) ?? active.originalCellId
  if (!agent.unavoidSeat(cellId)) repairActionError.value = '当前任务中未找到该座位的避开标记。'
  else syncAgent()
}

function onRepairDiscard() {
  if (repairSession.discardActiveTask()) {
    syncRepair()
    repairOpen.value = false
    repairActionError.value = ''
  }
}

function applyLocalPreference(text: string, modelFallback: boolean): boolean {
  const parsed = agent.applyPreferenceText(text)
  syncAgent()
  if (!parsed.matched) {
    prefMessage.value = ''
    prefError.value = `${modelFallback ? '模型暂不可用，已用本地规则；' : ''}${agent.getLastError() ?? '没有识别到选座条件，请手动设置。'}`
    groupInput.value = String(agentView.value.objective.groupSize)
    return false
  }
  prefError.value = ''
  prefMessage.value = modelFallback ? '模型暂不可用，已用本地规则' : ''
  groupInput.value = String(agentView.value.objective.groupSize)
  seatedInput.value = String(agentView.value.objective.seatedCount)
  return true
}

async function onPreferenceSubmit() {
  prefMessage.value = ''
  prefError.value = ''
  actionError.value = ''
  modelTestError.value = ''
  modelTestNotice.value = ''
  const text = prefText.value.trim()
  if (!text) {
    prefError.value = '请输入一句选座偏好。'
    return
  }
  cancelPreferenceModel()
  resetPendingPreference()
  if (!(modelEnabled.value && modelStatus.value.configured)) {
    applyLocalPreference(text, false)
    return
  }
  const requestId = ++preferenceModelSeq
  preferenceBusy.value = true
  const controller = new AbortController()
  preferenceAbort = controller
  const timer = setTimeout(() => controller.abort(), 3000)
  try {
    const sanitized = sanitizeIssueDescription(text)
    if (!sanitized.trim()) throw new Error('输入为空')
    const { data } = await parseModelPreference(sanitized, controller.signal)
    clearTimeout(timer)
    if (preferenceAbort === controller) preferenceAbort = null
    const current = requestId === preferenceModelSeq && modelEnabled.value && modelStatus.value.configured &&
      prefText.value.trim() === text
    if (!current) {
      if (requestId === preferenceModelSeq) preferenceBusy.value = false
      return
    }
    preferenceBusy.value = false
    const capacity = props.seats.length
    const preview = buildPreferencePreview(data, agentView.value.objective, capacity)
    if (!preview.structurallyValid) {
      applyLocalPreference(text, true)
      return
    }
    pendingPreference.value = preview
    pendingPreferenceText.value = text
    prefError.value = preview.valid ? '' : (preview.error ?? '建议与当前教室约束不符，请核对。')
  } catch {
    clearTimeout(timer)
    if (preferenceAbort === controller) preferenceAbort = null
    if (requestId !== preferenceModelSeq) return
    preferenceBusy.value = false
    if (!modelEnabled.value || !modelStatus.value.configured || prefText.value.trim() !== text) return
    resetPendingPreference()
    applyLocalPreference(text, true)
  } finally {
    if (preferenceAbort === controller) preferenceAbort = null
    clearTimeout(timer)
  }
}

function onApplyModelSuggestion(): void {
  const preview = pendingPreference.value
  if (!preview || !preview.canApply) return
  const result = agent.applyPreferenceSuggestion({
    ...(preview.suggestedGroupSize !== undefined ? { groupSize: preview.suggestedGroupSize } : {}),
    ...(preview.suggestedSeatedCount !== undefined ? { seatedCount: preview.suggestedSeatedCount } : {}),
    ...(preview.gap !== undefined ? { gap: preview.gap } : {}),
    ...(preview.reseatCount !== undefined ? { reseatCount: preview.reseatCount } : {}),
    patch: preview.patch,
    clarification: preview.clarification,
  })
  syncAgent()
  if (!result.ok) {
    prefError.value = result.message ?? '无法应用建议'
    return
  }
  resetPendingPreference()
  prefError.value = ''
  groupInput.value = String(agentView.value.objective.groupSize)
  seatedInput.value = String(agentView.value.objective.seatedCount)
}

function onDiscardModelSuggestion(): void {
  resetPendingPreference()
  prefError.value = ''
}

function applyGroupSize(value: number) {
  groupError.value = ''
  actionError.value = ''
  const result = agent.setGroupSize(value)
  syncAgent()
  if (!result.ok) {
    groupError.value = result.message ?? '同行人数无效'
    groupInput.value = String(agentView.value.objective.groupSize)
    return
  }
  groupInput.value = String(agentView.value.objective.groupSize)
  seatedInput.value = String(agentView.value.objective.seatedCount)
}

function onGroupPreset(size: number) {
  applyGroupSize(size)
}

function onGroupInputApply() {
  groupError.value = ''
  const raw = groupInput.value.trim()
  if (!/^\d+$/.test(raw)) {
    groupError.value = '人数必须为大于 0 的整数'
    return
  }
  const value = Number(raw)
  if (!Number.isSafeInteger(value) || value <= 0) {
    groupError.value = '人数超出可求解范围'
    return
  }
  applyGroupSize(value)
}

function onSeatedInputApply() {
  seatedError.value = ''
  actionError.value = ''
  const raw = seatedInput.value.trim()
  if (!/^\d+$/.test(raw)) {
    seatedError.value = '已坐好人数必须为不小于 0 的整数'
    return
  }
  const value = Number(raw)
  if (!Number.isSafeInteger(value)) {
    seatedError.value = '已坐好人数过大'
    return
  }
  const result = agent.setSeatedCount(value)
  syncAgent()
  if (!result.ok) {
    seatedError.value = result.message ?? '已坐好人数无效'
    seatedInput.value = String(agentView.value.objective.seatedCount)
    return
  }
  seatedInput.value = String(agentView.value.objective.seatedCount)
}

function onFinishSeated() {
  actionError.value = ''
  const result = agent.finishSeated()
  if (!result.ok) {
    actionError.value = result.message ?? '无法结束引导'
    return
  }
  syncAgent()
}

function onRequestReseat(count = 1) {
  actionError.value = ''
  const result = agent.requestReseat(count)
  if (!result.ok) {
    actionError.value = result.message ?? '无法发起换座'
    return
  }
  syncAgent()
}

function onRegionChange(event: Event) {
  const region = (event.target as HTMLSelectElement).value as RegionPreference
  const result = agent.setRegion(region, agentView.value.objective.regionLevel)
  if (!result.ok) {
    actionError.value = result.message ?? '无法更新区域'
    return
  }
  actionError.value = ''
  syncAgent()
}

function onRegionLevel(level: PriorityLevel) {
  if (agentView.value.objective.regionLevel === level) return
  const result = agent.setRegion(agentView.value.objective.region, level)
  if (!result.ok) {
    actionError.value = result.message ?? '无法更新优先级'
    return
  }
  actionError.value = ''
  syncAgent()
}

function onNeighborToggle() {
  const current = agentView.value.objective
  const result = agent.setNeighborPreference(!current.neighborBothEmpty, current.neighborLevel)
  if (!result.ok) {
    actionError.value = result.message ?? '无法更新邻座条件'
    return
  }
  actionError.value = ''
  syncAgent()
}

function onNeighborLevel(level: PriorityLevel) {
  const current = agentView.value.objective
  if (!current.neighborBothEmpty || current.neighborLevel === level) return
  const result = agent.setNeighborPreference(true, level)
  if (!result.ok) {
    actionError.value = result.message ?? '无法更新邻座优先级'
    return
  }
  actionError.value = ''
  syncAgent()
}

function onGoalPriority(priority: 'keep' | 'connect') {
  if (agentView.value.objective.goalPriority === priority) return
  const result = agent.setGoalPriority(priority)
  if (!result.ok) {
    actionError.value = result.message ?? '无法更新取舍优先级'
    return
  }
  actionError.value = ''
  syncAgent()
}

function onAllowSplitToggle(event: Event) {
  const target = event.target as HTMLInputElement
  const result = agent.updatePreferences({ allowSplit: target.checked })
  if (!result.ok) {
    actionError.value = result.message ?? '无法更新分排设置'
    return
  }
  actionError.value = ''
  syncAgent()
}

function onToggleRemember(event: Event) {
  const target = event.target as HTMLInputElement
  const result = agent.setRemember(target.checked)
  if (!result.ok) {
    actionError.value = result.message ?? '无法更新记忆设置'
    return
  }
  syncAgent()
}

function onResetMemory() {
  actionError.value = ''
  agent.setRemember(false)
  agent.resetMemory()
  agent.updatePreferences({
    region: 'ANY',
    regionLevel: 'soft',
    neighborBothEmpty: false,
    neighborLevel: 'soft',
    goalPriority: 'connect',
  })
  syncAgent()
}

function onFocusPlan(plan: GuidePlanView) {
  focusKeys.value = [...plan.seatKeys]
  locateLabel.value = `${planRoleTitle(plan)} · ${plan.regionText}`
  if (typeof window !== 'undefined' && window.matchMedia('(max-width: 640px)').matches) {
    compactMode.value = true
  }
}

function onAnswerQuestion(optionId: GuideQuestionOptionId, expectedRevision?: number) {
  actionError.value = ''
  const result = agent.answerQuestion(optionId, expectedRevision ?? questionRevision.value)
  if (result.ok) focusKeys.value = []
  syncAgent()
  if (!result.ok) actionError.value = result.message ?? '当前选项无法应用，请按最新方案确认'
}

function onAdoptPlan(role: 'PRIMARY' | 'BACKUP', plan: GuidePlanView) {
  actionError.value = ''
  const result = agent.adoptPlan(role, plan.revision)
  if (!result.ok) actionError.value = result.message ?? '该方案已失效，已按最新状态重新评估'
  else focusKeys.value = []
  syncAgent()
}

function onToggleAvoidSelected() {
  actionError.value = ''
  const seat = props.selectedSeat
  const cellId = selectedCellId()
  if (!seat || !cellId) {
    actionError.value = '请先在座位图上选择一个座位。'
    return
  }
  if (selectedAvoided.value) {
    if (!agent.unavoidSeat(cellId)) {
      actionError.value = '当前任务中未找到该座位的避开标记。'
      return
    }
    syncAgent()
    return
  }
  if (!agent.avoidSeat(cellId)) {
    actionError.value = plannerAvailable.value ? '当前状态无法更新避开集合。' : '当前状态暂不能避开座位。'
    return
  }
  syncAgent()
}

function onToggleSeatedSelected() {
  actionError.value = ''
  const cellId = selectedCellId()
  if (!cellId) {
    actionError.value = '当前座位无法在当前页面定位。'
    return
  }
  if (selectedSeated.value) {
    if (!agent.unmarkSeated(cellId)) return
    syncAgent()
    return
  }
  const result = agent.markSeated(cellId)
  if (!result.ok) {
    actionError.value = result.message ?? '无法标记已坐好'
    return
  }
  syncAgent()
}

function onCancelTask() {
  if (!agent.cancelTask()) return
  cancelPreferenceModel()
  resetPendingPreference()
  syncAgent()
}

function onRestartTask() {
  cancelPreferenceModel()
  resetPendingPreference()
  if (!agent.beginNewTask()) return
  prefText.value = ''
  prefError.value = ''
  groupError.value = ''
  seatedError.value = ''
  actionError.value = ''
  focusKeys.value = []
  compactMode.value = false
  locateLabel.value = ''
  syncAgent()
}

const comparisonPlans = computed(() =>
  agentView.value.state === 'COMPARING' ? agentView.value.comparison?.plans ?? [] : [],
)
const resultPlans = computed<GuidePlanView[]>(() => {
  const view = agentView.value
  if (view.state !== 'ACTIVE' && view.state !== 'NEGOTIATING') return []
  const list: GuidePlanView[] = []
  if (view.primary) list.push(view.primary)
  if (view.backup && view.backup.signature !== view.primary?.signature) list.push(view.backup)
  return list
})
const questionRevision = computed(() => agentView.value.comparison?.revision ?? agentView.value.revision)
const showQuestionCard = computed(() => Boolean(agentView.value.question) && agentView.value.state !== 'COMPARING')
const traceShown = computed(() =>
  traceExpanded.value ? agentView.value.trace : agentView.value.trace.slice(0, 2),
)

function phaseLabel(phase: GuideTraceEntry['phase']): string {
  return { PERCEIVE: '感知', CHECK: '校验', DECIDE: '决策', ACT: '行动', MEMORY: '记忆' }[phase] ?? phase
}

function traceTime(at: string): string {
  return new Date(at).toLocaleTimeString('zh-CN', { hour12: false, hour: '2-digit', minute: '2-digit' })
}

function planKindText(plan: GuidePlanView): string {
  if (!agentView.value.trustedAdjacency && plan.cellCount > 1) {
    return `按区域 ${plan.cellCount} 席（不保证相邻） · ${plan.regionText}`
  }
  const shape = plan.segmentCount > 1
    ? `分排 ${plan.segments.map((segment) => segment.length).join('+')}`
    : plan.cellCount === 1
      ? '单座'
      : `同排连续 ${plan.cellCount} 席`
  return `${shape} · ${plan.regionText}`
}

function planShapeText(plan: GuidePlanView): string {
  if (!agentView.value.trustedAdjacency && plan.cellCount > 1) return '不保证相邻'
  if (plan.cellCount === 1) return '单座'
  return plan.segmentCount > 1 ? `分排 ${planSegmentText(plan)}` : '同排连续'
}

function planSegmentText(plan: GuidePlanView): string {
  return plan.segmentCount > 1
    ? plan.segments.map((segment) => segment.length).join('+')
    : `同排连续 ${plan.cellCount} 席`
}

function planRoleBadge(plan: GuidePlanView): string {
  if (plan.role === 'BACKUP') return '备'
  if (plan.role === 'ADOPTED' || plan.status === 'accepted') return '采'
  if (plan.role === 'A') return 'A'
  if (plan.role === 'B') return 'B'
  if (plan.status === 'pending' || plan.role === 'PENDING') return '待'
  return '首'
}

function planRoleTitle(plan: GuidePlanView): string {
  if (plan.role === 'BACKUP') return '备选方案'
  if (plan.role === 'ADOPTED' || plan.status === 'accepted') return '已采用方案'
  if (plan.role === 'A') return '方案 A'
  if (plan.role === 'B') return '方案 B'
  if (plan.status === 'pending' || plan.role === 'PENDING') return '待确认方案'
  return '首选方案'
}

function planTradeoff(plan: GuidePlanView): string {
  if (!agentView.value.trustedAdjacency && plan.cellCount > 1) return '按区域安排，不保证相邻'
  const neighborWanted = agentView.value.objective.neighborBothEmpty
  if (neighborWanted && plan.neighborSatisfied && !plan.regionMatches) return '满足邻座两侧空闲，跨出偏好区域'
  if (neighborWanted && !plan.neighborSatisfied && plan.regionMatches) return '保留偏好区域，邻座条件未满足'
  if (plan.neighborSatisfied) return '位于偏好区域且两侧邻座均空闲'
  if (plan.regionMatches) return '位于偏好区域内'
  return '跨出偏好区域'
}

function optionLabel(id: GuideQuestionOptionId): string {
  return agentView.value.question?.find((item) => item.id === id)?.label ?? '选择此方案'
}

function planOverlaySegments(plan: GuidePlanView): string[][] {
  if (!agentView.value.trustedAdjacency && plan.cellCount > 1) return [plan.seatKeys]
  const keyByCellId = new Map(plan.cellIds.map((id, index) => [id, plan.seatKeys[index]!]))
  const segments = plan.segments
    .map((segment) => segment.cellIds.map((id) => keyByCellId.get(id)).filter((key): key is string => Boolean(key)))
    .filter((segment) => segment.length > 0)
  return segments.length > 0 ? segments : [plan.seatKeys]
}

const planOverlays = computed<MapPlanOverlay[]>(() => {
  const view = agentView.value
  if (!props.open || props.layoutVersion === null) return []
  const byKey = new Map(props.seats.map((seat) => [seat.seatKey, seat]))
  const avoided = new Set(view.avoidedSeatKeys)
  const seated = new Set(view.seatedSeatKeys)
  const validPlan = (plan: GuidePlanView | null | undefined): plan is GuidePlanView => {
    if (!plan || plan.layoutVersion !== props.layoutVersion) return false
    if (plan.seatKeys.length !== plan.cellCount || plan.seatKeys.length === 0) return false
    return plan.seatKeys.every((key) => {
      const seat = byKey.get(key)
      return Boolean(seat) && isFeedbackEligible(seat) && !avoided.has(key) && !seated.has(key)
    })
  }
  const overlay = (
    plan: GuidePlanView,
    id: string,
    label: string,
    tone: MapPlanOverlay['tone'],
    mode: MapPlanOverlay['mode'],
  ): MapPlanOverlay => ({
    id,
    label,
    tone,
    mode,
    seatKeys: [...plan.seatKeys],
    kindLabel: planKindText(plan),
    segments: planOverlaySegments(plan),
  })
  if (view.state === 'COMPARING' && view.comparison) {
    const list: MapPlanOverlay[] = []
    const a = view.comparison.plans.find((item) => item.role === 'A')
    const b = view.comparison.plans.find((item) => item.role === 'B')
    if (validPlan(a)) list.push(overlay(a, 'A', 'A', 'a', 'COMPARISON'))
    if (validPlan(b)) list.push(overlay(b, 'B', 'B', 'b', 'COMPARISON'))
    return list
  }
  const list: MapPlanOverlay[] = []
  if (validPlan(view.primary)) {
    const adopted = view.primary.role === 'ADOPTED' || view.primary.status === 'accepted'
    const pending = view.primary.status === 'pending' || view.primary.role === 'PENDING' ||
      (view.state === 'NEGOTIATING' && Boolean(view.question?.some((item) => item.id === 'adopt_split')))
    list.push(overlay(
      view.primary,
      'PRIMARY',
      adopted ? '已采用' : pending ? '待确认' : '首选',
      adopted ? 'adopted' : pending ? 'pending' : 'primary',
      pending ? 'PENDING' : 'ACTIVE',
    ))
  }
  if (validPlan(view.backup) && view.backup.signature !== view.primary?.signature) {
    list.push(overlay(view.backup, 'BACKUP', '备选', 'backup', 'BACKUP'))
  }
  return list
})

function emitMapState() {
  if (!props.open) {
    emit('map-state', { plans: [], avoided: [], seated: [], focus: [] })
    return
  }
  emit('map-state', {
    plans: planOverlays.value,
    avoided: [...agentView.value.avoidedSeatKeys],
    seated: [...agentView.value.seatedSeatKeys],
    focus: [...focusKeys.value],
  })
}

watch([agentView, focusKeys, planOverlays, () => props.open], emitMapState)
emitMapState()

const resultKicker = computed(() => {
  const view = agentView.value
  switch (view.state) {
    case 'IDLE': return '等待快照'
    case 'ACTIVE': return view.primary?.status === 'accepted' || view.primary?.role === 'ADOPTED' ? '已采用' : '方案有效'
    case 'COMPARING': return '需要取舍'
    case 'NEGOTIATING': return '等待确认'
    case 'WAITING': return '持续监测'
    case 'SUSPENDED': return '已撤回'
    case 'LAYOUT_UNSUPPORTED': return '暂不可规划'
    case 'SEATED': return '已结束引导'
    case 'ENDED': return '任务已结束'
    default: return ''
  }
})

function toAgentInput(input: GuideSnapshotInput) {
  return {
    layoutVersion: input.layoutVersion,
    latestCaptureTime: input.latestCaptureTime,
    seats: input.seats.map((seat) => ({
      seatKey: seat.seatKey,
      x: seat.x,
      y: seat.y,
      displayState: seat.displayState,
      restricted: seat.restricted,
    })),
  }
}

function syncSnapshot(input: GuideSnapshotInput) {
  if (agent.getState() === 'ENDED' && agentView.value.endedReason === 'ROOM_CLOSED') agent.beginNewTask()
  agent.onSnapshot(toAgentInput(input), Date.now())
  latestCapture.value = input.latestCaptureTime
  syncAgent()
}

function syncSeats(input: GuideSnapshotInput, cause: 'state' | 'invalid' | 'restriction' = 'state') {
  agent.onSeatsChanged(toAgentInput(input), cause, Date.now())
  latestCapture.value = input.latestCaptureTime
  syncAgent()
}

function handleStreamLost() {
  if (agent.onStreamLost()) syncAgent()
}

function handleLayoutChanged(version: number) {
  agent.onLayoutChanged(version)
  latestCapture.value = null
  syncAgent()
}

function handleClosed(message: string) {
  agent.onClosed(message)
  syncAgent()
}

function resetUiState() {
  traceExpanded.value = false
  prefText.value = ''
  prefMessage.value = ''
  prefError.value = ''
  groupError.value = ''
  seatedError.value = ''
  actionError.value = ''
  focusKeys.value = []
  resetPendingPreference()
  cancelPreferenceModel()
  repairOpen.value = false
  repairActionError.value = ''
}

function rebuildAgent() {
  resetUiState()
  agent = createAgent()
  latestCapture.value = null
  syncAgent()
  repairSession = createRepairSession()
  syncRepair()
  if (props.open) void repairSession.refreshMine().then(syncRepair)
  emitMapState()
}

watch([() => props.roomId, () => props.date, () => props.slot], rebuildAgent)
watch(() => session.role, () => {
  modelEnabled.value = false
  cancelPreferenceModel()
  resetPendingPreference()
  if (repairModelAbort) {
    repairModelAbort.abort()
    repairModelAbort = null
  }
  modelTestNotice.value = ''
  modelTestError.value = ''
})

let staleTimer: number | undefined
function checkStale() {
  if (!latestCapture.value) return
  const capture = Date.parse(latestCapture.value)
  if (!Number.isFinite(capture) || Date.now() - capture <= 90_000) return
  if (agent.onStale(Date.now())) syncAgent()
}

function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape' || !props.open) return
  if (repairOpen.value) repairOpen.value = false
  else emit('close')
}

watch(() => props.open, (open) => {
  if (typeof document !== 'undefined') document.body.style.overflow = open ? 'hidden' : ''
  if (open) {
    void refreshModelStatus()
    void repairSession.refreshMine().then(syncRepair)
  } else {
    focusKeys.value = []
    compactMode.value = false
    locateLabel.value = ''
  }
})

onMounted(() => {
  staleTimer = window.setInterval(checkStale, 500)
  document.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  if (staleTimer) window.clearInterval(staleTimer)
  document.removeEventListener('keydown', onKeydown)
  cancelPreferenceModel()
  if (repairModelAbort) repairModelAbort.abort()
  if (typeof document !== 'undefined') document.body.style.overflow = ''
})

defineExpose({ syncSnapshot, syncSeats, handleStreamLost, handleLayoutChanged, handleClosed })
</script>

<template>
  <Teleport to="body">
    <aside
      v-if="open"
      class="guide-drawer"
      :class="{ compact: compactMode }"
      role="dialog"
      aria-modal="true"
      aria-label="智选同行选座助手"
      data-testid="guide-drawer"
    >
      <template v-if="compactMode">
        <div class="compact-bar" data-testid="guide-compact">
          <span class="drawer-mark compact-mark" aria-hidden="true">
            <svg viewBox="0 0 32 32" fill="none">
              <path d="M16 3.5 19.2 12l8.6 3.2-8.6 3.3L16 27l-3.2-8.5L4.2 15.2 12.8 12 16 3.5Z" fill="currentColor" />
              <circle cx="24.5" cy="7.5" r="2.6" fill="#F4CA7D" />
            </svg>
          </span>
          <div class="compact-text">
            <b>已定位：{{ locateLabel || '目标座位' }}</b>
            <small>{{ selectedSeat ? `已选中 ${seatPresentation(selectedSeat).label}，可直接点击地图座位` : '高亮保留，可直接点击地图座位' }}</small>
          </div>
          <button type="button" class="btn primary compact compact-expand" data-testid="guide-expand" @click="compactMode = false">展开助手</button>
          <button type="button" class="drawer-close compact-close" aria-label="关闭选座助手" data-testid="guide-close" @click="emit('close')">
            <Glyph name="Close" :size="18" />
          </button>
        </div>
      </template>
      <template v-else>
      <header class="drawer-head">
        <div class="drawer-title">
          <span class="drawer-mark" aria-hidden="true">
            <svg viewBox="0 0 32 32" fill="none">
              <path d="M16 3.5 19.2 12l8.6 3.2-8.6 3.3L16 27l-3.2-8.5L4.2 15.2 12.8 12 16 3.5Z" fill="currentColor" />
              <circle cx="24.5" cy="7.5" r="2.6" fill="#F4CA7D" />
            </svg>
          </span>
          <div>
            <h2>智选同行</h2>
            <small>选座助手</small>
          </div>
        </div>
        <span class="state-pill" :class="'tone-' + agentView.stateTone" role="status" data-testid="agent-state"><i />{{ agentView.stateLabel }}</span>
        <button type="button" class="drawer-close" aria-label="关闭选座助手" data-testid="guide-close" @click="emit('close')">
          <Glyph name="Close" :size="18" />
        </button>
      </header>

      <div class="drawer-scroll">
        <p v-if="agentView.mappingError" class="alert drawer-alert" role="alert">
          {{ agentView.mappingError }}
        </p>

        <section class="task-card" aria-label="选座任务卡">
          <div class="pref-block">
            <div class="model-bar" data-testid="model-bar">
              <template v-if="modelStatus.configured">
                <span class="model-status" :class="{ on: modelEnabled }" data-testid="model-status">
                  <i />{{ modelEnabled ? '模型增强 · 已开启' : '可用模型增强' }}
                </span>
                <div class="model-actions">
                  <button
                    type="button"
                    class="model-link"
                    data-testid="model-test"
                    :disabled="modelTesting"
                    title="发送固定无隐私测试句，可能消耗模型服务额度"
                    @click="onTestModel"
                  >{{ modelTesting ? '测试中…' : '测试连接' }}</button>
                  <button
                    type="button"
                    class="model-link"
                    :class="{ on: modelEnabled }"
                    data-testid="model-toggle"
                    :aria-pressed="modelEnabled"
                    @click="onToggleModel"
                  >{{ modelEnabled ? '关闭模型' : '开启模型' }}</button>
                </div>
              </template>
              <span v-else class="model-status" data-testid="model-status"><i />本地规则</span>
            </div>
            <p v-if="modelStatus.configured && modelEnabled" class="model-consent">仅发送脱敏后的单句，请勿输入敏感信息。</p>
            <p v-if="modelTestNotice" class="ok-note" role="status" data-testid="model-test-result">{{ modelTestNotice }}</p>
            <p v-if="modelTestError" class="error-text" role="alert" data-testid="model-test-error">{{ modelTestError }}</p>
            <div class="one-line">
              <label class="sr-only" for="drawer-pref-text">一句话选座偏好</label>
              <input
                id="drawer-pref-text"
                v-model="prefText"
                type="text"
                maxlength="120"
                autocomplete="off"
                placeholder="例如：我想坐教室右边，最好旁边没人"
                @keydown.enter.prevent="onPreferenceSubmit"
              />
              <button type="button" class="btn primary compact" data-testid="apply-preference" :disabled="preferenceBusy" @click="onPreferenceSubmit">应用</button>
            </div>
            <p v-if="prefError" class="error-text" role="alert" data-testid="pref-error">{{ prefError }}</p>
            <p v-if="prefMessage" class="ok-note" role="status" data-testid="pref-message">{{ prefMessage }}</p>
            <p v-if="preferenceBusy" class="model-busy" role="status">正在整理…</p>
            <div v-if="pendingPreference" class="model-suggestion" data-testid="model-suggestion">
              <div class="suggestion-head">
                <span class="badge info">模型整理，待核对</span>
                <button type="button" class="link-btn" data-testid="discard-model-preference" @click="onDiscardModelSuggestion">放弃</button>
              </div>
              <p class="suggestion-summary">{{ pendingPreference.summary }}</p>
              <ul v-if="pendingPreference.changes.length" class="suggestion-changes">
                <li v-for="change in pendingPreference.changes" :key="change">{{ change }}</li>
              </ul>
              <p v-if="pendingPreference.clarification" class="model-clarify">{{ pendingPreference.clarification }}</p>
              <button
                type="button"
                class="btn primary compact"
                data-testid="apply-model-preference"
                :disabled="!pendingPreference.canApply"
                @click="onApplyModelSuggestion"
              >采用建议</button>
            </div>
          </div>

          <div class="pref-block">
            <div class="pref-title"><span>同行人数</span></div>
            <div class="group-row" role="group" aria-label="快捷人数">
              <button
                v-for="size in [1, 2, 3, 4]"
                :key="size"
                type="button"
                class="group-chip"
                :class="{ chosen: objective.groupSize === size }"
                :aria-pressed="objective.groupSize === size"
                :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)"
                :data-testid="'group-' + size"
                @click="onGroupPreset(size)"
              >{{ size }} 人</button>
            </div>
            <div class="inline-field">
              <label for="drawer-group-custom" class="sr-only">更多人数</label>
              <input
                id="drawer-group-custom"
                v-model="groupInput"
                type="text"
                inputmode="numeric"
                autocomplete="off"
                placeholder="更多人数，如 5"
                :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)"
                @keydown.enter.prevent="onGroupInputApply"
              />
              <button type="button" class="btn compact" data-testid="apply-group" :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onGroupInputApply">设置</button>
            </div>
            <p v-if="groupError" class="error-text" role="alert" data-testid="group-error">{{ groupError }}</p>
          </div>

          <div class="pref-block">
            <div class="pref-title">
              <span>到场进度</span>
              <b v-if="objective.groupSize > 1 || objective.seatedCount > 0">已坐好 {{ objective.seatedCount }} / {{ objective.groupSize }} 人</b>
            </div>
            <div class="inline-field">
              <label for="drawer-seated-count" class="sr-only">已坐好人数</label>
              <input
                id="drawer-seated-count"
                v-model="seatedInput"
                type="text"
                inputmode="numeric"
                autocomplete="off"
                placeholder="已坐好人数，如 3"
                :disabled="['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)"
                @keydown.enter.prevent="onSeatedInputApply"
              />
              <button type="button" class="btn compact" data-testid="apply-seated" :disabled="['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onSeatedInputApply">更新</button>
            </div>
            <p v-if="seatedError" class="error-text" role="alert" data-testid="seated-error">{{ seatedError }}</p>
            <div class="seated-actions">
              <button type="button" class="btn compact" data-testid="finish-seated" :disabled="['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED', 'SEATED'].includes(agentView.state)" @click="onFinishSeated">全员已坐好</button>
              <button v-if="agentView.state === 'SEATED' || objective.seatedCount > 0" type="button" class="btn compact" data-testid="request-reseat" @click="onRequestReseat(1)">有 1 人要换座</button>
            </div>
          </div>

          <div class="pref-block">
            <div class="pref-title"><span>区域偏好</span><b>{{ objective.regionLabel }}（{{ objective.regionLevel === 'hard' ? '必须' : '尽量' }}）</b></div>
            <div class="select-row">
              <label for="drawer-region-select" class="sr-only">偏好区域</label>
              <select
                id="drawer-region-select"
                data-testid="region-select"
                :value="objective.region"
                :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)"
                @change="onRegionChange"
              >
                <option v-for="option in REGION_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</option>
              </select>
              <div class="seg-toggle" role="group" aria-label="区域优先级">
                <button type="button" :class="{ chosen: objective.regionLevel === 'soft' }" :aria-pressed="objective.regionLevel === 'soft'" :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onRegionLevel('soft')">尽量</button>
                <button type="button" :class="{ chosen: objective.regionLevel === 'hard' }" :aria-pressed="objective.regionLevel === 'hard'" :disabled="objective.region === 'ANY' || ['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onRegionLevel('hard')">必须</button>
              </div>
            </div>
          </div>

          <div class="pref-block">
            <div class="pref-title"><span>邻座要求</span><b>{{ objective.neighborBothEmpty ? `旁边没人（${objective.neighborLevel === 'hard' ? '必须' : '尽量'}）` : '邻座不限' }}</b></div>
            <div class="select-row">
              <button
                type="button"
                class="toggle-btn"
                :class="{ on: objective.neighborBothEmpty }"
                :aria-pressed="objective.neighborBothEmpty"
                data-testid="neighbor-toggle"
                :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)"
                @click="onNeighborToggle"
              >
                <span class="toggle-box"><Glyph v-if="objective.neighborBothEmpty" name="Check" :size="12" /></span>
                <span>旁边没人（两侧均空）</span>
              </button>
              <div class="seg-toggle" role="group" aria-label="邻座优先级">
                <button type="button" :class="{ chosen: objective.neighborLevel === 'soft' }" :aria-pressed="objective.neighborLevel === 'soft'" :disabled="!objective.neighborBothEmpty || ['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onNeighborLevel('soft')">尽量</button>
                <button type="button" :class="{ chosen: objective.neighborLevel === 'hard' }" :aria-pressed="objective.neighborLevel === 'hard'" :disabled="!objective.neighborBothEmpty || ['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onNeighborLevel('hard')">必须</button>
              </div>
            </div>
          </div>

          <div class="pref-block">
            <div class="pref-title"><span>多人取舍</span></div>
            <div class="kind-toggles" role="group" aria-label="多人取舍优先级">
              <button type="button" class="kind-toggle" :class="{ on: objective.goalPriority === 'connect' }" :aria-pressed="objective.goalPriority === 'connect'" :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onGoalPriority('connect')">
                <span class="toggle-box"><Glyph v-if="objective.goalPriority === 'connect'" name="Check" :size="12" /></span>
                <span><b>优先同排连座</b></span>
              </button>
              <button type="button" class="kind-toggle" :class="{ on: objective.goalPriority === 'keep' }" :aria-pressed="objective.goalPriority === 'keep'" :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @click="onGoalPriority('keep')">
                <span class="toggle-box"><Glyph v-if="objective.goalPriority === 'keep'" name="Check" :size="12" /></span>
                <span><b>优先保留原位置</b></span>
              </button>
            </div>
            <label class="remember-row split-check">
              <input type="checkbox" :checked="objective.allowSplit" :disabled="['IDLE', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(agentView.state)" @change="onAllowSplitToggle" />
              <span>允许多排分段（如 2+2）</span>
            </label>
          </div>
        </section>

        <section v-if="selectedSeat" class="seat-card" aria-label="当前选中座位操作">
          <div class="seat-card-head">
            <b>{{ seatPresentation(selectedSeat).label }}</b>
            <small>选中座位</small>
          </div>
          <div class="seat-actions">
            <button type="button" class="btn compact" :class="{ on: selectedAvoided }" data-testid="toggle-avoid-selected" :disabled="!canToggleAvoid" @click="onToggleAvoidSelected">{{ selectedAvoided ? '撤销避开' : '本次避开' }}</button>
            <button type="button" class="btn compact" :class="{ on: selectedSeated }" data-testid="toggle-seated-selected" :disabled="!canToggleSeated" @click="onToggleSeatedSelected">{{ selectedSeated ? '取消已坐好' : '标记已坐好' }}</button>
            <button type="button" class="btn compact primary-soft" data-testid="open-repair" :disabled="connection !== 'connected' || !pageId || !layoutVersion" @click="openRepairForSelected">位置有问题</button>
          </div>
        </section>

        <section v-if="repairDock" class="repair-dock" data-testid="repair-dock" role="status">
          <div class="dock-text">
            <b>{{ repairDock.label }}</b>
            <small>{{ repairActionError || '草稿与上报均需你确认' }}</small>
          </div>
          <button type="button" class="btn compact" data-testid="repair-dock-open" @click="openRepairDock">{{ repairDock.action }}</button>
        </section>

        <div v-if="showQuestionCard && agentView.question" class="question-card" data-testid="question-card" aria-live="assertive">
          <h3>{{ agentView.explanation.title }}</h3>
          <p>{{ agentView.explanation.summary }}</p>
          <div class="question-options">
            <button
              v-for="option in agentView.question"
              :key="option.id"
              type="button"
              class="btn compact"
              :class="{ primary: ['allow_cross_region', 'allow_split', 'adopt_split', 'allow_non_adjacent'].includes(option.id) }"
              :data-option="option.id"
              @click="onAnswerQuestion(option.id)"
            >{{ option.label }}</button>
          </div>
        </div>

        <p v-if="actionError" class="error-text task-error" role="alert" data-testid="action-error">{{ actionError }}</p>

        <div v-if="agentView.state === 'COMPARING' && agentView.comparison" class="plan-cards" data-testid="comparison-cards">
          <div class="plan-cards-head"><p class="eyebrow">方案对比</p></div>
          <article v-for="plan in comparisonPlans" :key="plan.signature" class="plan-card" :class="'tone-' + plan.role.toLowerCase()" :data-plan-role="plan.role">
            <button type="button" class="plan-card-head" :aria-label="`${planRoleTitle(plan)}：点击在地图定位`" @click="onFocusPlan(plan)">
              <span class="plan-badge">{{ planRoleBadge(plan) }}</span>
              <span class="plan-title"><b>{{ planRoleTitle(plan) }} · {{ plan.regionText }}</b><small>{{ planKindText(plan) }}</small></span>
              <span class="locate-hint">定位</span>
            </button>
            <div class="plan-facts">
              <span class="fact-pill">{{ plan.cellCount }} 席</span>
              <span class="fact-pill">{{ plan.regionMatches ? '偏好区域内' : '偏好区域外' }}</span>
              <span class="fact-text">{{ plan.neighborSummary }}</span>
              <span class="fact-tradeoff">{{ planTradeoff(plan) }}</span>
            </div>
            <div class="plan-actions">
              <button
                type="button"
                class="btn primary compact"
                :data-testid="'choose-' + plan.role.toLowerCase()"
                @click="onAnswerQuestion(plan.role === 'A' ? 'choose_a' : 'choose_b', agentView.comparison?.revision ?? agentView.revision)"
              >{{ optionLabel(plan.role === 'A' ? 'choose_a' : 'choose_b') }}</button>
            </div>
          </article>
          <div class="question-options">
            <button type="button" class="btn ghost compact" data-option="wait" @click="onAnswerQuestion('wait', agentView.comparison?.revision ?? agentView.revision)">{{ optionLabel('wait') }}</button>
          </div>
        </div>

        <div v-if="resultPlans.length > 0" class="plan-cards" data-testid="result-plans">
          <div class="plan-cards-head"><p class="eyebrow">当前方案</p></div>
          <article
            v-for="plan in resultPlans"
            :key="plan.signature"
            class="plan-card"
            :class="'tone-' + (plan.role === 'BACKUP' ? 'backup' : plan.role === 'ADOPTED' || plan.status === 'accepted' ? 'adopted' : plan.status === 'pending' || plan.role === 'PENDING' ? 'pending' : 'primary')"
            :data-plan-role="plan.role"
          >
            <button type="button" class="plan-card-head" :aria-label="`${planRoleTitle(plan)}：点击在地图定位`" @click="onFocusPlan(plan)">
              <span class="plan-badge">{{ planRoleBadge(plan) }}</span>
              <span class="plan-title"><b>{{ planRoleTitle(plan) }} · {{ plan.regionText }}</b><small>{{ planKindText(plan) }}</small></span>
              <span class="locate-hint">定位</span>
            </button>
            <div class="plan-facts">
              <span class="fact-pill">{{ plan.cellCount }} 席 · {{ planShapeText(plan) }}</span>
              <span v-if="!plan.regionMatches && objective.region !== 'ANY'" class="warn-chip">区域外</span>
              <span v-if="plan.overlap > 0" class="fact-pill">保留原方案 {{ plan.overlap }} 席</span>
              <span class="fact-text">{{ plan.neighborSummary }}</span>
            </div>
            <div class="plan-actions">
              <template v-if="plan.role === 'BACKUP'">
                <button type="button" class="btn compact" data-testid="adopt-backup" @click="onAdoptPlan('BACKUP', plan)">改用备选</button>
              </template>
              <template v-else-if="plan.role === 'ADOPTED' || plan.status === 'accepted'">
                <span class="adopted-chip"><Glyph name="CircleCheck" :size="15" />已采用 · 不预留座位</span>
              </template>
              <template v-else-if="plan.status === 'pending' || plan.role === 'PENDING'">
                <span class="pending-chip">待确认：请用上方按钮采用或等待</span>
              </template>
              <template v-else>
                <button type="button" class="btn primary compact" data-testid="adopt-primary" @click="onAdoptPlan('PRIMARY', plan)">采用首选方案</button>
              </template>
            </div>
          </article>
        </div>

        <div class="result-card" :class="'tone-' + agentView.stateTone" aria-live="polite">
          <div class="result-top">
            <span class="result-kicker">{{ resultKicker }}</span>
            <span v-if="agentView.primary" class="kind-chip" :class="{ pending: agentView.primary.status === 'pending' || agentView.primary.role === 'PENDING' }">
              <i />{{ planKindText(agentView.primary) }}
            </span>
          </div>
          <h3 data-testid="explanation-title">{{ agentView.explanation.title }}</h3>
          <p class="result-summary">{{ agentView.explanation.summary }}</p>
          <ul v-if="agentView.explanation.reasons.length" class="reasons">
            <li v-for="(reason, index) in agentView.explanation.reasons" :key="index">{{ reason }}</li>
          </ul>
          <div v-if="agentView.state === 'SEATED'" class="result-actions">
            <button type="button" class="btn primary compact" @click="onRequestReseat(1)">有 1 人要换座</button>
            <button type="button" class="btn compact" @click="onRestartTask">开始新任务</button>
          </div>
          <div v-if="agentView.state === 'ENDED'" class="result-actions">
            <button v-if="agentView.endedReason === 'CANCELLED'" type="button" class="btn primary compact" @click="onRestartTask">重新开始规划</button>
            <button v-else type="button" class="btn primary compact" @click="emit('close')">重新检查教室</button>
          </div>
        </div>

        <details class="memory-box">
          <summary>
            <span><Glyph name="CollectionTag" :size="14" />偏好记忆</span>
            <small>{{ agentView.memory.remember ? '已记住 · 仅本机' : '仅本次会话' }}</small>
          </summary>
          <div class="memory-body">
            <label class="remember-row">
              <input type="checkbox" :checked="agentView.memory.remember" data-testid="remember-toggle" @change="onToggleRemember" />
              <span>记住偏好（仅本机，不含身份）</span>
            </label>
            <button type="button" class="link-btn" data-testid="reset-memory" @click="onResetMemory">清除记忆</button>
          </div>
        </details>

        <div v-if="agentView.trace.length" class="trace-box">
          <div class="trace-head">
            <h3><Glyph name="DataAnalysis" :size="14" />决策轨迹</h3>
            <button v-if="agentView.trace.length > 2" type="button" class="link-btn" @click="traceExpanded = !traceExpanded">
              {{ traceExpanded ? '收起' : `全部 ${agentView.trace.length} 条` }}
            </button>
          </div>
          <ol class="trace-list">
            <li v-for="entry in traceShown" :key="entry.id" :class="'trace-' + entry.tone">
              <span class="phase-tag" :class="'phase-' + entry.phase">{{ phaseLabel(entry.phase) }}</span>
              <div class="trace-text"><b>{{ entry.title }}</b><p>{{ entry.detail }}</p></div>
              <time :datetime="entry.at">{{ traceTime(entry.at) }}</time>
            </li>
          </ol>
        </div>

        <div class="drawer-foot">
          <button v-if="!['ENDED', 'SEATED'].includes(agentView.state)" type="button" class="link-btn subtle" data-testid="cancel-task" @click="onCancelTask">结束本次选座引导</button>
        </div>
      </div>

      <RepairSheet
        v-if="repairOpen && (repairView.hasActiveTask || repairView.myTickets.length > 0)"
        :view="repairView"
        :seats="seats"
        :original-seat="repairOriginalSeat"
        :avoided="repairAvoided"
        :planner-available="plannerAvailable"
        :avoid-unavailable-reason="plannerAvailable ? '' : '当前状态暂时无法避开换座'"
        :can-avoid="plannerAvailable && Boolean(repairOriginalSeat) && !repairView.active?.requiresRebind"
        :report-eligible="repairReportEligibility.eligible"
        :report-eligible-reason="repairReportEligibility.reason"
        :can-confirm="repairCanConfirm"
        :confirm-block-reason="repairConfirmBlockReason"
        :action-error="repairActionError"
        :history-only="!repairView.hasActiveTask"
        :model-configured="modelStatus.configured"
        :model-enabled="modelEnabled"
        @toggle-model="onToggleModel"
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
      </template>
    </aside>
  </Teleport>
</template>

<style scoped>
.sr-only{position:absolute;width:1px;height:1px;padding:0;margin:-1px;overflow:hidden;clip:rect(0,0,0,0);white-space:nowrap;border:0}
.guide-drawer{
  position:fixed;top:0;right:0;bottom:0;z-index:2200;
  width:min(440px,100vw);max-width:100vw;
  display:flex;flex-direction:column;
  background:#f7faf8;border-left:1px solid var(--line);
  box-shadow:-18px 0 46px #102c2626;
  color:var(--ink);font-size:14px;line-height:1.5;
  animation:drawer-in .2s ease-out;
}
@keyframes drawer-in{from{transform:translateX(28px);opacity:.6}to{transform:none;opacity:1}}
.guide-drawer.compact{
  top:auto;bottom:12px;left:12px;right:12px;width:auto;max-width:none;max-height:none;
  border:1px solid var(--line);border-radius:16px;box-shadow:0 10px 30px #102c2633;
  background:#fff;animation:none;
}
.compact-bar{display:flex;align-items:center;gap:8px;padding:10px 10px 10px 12px;min-width:0}
.compact-mark{width:34px;height:34px;border-radius:10px}
.compact-text{display:grid;gap:2px;min-width:0;flex:1 1 auto}
.compact-text b{font-size:13px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.compact-text small{font-size:11px;color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.compact-expand{flex:0 0 auto;min-height:44px}
.compact-close{width:44px;height:44px;flex:0 0 auto}
.drawer-head{
  display:flex;align-items:center;gap:10px;flex:0 0 auto;
  padding:14px 14px 14px 16px;background:#fff;border-bottom:1px solid var(--line);
}
.drawer-title{display:flex;align-items:center;gap:10px;min-width:0;margin-right:auto}
.drawer-mark{
  width:36px;height:36px;border-radius:11px;display:grid;place-items:center;flex:0 0 auto;
  background:linear-gradient(145deg,#007d66,#005a49);color:#fff;
}
.drawer-mark svg{width:22px;height:22px}
.drawer-title h2{font-size:17px;line-height:1.2;letter-spacing:0;margin:0}
.drawer-title small{display:block;margin-top:2px;font-size:11px;color:var(--muted);line-height:1.2}
.state-pill{
  display:inline-flex;align-items:center;gap:6px;flex:0 0 auto;
  padding:5px 9px;border-radius:999px;font-size:12px;font-weight:600;white-space:nowrap;
  background:#edf3f1;color:#3c5b54;
}
.state-pill i,.kind-chip i,.model-status i{width:6px;height:6px;border-radius:50%;background:currentColor;flex:0 0 auto}
.state-pill.tone-good{background:#e3f5ec;color:#07654f}
.state-pill.tone-warn{background:#fff2df;color:#8a5310}
.state-pill.tone-danger{background:#fdeae5;color:#a13f27}
.state-pill.tone-info{background:#e9f1fb;color:#2e5c96}
.drawer-close{
  width:38px;height:38px;flex:0 0 auto;border-radius:10px;display:grid;place-items:center;
  background:#f2f6f4;color:#48665e;
}
.drawer-close:hover{background:#e5efeb;color:var(--ink)}
.drawer-scroll{
  flex:1 1 auto;min-height:0;overflow-y:auto;overscroll-behavior:contain;
  padding:12px 14px 22px;display:grid;gap:10px;align-content:start;
}
.drawer-alert{margin:0;font-size:13px}
.task-card,.seat-card,.result-card,.plan-card,.question-card,.repair-dock,.trace-box,.memory-box{
  background:#fff;border:1px solid var(--line);border-radius:14px;
}
.task-card{padding:12px;display:grid;gap:10px}
.pref-block{display:grid;gap:7px;min-width:0}
.pref-block + .pref-block{padding-top:10px;border-top:1px dashed #e3ebe8}
.pref-title{display:flex;align-items:baseline;justify-content:space-between;gap:8px;font-size:12px;color:var(--muted)}
.pref-title span{font-weight:600;color:#42615a}
.pref-title b{font-weight:500;color:var(--muted);text-align:right}
.model-bar{display:flex;align-items:center;justify-content:space-between;gap:8px;min-height:28px}
.model-status{display:inline-flex;align-items:center;gap:6px;font-size:12px;font-weight:600;color:#4d6861}
.model-status i{background:#8aa39b}
.model-status.on{color:#006d59}
.model-status.on i{background:#0c9b7b}
.model-actions{display:flex;align-items:center;gap:2px}
.model-link,.link-btn{
  background:none;color:#246e60;font-size:12px;font-weight:500;padding:4px 6px;border-radius:6px;min-height:28px;
}
.model-link:hover,.link-btn:hover{background:#edf6f2;color:#005c4b}
.model-link.on{color:#8a5310}
.link-btn.subtle{color:#6a807a;font-size:12px}
.model-consent{margin:0;font-size:11px;color:#7c8f89;line-height:1.4}
.model-busy,.ok-note{font-size:12px;color:#07654f;margin:0}
.error-text{font-size:12px;color:#a13f27;margin:0}
.one-line{display:flex;gap:6px;min-width:0}
.one-line input{flex:1 1 auto;min-width:0;border:1px solid #d6e1dd;background:#fff;border-radius:9px;padding:9px 11px;font-size:13px;outline:none}
.one-line input:focus{border-color:var(--teal);box-shadow:0 0 0 3px #00775a12}
.btn{
  display:inline-flex;align-items:center;justify-content:center;gap:6px;white-space:nowrap;
  border:1px solid #d9e4df;background:#fff;color:var(--ink);border-radius:9px;padding:8px 12px;
  min-height:36px;font-size:13px;font-weight:500;transition:.15s;
}
.btn.compact{padding:6px 10px;min-height:32px;font-size:12px;border-radius:8px}
.btn.primary{background:var(--teal);color:#fff;border-color:var(--teal)}
.btn.primary-soft{background:#e8f5ef;color:#005c4b;border-color:#b9ded2}
.btn.ghost{background:transparent}
.btn:not(:disabled):hover{background:#f0f7f4;color:var(--teal);border-color:#abcfc2}
.btn.primary:not(:disabled):hover{background:#005b49;color:#fff;border-color:#005b49}
.btn:disabled{background:#edf2ef;color:#53675f;border-color:#dbe5e1;opacity:1}
.btn.on{background:#e8f5ef;color:#005c4b;border-color:#8ec7b5}
.model-suggestion{
  display:grid;gap:7px;padding:10px;border-radius:11px;background:#f4faf7;border:1px solid #cfe7dd;
}
.suggestion-head{display:flex;align-items:center;justify-content:space-between;gap:8px}
.badge{display:inline-flex;align-items:center;padding:3px 7px;border-radius:6px;font-size:11px;font-weight:600}
.badge.info{background:#e8f2fd;color:#2c5d97}
.suggestion-summary{margin:0;font-size:13px;font-weight:600;color:#183b34}
.suggestion-changes{margin:0;padding-left:17px;font-size:12px;color:#49645d;display:grid;gap:2px}
.model-clarify{margin:0;font-size:12px;color:#8a5310}
.group-row{display:flex;gap:6px;flex-wrap:wrap}
.group-chip{
  flex:1 1 52px;min-height:36px;border-radius:9px;border:1px solid #d9e4df;background:#fff;
  color:#35564f;font-size:13px;font-weight:600;
}
.group-chip.chosen{background:#e4f4ed;color:#005c4b;border-color:#7fc0ac}
.inline-field{display:flex;gap:6px;min-width:0}
.inline-field input{flex:1 1 auto;min-width:0;border:1px solid #d6e1dd;background:#fff;border-radius:9px;padding:8px 10px;font-size:13px;outline:none}
.inline-field input:focus{border-color:var(--teal);box-shadow:0 0 0 3px #00775a12}
.seated-actions{display:flex;gap:6px;flex-wrap:wrap}
.select-row{display:flex;gap:6px;align-items:center;flex-wrap:wrap}
.select-row select{
  flex:1 1 110px;min-width:0;border:1px solid #d6e1dd;background:#fff;border-radius:9px;
  padding:8px 10px;font-size:13px;outline:none;min-height:36px;
}
.seg-toggle{display:inline-flex;padding:2px;background:#edf3f1;border-radius:9px;flex:0 0 auto}
.seg-toggle button{
  border:none;background:transparent;color:#5f7770;font-size:12px;font-weight:500;
  border-radius:7px;padding:6px 10px;min-height:30px;
}
.seg-toggle button.chosen{background:#fff;color:#005c4b;font-weight:600;box-shadow:0 1px 3px #143a301f}
.seg-toggle button:disabled{color:#96a7a1}
.toggle-btn,.kind-toggle{
  display:inline-flex;align-items:center;gap:7px;border:1px solid #d9e4df;background:#fff;
  border-radius:9px;padding:7px 9px;font-size:12px;color:#3d5b54;min-height:36px;text-align:left;
}
.toggle-btn.on,.kind-toggle.on{border-color:#7fc0ac;background:#f0faf6;color:#005c4b}
.toggle-box{
  width:17px;height:17px;border-radius:5px;border:1.5px solid #b9cbc5;display:grid;place-items:center;flex:0 0 auto;background:#fff;
}
.toggle-btn.on .toggle-box,.kind-toggle.on .toggle-box{background:var(--teal);border-color:var(--teal);color:#fff}
.kind-toggles{display:grid;grid-template-columns:1fr 1fr;gap:6px}
.kind-toggle b{font-weight:600}
.remember-row{display:flex;align-items:center;gap:7px;font-size:12px;color:#48645d;cursor:pointer}
.remember-row input{width:16px;height:16px;accent-color:var(--teal);margin:0}
.split-check{padding-top:1px}
.seat-card{padding:11px 12px;display:grid;gap:9px;border-color:#c9e2d8;background:#f6fcf9}
.seat-card-head{display:flex;align-items:baseline;justify-content:space-between;gap:8px}
.seat-card-head b{font-size:14px}
.seat-card-head small{font-size:11px;color:var(--muted)}
.seat-actions{display:flex;gap:6px;flex-wrap:wrap}
.repair-dock{
  display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 12px;
  background:#fff8ee;border-color:#f0d9b8;
}
.dock-text{display:grid;gap:2px;min-width:0}
.dock-text b{font-size:12px;color:#7a4a0d}
.dock-text small{font-size:11px;color:#90734c;overflow-wrap:anywhere}
.question-card{padding:13px;display:grid;gap:9px;border-color:#ecd6b0;background:#fffbf4}
.question-card h3{margin:0;font-size:14px}
.question-card p{margin:0;font-size:12px;color:#5e6f69}
.question-options{display:flex;gap:6px;flex-wrap:wrap}
.task-error{padding:8px 10px;background:#fff1ec;border-radius:9px}
.plan-cards{display:grid;gap:8px}
.plan-cards-head{display:flex;align-items:center;justify-content:space-between}
.eyebrow{margin:0;font-size:11px;font-weight:600;letter-spacing:.4px;color:#6c827b}
.plan-card{padding:11px;display:grid;gap:8px;border-left:3px solid #94a9a2}
.plan-card.tone-primary,.plan-card.tone-a{border-left-color:#007d66}
.plan-card.tone-b{border-left-color:#3b6ea8}
.plan-card.tone-backup{border-left-color:#a8752c}
.plan-card.tone-adopted{border-left-color:#0b8b6e;background:#f6fcf9}
.plan-card.tone-pending{border-left-color:#b68636;background:#fffcf6}
.plan-card-head{
  display:flex;align-items:center;gap:9px;width:100%;padding:0;background:none;text-align:left;color:inherit;
}
.plan-badge{
  width:28px;height:28px;border-radius:8px;display:grid;place-items:center;flex:0 0 auto;
  background:#e6f2ee;color:#005c4b;font-size:12px;font-weight:700;
}
.plan-card.tone-b .plan-badge{background:#e8effa;color:#2f5f99}
.plan-card.tone-backup .plan-badge{background:#fbf0dd;color:#855310}
.plan-card.tone-pending .plan-badge{background:#fdf2df;color:#855310}
.plan-title{display:grid;gap:1px;min-width:0;margin-right:auto}
.plan-title b{font-size:13px;line-height:1.35}
.plan-title small{font-size:11px;color:var(--muted)}
.locate-hint{font-size:11px;color:#447a6c;flex:0 0 auto}
.plan-facts{display:flex;flex-wrap:wrap;align-items:center;gap:5px 7px;font-size:11px;color:#5c746d}
.fact-pill{background:#f0f5f3;padding:3px 7px;border-radius:6px;color:#3d5b54;font-weight:500}
.warn-chip{background:#fff0dc;color:#8a5310;padding:3px 7px;border-radius:6px;font-weight:600}
.fact-text{flex:1 1 auto;min-width:0}
.fact-tradeoff{flex:1 0 100%;color:#806a4c}
.plan-actions{display:flex;justify-content:flex-end;gap:6px}
.adopted-chip,.pending-chip{display:inline-flex;align-items:center;gap:5px;font-size:12px;font-weight:600;color:#07654f}
.pending-chip{color:#8a5310}
.result-card{padding:13px;display:grid;gap:8px;border-left:3px solid #93a8a1}
.result-card.tone-good{border-left-color:#0b8b6e;background:#f7fcf9}
.result-card.tone-warn{border-left-color:#c68a2e;background:#fffbf4}
.result-card.tone-danger{border-left-color:#c35b43;background:#fff7f4}
.result-card.tone-info{border-left-color:#4777ad;background:#f7faff}
.result-top{display:flex;align-items:center;justify-content:space-between;gap:8px}
.result-kicker{font-size:11px;font-weight:600;color:#6c827b;letter-spacing:.3px}
.kind-chip{display:inline-flex;align-items:center;gap:5px;font-size:11px;font-weight:600;color:#07654f}
.kind-chip.pending{color:#8a5310}
.result-card h3{margin:0;font-size:15px;line-height:1.4}
.result-summary{margin:0;font-size:12.5px;color:#48625b}
.reasons{margin:0;padding-left:17px;display:grid;gap:3px;font-size:12px;color:#48625b}
.result-actions{display:flex;gap:6px;flex-wrap:wrap;margin-top:2px}
.memory-box{overflow:hidden}
.memory-box summary{
  display:flex;align-items:center;justify-content:space-between;gap:8px;padding:10px 12px;
  cursor:pointer;list-style:none;font-size:12px;font-weight:600;color:#3c5b54;
}
.memory-box summary::-webkit-details-marker{display:none}
.memory-box summary span{display:inline-flex;align-items:center;gap:6px}
.memory-box summary small{font-weight:400;color:var(--muted);font-size:11px}
.memory-body{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:0 12px 10px;flex-wrap:wrap}
.trace-box{padding:11px 12px;display:grid;gap:8px}
.trace-head{display:flex;align-items:center;justify-content:space-between;gap:8px}
.trace-head h3{margin:0;font-size:12px;display:inline-flex;align-items:center;gap:5px;color:#3c5b54}
.trace-list{list-style:none;margin:0;padding:0;display:grid;gap:8px}
.trace-list li{display:grid;grid-template-columns:auto 1fr auto;gap:7px;align-items:start;font-size:11px}
.phase-tag{padding:2px 5px;border-radius:5px;background:#eef4f2;color:#4c6860;font-size:10px;font-weight:600;white-space:nowrap}
.phase-tag.phase-model{background:#e9f1fb;color:#2e5c96}
.phase-tag.phase-repair{background:#fdf1df;color:#855310}
.trace-text b{display:block;font-size:11.5px;color:#324f48}
.trace-text p{margin:1px 0 0;color:#647a73;line-height:1.45;overflow-wrap:anywhere}
.trace-list time{color:#84968f;font-size:10px;white-space:nowrap}
.drawer-foot{display:flex;justify-content:center;padding:2px 0 4px}
:is(.guide-drawer button,.guide-drawer input,.guide-drawer select):focus-visible{outline:3px solid var(--teal);outline-offset:2px}
@media (max-width:640px){
  .guide-drawer{
    top:auto;left:0;right:0;bottom:0;width:100%;max-height:88vh;max-height:88dvh;
    border-left:none;border-top:1px solid var(--line);border-radius:18px 18px 0 0;
    box-shadow:0 -16px 42px #102c2633;animation:sheet-in .22s ease-out;
  }
  @keyframes sheet-in{from{transform:translateY(28px);opacity:.6}to{transform:none;opacity:1}}
  .guide-drawer.compact{
    top:auto;left:0;right:0;bottom:0;width:100%;border-left:none;border-right:none;border-bottom:none;
    border-radius:16px 16px 0 0;padding-bottom:env(safe-area-inset-bottom);
  }
  .compact-bar{padding:8px 10px 8px 12px;gap:6px}
  .compact-mark{width:32px;height:32px}
  .compact-expand{padding:8px 10px;font-size:12px}
  .drawer-head{padding:12px 12px 10px 14px}
  .drawer-scroll{padding:10px 12px calc(18px + env(safe-area-inset-bottom))}
  .btn.compact,.group-chip,.seg-toggle button,.model-link,.link-btn,.toggle-btn,.kind-toggle,.select-row select,.inline-field input,.one-line input{min-height:44px}
  .drawer-close{width:44px;height:44px}
  .plan-card-head{min-height:44px}
  .btn.compact{padding:8px 12px;font-size:13px}
  .kind-toggles{grid-template-columns:1fr}
}
</style>

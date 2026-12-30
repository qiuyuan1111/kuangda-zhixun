<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import Glyph from '@/studio/Glyph.vue'
import {
  formatDateTime,
  restrictionNote,
  seatPresentation,
  type SeatPoint,
} from '@/modules/d/rules'
import RepairMiniMap from './RepairMiniMap.vue'
import type { RepairView } from './repairSession'
import {
  PROBLEM_TYPES,
  PROBLEM_TYPE_META,
  problemTypeLabel,
  ticketStatusLabel,
  type RepairProblemType,
  type TicketStatus,
} from './types'

const props = defineProps<{
  view: RepairView
  seats: SeatPoint[]
  originalSeat: SeatPoint | null
  avoided: boolean
  plannerAvailable: boolean
  groupSize: number
  avoidUnavailableReason?: string
  canAvoid: boolean
  reportEligible: boolean
  reportEligibleReason?: string
  canConfirm: boolean
  confirmBlockReason?: string
  actionError?: string
  /** 无活动草稿时仅展示“我的上报记录”，用于页面刷新后进入本人进度。 */
  historyOnly?: boolean
  modelConfigured?: boolean
  modelEnabled?: boolean
  locationNote?: string
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'input-text', value: string): void
  (event: 'analyze'): void
  (event: 'select-type', value: RepairProblemType | null): void
  (event: 'edit-description', value: string): void
  (event: 'toggle-keep-peers', value: boolean): void
  (event: 'confirm-report'): void
  (event: 'retry-same'): void
  (event: 'verify-unknown'): void
  (event: 'avoid-and-switch'): void
  (event: 'undo-avoid'): void
  (event: 'discard-draft'): void
  (event: 'refresh-mine'): void
  (event: 'toggle-model'): void
}>()

const sheet = ref<HTMLElement>()
const active = computed(() => props.view.active)
const status = computed(() => active.value?.submission.status ?? 'EDITING')
const inputLocked = computed(() =>
  ['SIGNING', 'SENDING', 'ACCEPTED', 'UNKNOWN'].includes(status.value),
)
const descriptionCount = computed(() => (active.value ? [...active.value.description].length : 0))
const quickTypes = computed<RepairProblemType[]>(() => {
  const suggested = active.value?.suggestedTypes ?? []
  return suggested.length > 0 ? suggested : [...PROBLEM_TYPES]
})
const descriptionPlaceholder = computed(() => {
  const type = active.value?.type
  return type
    ? PROBLEM_TYPE_META[type].placeholder
    : '例如：椅背断了，另外两个人尽量别动；或：图上是空的，现场坐了人。'
})
const confirmDisabled = computed(() => {
  const task = active.value
  if (!task) return true
  if (['SIGNING', 'SENDING', 'ACCEPTED', 'UNKNOWN'].includes(task.submission.status)) return true
  return !props.canConfirm
})
const confirmHint = computed(() => {
  const task = active.value
  if (!task) return ''
  if (task.submission.status === 'SIGNING') return '正在核对座位…'
  if (task.submission.status === 'SENDING') return '正在上报，请稍候。'
  if (!props.reportEligible) {
    return props.reportEligibleReason ?? '当前原座不可上报，仅可本次避开或换座。'
  }
  if (task.requiresRebind) return task.bindingWarning ?? '请重新点选原故障座位确认报修对象。'
  if (!task.draftReady) return '请先核对分类并填写报修草稿。'
  return props.confirmBlockReason ?? ''
})
const confirmButtonLabel = computed(() => {
  if (status.value === 'SIGNING') return '正在签发上下文…'
  if (status.value === 'SENDING') return '正在上报…'
  if (status.value === 'FAILED') return '重新核对并上报'
  return '确认并上报'
})
const originalStateLabel = computed(() => {
  if (!props.originalSeat) return '原座不在当前页面'
  return seatPresentation(props.originalSeat).label
})
const canDiscard = computed(() => {
  const task = active.value
  if (!task) return false
  return ['EDITING', 'FAILED'].includes(task.submission.status)
})
const currentTicketNo = computed(
  () => active.value?.submission.ticketNo ?? props.view.myTickets[0]?.ticketNo ?? null,
)
const modelHint = computed(() => {
  if (!props.modelConfigured) return '本地规则整理'
  return props.modelEnabled
    ? '模型增强已开启：仅发送脱敏单句，失败自动回退'
    : '本地规则整理；可在选座助手中开启模型增强'
})
const analysisSourceLabel = computed(() => {
  if (active.value?.analysisSource === 'ADAPTER') return '模型整理，待核对'
  if (active.value?.analysisSource === 'FALLBACK_RULE') return '模型暂不可用，已用本地规则'
  return ''
})

function formatTime(value: string | null | undefined): string {
  return value && Number.isFinite(Date.parse(value)) ? formatDateTime(value) : '—'
}

function ticketTone(value: TicketStatus | string): string {
  if (value === 'REPAIRED') return 'good'
  if (value === 'PROCESSING') return 'info'
  if (value === 'CLOSED') return 'muted'
  return 'warn'
}

function onInput(event: Event) {
  emit('input-text', (event.target as HTMLTextAreaElement).value)
}

function onDescription(event: Event) {
  emit('edit-description', (event.target as HTMLTextAreaElement).value)
}

function onKeepPeers(event: Event) {
  emit('toggle-keep-peers', (event.target as HTMLInputElement).checked)
}

function onPickType(value: RepairProblemType) {
  emit('select-type', active.value?.type === value ? null : value)
}

onMounted(() => {
  sheet.value?.focus({ preventScroll: true })
})

watch(status, async (next) => {
  if (next !== 'ACCEPTED' && next !== 'UNKNOWN') return
  await nextTick()
  sheet.value?.scrollTo({ top: 0 })
})

watch(() => active.value?.analysisBusy, async (busy, wasBusy) => {
  if (busy || !wasBusy || !active.value?.draftReady) return
  await nextTick()
  sheet.value?.querySelector('.report-block')?.scrollIntoView({ block: 'nearest' })
})
</script>

<template>
      <section ref="sheet" class="repair-sheet" aria-label="报修与换座" tabindex="-1" data-testid="repair-sheet">
        <p v-if="actionError" class="alert sheet-alert" role="alert">{{ actionError }}</p>

        <template v-if="active">
          <p v-if="active.bindingWarning" class="alert sheet-alert" role="alert">
            <Glyph name="Warning" :size="16" />{{ active.bindingWarning }}
          </p>

          <section class="origin-card" aria-label="原故障座位核对">
            <div class="origin-head">
              <div>
                <p class="eyebrow">{{ status === 'ACCEPTED' ? '上报位置' : '核对原座' }}</p>
                <h3>{{ active.originalLabel }}</h3>
              </div>
              <div class="origin-badges">
                <span
                  class="badge"
                  :class="originalSeat?.displayState === 'FREE' ? 'good' : 'muted'"
                  >{{ originalStateLabel }}</span
                >
                <span v-if="originalSeat?.restricted === true" class="badge warn"
                  >平台暂停推荐</span
                >
                <span
                  v-else-if="originalSeat && typeof originalSeat.restricted !== 'boolean'"
                  class="badge warn"
                  >限制待核</span
                >
                <span v-if="avoided" class="badge avoid-badge"><i>避</i>本次主动避开</span>
              </div>
            </div>
            <p v-if="locationNote" class="location-note" data-testid="repair-location-note">{{ locationNote }}</p>
            <RepairMiniMap :seats="seats" :original-key="active.originalSeatKey" />
            <p v-if="!reportEligible" class="block-note" role="note">
              <Glyph name="Warning" :size="15" />
              <span>
                {{
                  reportEligibleReason ||
                  restrictionNote(originalSeat ?? {}) ||
                  '当前原座不可上报。'
                }}
              </span>
            </p>

            <div class="swap-choice">
              <label v-if="groupSize > 1" class="keep-row">
                <input type="checkbox" :checked="active.keepPeers" :disabled="inputLocked" @change="onKeepPeers" />
                <span><b>换座时尽量保留同伴位置</b></span>
              </label>
              <div class="decision-actions">
                <button
                  v-if="!avoided"
                  type="button"
                  class="btn" data-testid="repair-avoid"
                  :disabled="!canAvoid"
                  @click="emit('avoid-and-switch')"
                >
                  <Glyph name="Aim" :size="15" />避开此座并换座
                </button>
                <button
                  v-else
                  type="button"
                  class="btn"
                  :disabled="!plannerAvailable"
                  @click="emit('close')"
                >
                  <Glyph name="View" :size="15" />查看换座结果
                </button>
                <button
                  v-if="avoided"
                  type="button"
                  class="btn ghost compact"
                  :disabled="!plannerAvailable"
                  @click="emit('undo-avoid')"
                >
                  撤销本次避开
                </button>
              </div>
              <small v-if="!plannerAvailable" class="muted decision-note">
                {{ avoidUnavailableReason || '当前未启用连座规划，仅可上报或返回普通座位图。' }}
              </small>
              <small v-else class="muted decision-note">{{ avoided ? '已避开原座，报修位置保持不变' : '换座不会提交工单' }}</small>
            </div>
          </section>

          <section v-if="status !== 'ACCEPTED' && status !== 'UNKNOWN'" class="draft-form" :aria-busy="active.analysisBusy">
            <label class="field-label" for="repair-issue-input"
              >哪里出了问题？</label
            >
            <textarea
              id="repair-issue-input"
              class="issue-input"
              rows="2"
              maxlength="500"
              :value="active.inputText"
              :disabled="inputLocked"
              placeholder="例如，椅背断了，其他人尽量别动"
              @input="onInput"
            />
            <div class="analyze-row">
              <button
                type="button"
                class="btn compact analyze-btn" data-testid="repair-analyze"
                :disabled="inputLocked || active.analysisBusy || !active.inputText.trim()"
                @click="emit('analyze')"
              >
                <Glyph name="Reading" :size="15" />{{
                  active.analysisBusy ? '正在整理…' : '识别并整理'
                }}
              </button>
              <button
                v-if="modelConfigured"
                type="button"
                class="model-mini-toggle"
                :class="{ on: modelEnabled }"
                data-testid="repair-model-toggle"
                :aria-pressed="Boolean(modelEnabled)"
                @click="emit('toggle-model')"
              >{{ modelEnabled ? '模型增强 开' : '模型增强 关' }}</button>
              <small v-if="modelConfigured" class="muted">{{ modelHint }}</small>
            </div>

            <p v-if="active.analysisError" class="alert compact-alert" role="alert">
              {{ active.analysisError }}
            </p>

            <div v-if="active.clarification" class="clarify-card" role="status">
              <span v-if="analysisSourceLabel" class="analysis-source" :class="{ fallback: active.analysisSource === 'FALLBACK_RULE' }">{{ analysisSourceLabel }}</span>
              <p><Glyph name="Warning" :size="15" />{{ active.clarification }}</p>
              <div class="quick-types">
                <button
                  v-for="type in quickTypes"
                  :key="type"
                  type="button"
                  class="quick-type"
                  :class="{ chosen: active.type === type }"
                  :disabled="inputLocked"
                  @click="emit('select-type', type)"
                >
                  {{ problemTypeLabel(type) }}
                </button>
              </div>
              <small>可直接选分类，或只换座不报修。</small>
            </div>
            <p v-else-if="active.parserNotice && (!active.draftReady || analysisSourceLabel)" class="notice-line" role="status">
              <span v-if="analysisSourceLabel" class="analysis-source" :class="{ fallback: active.analysisSource === 'FALLBACK_RULE' }">{{ analysisSourceLabel }}</span>
              <Glyph name="Check" :size="14" />{{ active.parserNotice }}
            </p>

            <fieldset class="type-fieldset">
              <legend>问题分类</legend>
              <div class="type-grid" role="group" aria-label="问题分类">
                <button
                  v-for="item in PROBLEM_TYPES"
                  :key="item"
                  type="button"
                  class="type-option"
                  :class="{ chosen: active.type === item }"
                  :aria-pressed="active.type === item"
                  :disabled="inputLocked"
                  @click="onPickType(item)"
                >
                  <b>{{ PROBLEM_TYPE_META[item].label }}</b>
                </button>
              </div>
            </fieldset>

            <div class="desc-head">
              <label class="field-label" for="repair-draft-desc"
                >报修草稿</label
              >
              <small class="muted" :class="{ over: descriptionCount > 500 }"
                >{{ descriptionCount }} / 500</small
              >
            </div>
            <textarea
              id="repair-draft-desc"
              class="desc-input"
              rows="2"
              maxlength="500"
              :value="active.description"
              :disabled="inputLocked"
              :placeholder="descriptionPlaceholder"
              @input="onDescription"
            />
            <p v-if="active.description.trim()" class="desc-help" :class="{ warn: !active.draftReady }">
              {{
                active.draftReady
                  ? '提交前会去除手机号、学号等个人信息。'
                  : active.draftValidationMessage
              }}
            </p>
          </section>

          <section class="decision-section" aria-label="确认上报">
            <div class="decision-block report-block">
              <div
                v-if="status === 'ACCEPTED'"
                class="receipt-card"
                role="status"
                data-testid="repair-receipt"
              >
                <div class="receipt-top">
                  <span class="badge good"
                    ><Glyph name="CircleCheck" :size="13" />{{
                      active.submission.ticketStatus && active.submission.ticketStatus !== 'PENDING'
                        ? `已受理 · ${ticketStatusLabel(active.submission.ticketStatus)}`
                        : '已受理，待处理'
                    }}</span
                  >
                  <span class="badge info">工单回执</span>
                </div>
                <p class="receipt-no">
                  工单号 <code>{{ active.submission.ticketNo }}</code>
                </p>
                <p class="receipt-meta">
                  {{ active.originalLabel }} · {{ problemTypeLabel(active.type) }} · 创建
                  {{ formatTime(active.submission.createdAt) }}
                </p>
                <p class="muted small">已收到反馈，座位状态以平台核实为准。</p>
              </div>

              <div v-else-if="status === 'UNKNOWN'" class="unknown-card" role="alert">
                <p class="unknown-title"><Glyph name="Warning" :size="16" />提交结果待核实</p>
                <p>{{ active.submission.errorMessage }}</p>
                <p v-if="active.submission.verifiedNotFound" class="verified-note">
                  已核实本人记录，暂未查到对应工单；可重试同一请求，不会重复建单。
                </p>
                <div class="unknown-actions">
                  <button
                    type="button"
                    class="btn"
                    :disabled="view.mineLoading"
                    @click="emit('verify-unknown')"
                  >
                    <Glyph name="Search" :size="15" />{{
                      view.mineLoading ? '核实中…' : '核实本人工单'
                    }}
                  </button>
                  <button
                    type="button"
                    class="btn primary"
                    :disabled="view.mineLoading"
                    @click="emit('retry-same')"
                  >
                    <Glyph name="Refresh" :size="15" />重试同一请求
                  </button>
                </div>
                <small class="muted">重试沿用同一请求，不会重复建单。</small>
              </div>

              <template v-else>
                <p v-if="active.submission.errorMessage" class="alert compact-alert" role="alert">
                  {{ active.submission.errorMessage }}
                </p>
                <div class="confirm-row">
                  <button
                    type="button"
                    class="btn primary confirm-btn" data-testid="repair-confirm"
                    :disabled="confirmDisabled"
                    @click="emit('confirm-report')"
                  >
                    <Glyph name="Document" :size="16" />{{ confirmButtonLabel }}
                  </button>
                  <button
                    v-if="canDiscard"
                    type="button"
                    class="btn ghost compact"
                    :disabled="inputLocked"
                    @click="emit('discard-draft')"
                  >
                    放弃草稿
                  </button>
                </div>
                <small
                  v-if="confirmHint"
                  class="muted decision-note"
                  :class="{ 'hint-warn': status !== 'FAILED' || !confirmDisabled }"
                >
                  {{ confirmHint }}
                </small>
              </template>
            </div>
          </section>
        </template>

        <section class="mine-section" aria-label="我的上报记录">
          <div class="mine-head">
            <div>
              <h3><Glyph name="Tickets" :size="16" />我的上报记录</h3>
              <small class="muted">仅显示当前学生的上报记录。</small>
            </div>
            <button
              type="button"
              class="btn compact"
              :disabled="view.mineLoading"
              @click="emit('refresh-mine')"
            >
              <Glyph name="Refresh" :size="14" />{{ view.mineLoading ? '刷新中…' : '刷新进度' }}
            </button>
          </div>
          <p v-if="view.mineError" class="alert compact-alert" role="alert">{{ view.mineError }}</p>
          <p v-if="!view.myTickets.length && !view.mineLoading" class="muted mine-empty">
            暂无本人上报记录。
          </p>
          <ul v-else class="ticket-list">
            <li
              v-for="item in view.myTickets"
              :key="item.ticketNo"
              class="ticket-item"
              :class="{ current: item.ticketNo === currentTicketNo }"
            >
              <div class="ticket-top">
                <code>{{ item.ticketNo }}</code>
                <span class="badge" :class="ticketTone(item.status)">{{
                  ticketStatusLabel(item.status)
                }}</span>
              </div>
              <p class="ticket-desc">
                <b>{{ problemTypeLabel(item.type) }}</b> · {{ item.description }}
              </p>
              <small class="muted"
                >创建 {{ formatTime(item.createdAt) }} · 更新
                {{ formatTime(item.updatedAt) }}</small
              >
            </li>
          </ul>
        </section>

        <footer class="sheet-foot">
          <button type="button" class="link-btn" aria-label="收起报修面板" @click="emit('close')">
            返回选座推荐
          </button>
        </footer>
      </section>
</template>

<style scoped>
.repair-sheet {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 12px 14px calc(18px + env(safe-area-inset-bottom));
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px;
  align-content: start;
  outline: none;
  scrollbar-width: thin;
  scrollbar-color: #b7cbc5 transparent;
}
.repair-sheet button {min-height: 44px}
.swap-choice {grid-column: 1 / -1; display: flex; align-items: center; flex-wrap: wrap; gap: 4px 12px}
.swap-choice .decision-note {color: #48665e}
.swap-choice .keep-row {width: 100%}
.sheet-alert {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 0 !important;
  font-size: 12.5px;
  line-height: 1.55;
}
.origin-card {
  display: grid;
  gap: 8px;
  padding: 12px 13px;
  border-radius: 14px;
  border: 1px solid #d9e5e1;
  background: #fff;
  grid-template-columns: minmax(0, 1fr) 44%;
  align-items: center;
}
.origin-card > :deep(.mini-map) {grid-area: 1 / 2}
.origin-card :deep(.mini-meta) {display: none}
.origin-card > .location-note, .origin-card > .block-note {grid-column: 1 / -1}
.origin-head {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.origin-head h3 {
  margin-top: 2px;
  font-size: 17px;
}
.location-note {margin: 6px 0; padding: 6px 8px; border-radius: 8px; background: #fff6e8; border: 1px solid #f0d9b6; color: #7d440b; font-size: 12px; line-height: 1.5}
.origin-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  justify-content: flex-start;
}
.avoid-badge {
  background: #fff0dc;
  color: #82450a;
  gap: 4px;
}
.avoid-badge i {
  font-style: normal;
  width: 16px;
  height: 16px;
  border-radius: 5px;
  background: #b45309;
  color: white;
  font-size: 10px;
  font-weight: 750;
  display: inline-grid;
  place-items: center;
}
.block-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 7px 9px;
  border-radius: 9px;
  background: #fff1e8;
  color: #8a3d1e;
  font-size: 12px;
  line-height: 1.55;
}
.block-note :deep(.el-icon) {
  margin-top: 2px;
  flex-shrink: 0;
}
.draft-form {
  display: grid;
  gap: 7px;
  padding: 12px 13px;
  border-radius: 14px;
  background: white;
  border: 1px solid var(--line);
}
.field-label {
  font-size: 13px;
  font-weight: 700;
  color: #29433e;
}
.field-label small {
  font-weight: 400;
  color: var(--muted);
  margin-left: 4px;
  font-size: 11.5px;
}
.issue-input,
.desc-input {
  width: 100%;
  border: 1px solid #d4e1dc;
  border-radius: 10px;
  padding: 8px 10px;
  background: #fbfdfc;
  outline: none;
  font-size: 14px;
  line-height: 1.55;
  resize: vertical;
}
.issue-input {
  min-height: 56px;
}
.desc-input {min-height: 60px}
.issue-input:focus,
.desc-input:focus {
  border-color: var(--teal);
  box-shadow: 0 0 0 3px #00775a12;
  background: white;
}
.issue-input:disabled,
.desc-input:disabled {
  background: #f0f4f2;
  color: #526660;
}
.analyze-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 9px;
}
.analyze-row small {
  flex: 1 1 190px;
  font-size: 11px;
  line-height: 1.45;
}
.analyze-btn {
  min-height: 44px;
  padding: 6px 11px;
  font-size: 14px;
  flex: 1 1 auto;
}
.clarify-card {
  display: grid;
  gap: 6px;
  padding: 9px 10px;
  border-radius: 11px;
  background: #fff5e5;
  border: 1px solid #f0d3a5;
}
.clarify-card p {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  font-size: 12.5px;
  line-height: 1.55;
  color: #7b450d;
  font-weight: 600;
}
.clarify-card p :deep(.el-icon) {
  margin-top: 2px;
  flex-shrink: 0;
}
.clarify-card > small {
  color: #8a6a44;
  font-size: 11.5px;
  line-height: 1.45;
}
.quick-types {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.quick-type {
  min-height: 44px;
  padding: 6px 11px;
  border-radius: 9px;
  border: 1px solid #dfb97f;
  background: white;
  color: #7c460e;
  font-size: 12.5px;
  font-weight: 650;
}
.quick-type:hover:not(:disabled) {
  background: #fff0d8;
}
.quick-type.chosen {
  background: var(--teal);
  border-color: var(--teal);
  color: white;
}
.notice-line {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  padding: 6px 9px;
  border-radius: 9px;
  background: #eef7f4;
  color: #275e53;
  font-size: 12px;
  line-height: 1.5;
}
.notice-line :deep(.el-icon) {
  margin-top: 2px;
  flex-shrink: 0;
  color: var(--teal);
}
.type-fieldset {
  border: 0;
  padding: 0;
  margin: 2px 0 0;
  display: grid;
  gap: 6px;
}
.type-fieldset legend {
  padding: 0;
  font-size: 13px;
  font-weight: 700;
  color: #29433e;
}
.type-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
}
.type-option {
  display: grid;
  gap: 2px;
  align-content: center;
  min-height: 44px;
  padding: 7px 8px;
  border-radius: 11px;
  border: 1.5px solid #d9e5e1;
  background: white;
  text-align: center;
  color: #46605a;
}
.type-option:hover:not(:disabled) {
  border-color: #8ebfaf;
  background: #f5fbf8;
}
.type-option.chosen {
  border-color: var(--teal);
  background: #e9f7f2;
  color: #074f41;
  box-shadow: inset 0 0 0 1px var(--teal);
}
.type-option b {
  font-size: 12.5px;
  font-weight: 700;
  line-height: 1.35;
}
.desc-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-top: 2px;
}
.desc-head .over {
  color: #a23b28;
  font-weight: 700;
}
.desc-help {
  font-size: 11.5px;
  color: #6d817c;
  line-height: 1.45;
}
.desc-help.warn {
  color: #8a5312;
}
.keep-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-height: 44px;
  padding: 7px 9px;
  border-radius: 10px;
  background: #f4f9f7;
  cursor: pointer;
  margin-top: 1px;
}
.keep-row input {
  width: 18px;
  height: 18px;
  margin-top: 1px;
  accent-color: var(--teal);
  flex-shrink: 0;
}
.keep-row span {
  display: grid;
  gap: 1px;
}
.keep-row b {
  font-size: 12.5px;
  font-weight: 650;
  color: #2f5149;
}
.keep-row small {
  font-size: 11px;
  color: #6f827e;
  line-height: 1.45;
}
.compact-alert {
  margin: 0 !important;
  padding: 7px 9px !important;
  font-size: 12px;
  line-height: 1.55;
}
.decision-section {
  display: grid;
  gap: 9px;
}
.decision-block {
  display: grid;
  gap: 7px;
  padding: 12px 13px;
  border-radius: 14px;
  background: white;
  border: 1px solid var(--line);
}
.decision-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
}
.decision-actions .btn {
  min-height: 44px;
  padding: 7px 12px;
  font-size: 13px;
}
.decision-note {
  display: block;
  font-size: 11.5px;
  line-height: 1.5;
  color: #6a7f7a;
}
.hint-warn {
  color: #8b5313;
}
.report-block .confirm-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
}
.report-block .confirm-row .btn {
  min-height: 44px;
}
.confirm-btn {
  min-height: 44px;
  padding: 8px 14px;
  font-size: 13.5px;
}
.receipt-card {
  display: grid;
  gap: 5px;
  padding: 10px 11px;
  border-radius: 11px;
  background: #ebf9f2;
  border: 1px solid #bfe5d5;
}
.receipt-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.receipt-no {
  font-size: 13px;
  color: #26453f;
}
.receipt-no code {
  margin-left: 4px;
  padding: 2px 7px;
  border-radius: 6px;
  background: white;
  color: #075c49;
  font-size: 13px;
  font-weight: 700;
  overflow-wrap: anywhere;
}
.receipt-meta {
  font-size: 12px;
  color: #4e6862;
  line-height: 1.5;
}
.unknown-card {
  display: grid;
  gap: 6px;
  padding: 10px 11px;
  border-radius: 11px;
  background: #fff4e2;
  border: 1px solid #efd2a3;
  color: #73420c;
}
.unknown-title {
  display: flex;
  align-items: center;
  gap: 5px;
  font-weight: 700;
  font-size: 13px;
}
.unknown-card p {
  font-size: 12px;
  line-height: 1.55;
}
.verified-note {
  padding: 5px 7px;
  border-radius: 7px;
  background: #ffffffa8;
  font-weight: 600;
}
.unknown-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
}
.unknown-actions .btn {
  min-height: 44px;
  padding: 7px 11px;
  font-size: 12.5px;
}
.mine-section {
  display: grid;
  gap: 8px;
  padding: 12px 13px;
  border-radius: 14px;
  background: white;
  border: 1px solid var(--line);
}
.mine-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.mine-head h3 {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  font-size: 14px;
}
.mine-head small {
  display: block;
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.45;
}
.mine-head .btn {
  min-height: 44px;
  padding: 5px 9px;
  font-size: 12px;
  flex-shrink: 0;
}
.mine-empty {
  padding: 7px 0 2px;
  font-size: 12px;
  line-height: 1.55;
}
.ticket-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 7px;
}
.ticket-item {
  display: grid;
  gap: 3px;
  padding: 9px 10px;
  border-radius: 11px;
  border: 1px solid #e2ebe8;
  background: #fafcfb;
}
.ticket-item.current {
  border-color: #a6d2c1;
  background: #f4fbf8;
}
.ticket-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.ticket-top code {
  font-size: 11.5px;
  font-weight: 650;
  color: #294942;
  overflow-wrap: anywhere;
}
.ticket-desc {
  font-size: 12px;
  line-height: 1.5;
  color: #405b55;
  overflow-wrap: anywhere;
}
.ticket-item > small {
  font-size: 10.5px;
}
.mini-btn {
  min-height: 44px;
  padding: 4px 8px;
  border-radius: 8px;
  border: 1px solid #d6e3de;
  background: white;
  color: #3b5c54;
  font-size: 11px;
  font-weight: 600;
}
.mini-btn:hover:not(:disabled) {
  border-color: #85b8a7;
  background: #f1f9f6;
  color: #075846;
}
.sheet-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 4px 10px;
  padding-top: 4px;
}
.sheet-foot .link-btn {
  min-height: 44px;
  font-size: 12.5px;
}
.sheet-foot span {
  flex: 1 1 210px;
  text-align: right;
  font-size: 10.5px;
  line-height: 1.4;
}
@media (max-width: 760px) {
  .repair-sheet {padding: 10px 12px calc(14px + env(safe-area-inset-bottom))}
  .origin-card {
    padding: 10px 11px;
    gap: 6px;
  }
  .origin-head h3 {
    font-size: 16px;
  }
  .draft-form {
    padding: 10px 11px;
    gap: 6px;
  }
  .issue-input {
    min-height: 52px;
  }
  .type-option {
    min-height: 44px;
    padding: 6px;
  }
  .decision-block,
  .mine-section {
    padding: 10px 11px;
  }
  .decision-actions .btn,
  .unknown-actions .btn,
  .confirm-btn {
    min-height: 44px;
  }
  .mini-btn {
    min-height: 44px;
    padding: 6px 9px;
    font-size: 12px;
  }
  .quick-type {
    min-height: 44px;
  }
  .analyze-btn {
    min-height: 44px;
  }
  .sheet-foot span {
    text-align: left;
  }
}
@media (max-width: 370px) {
  .type-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .type-option {
    min-height: 48px;
  }
}

.model-mini-toggle {
  min-height: 44px;
  padding: 0 10px;
  border-radius: 9px;
  border: 1px solid #d9e5e1;
  background: #fff;
  color: #526c65;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}
.model-mini-toggle.on {
  border-color: #a6d4c4;
  background: #edf8f3;
  color: #075c49;
}
.analysis-source {
  display: inline-flex;
  align-items: center;
  margin-right: 6px;
  padding: 2px 7px;
  border-radius: 999px;
  background: #eaf4fb;
  color: #275f8f;
  font-size: 10.5px;
  font-weight: 650;
}
.analysis-source.fallback {
  background: #fff2dd;
  color: #8a4a09;
}
</style>

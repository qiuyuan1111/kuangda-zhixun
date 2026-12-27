<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import Glyph from '@/studio/Glyph.vue'
import SeatIcon from './SeatIcon.vue'
import {
  DISPLAY_STATE_META, DISPLAY_STATE_ORDER, layoutSeats, seatPresentation, seatSummary,
  TARGET_SIZE, type DisplayState, type SeatPoint,
} from '../rules'

const props = defineProps<{
  seats: SeatPoint[]
  selectedKey?: string | null
  interactive?: boolean
  replay?: boolean
}>()
const emit = defineEmits<{ select: [seat: SeatPoint] }>()
const selectable = computed(() => props.interactive && !props.replay)
const summary = computed(() => seatSummary(props.seats))
const layout = computed(() => layoutSeats(props.seats))
const marks = computed(() => layout.value.items.map(seat => {
  const state = DISPLAY_STATE_ORDER.includes(seat.displayState) ? seat.displayState : 'UNCONFIRMED'
  const presentation = seatPresentation(props.replay ? { ...seat, restricted: false } : seat)
  return { seat, state, ...presentation }
}))
const focus = ref<DisplayState | null>(null)
const zoom = ref(1)
const viewport = ref<HTMLDivElement>()

const region = ref({ x: 0, y: 0, width: 100, height: 100 })
const scrollable = computed(() => region.value.width < 100 || region.value.height < 100)
let resize: ResizeObserver | undefined

function syncRegion() {
  const box = viewport.value
  if (!box || !box.scrollWidth || !box.scrollHeight) return
  region.value = {
    x: box.scrollLeft / box.scrollWidth * 100,
    y: box.scrollTop / box.scrollHeight * 100,
    width: box.clientWidth / box.scrollWidth * 100,
    height: box.clientHeight / box.scrollHeight * 100,
  }
}

function pan(event: MouseEvent) {
  const box = viewport.value
  if (!box) return
  const area = (event.currentTarget as HTMLElement).getBoundingClientRect()
  const x = event.detail ? (event.clientX - area.left) / area.width : 0.5
  const y = event.detail ? (event.clientY - area.top) / area.height : 0.5
  box.scrollLeft = box.scrollWidth * x - box.clientWidth / 2
  box.scrollTop = box.scrollHeight * y - box.clientHeight / 2
}

onMounted(() => {
  const box = viewport.value
  if (!box) return
  box.scrollLeft = (box.scrollWidth - box.clientWidth) / 2
  let width = box.clientWidth
  let height = box.clientHeight
  resize = new ResizeObserver(() => {
    if (width !== box.clientWidth || height !== box.clientHeight) {
      const center = (region.value.x + region.value.width / 2) / 100
      box.scrollLeft = center * box.scrollWidth - box.clientWidth / 2
      width = box.clientWidth
      height = box.clientHeight
      revealSelection()
    }
    syncRegion()
  })
  resize.observe(box)
  resize.observe(box.querySelector('.canvas')!)
  syncRegion()
})
onBeforeUnmount(() => resize?.disconnect())

// 旋转屏幕、缩放或选择状态变化时，避免选中座位滑出视野或被手机底栏挡住。
function revealSelection() {
  if (!props.selectedKey || !selectable.value) return
  const box = viewport.value
  const selected = box?.querySelector('.seat.chosen')
  if (!selected || !box) return
  const bounds = box.getBoundingClientRect()
  let seat = selected.getBoundingClientRect()
  if (seat.top < bounds.top || seat.bottom > bounds.bottom) {
    box.scrollTop += seat.top + seat.height / 2 - bounds.top - bounds.height / 2
    seat = selected.getBoundingClientRect()
  }
  if (seat.left < bounds.left || seat.right > bounds.right) {
    box.scrollLeft += seat.left + seat.width / 2 - bounds.left - bounds.width / 2
  }
  const bar = box.closest('.room-layout')?.querySelector('.selection.active')
  if (bar && getComputedStyle(bar).position === 'fixed') {
    const overlap = seat.bottom + 10 - bar.getBoundingClientRect().top
    if (overlap > 0) window.scrollBy({ top: overlap, behavior: 'instant' })
  }
}

watch(() => props.selectedKey, revealSelection, { flush: 'post' })

function choose(seat: SeatPoint) {
  if (selectable.value) emit('select', seat)
}

async function setZoom(value: number) {
  const box = viewport.value
  if (!box || value === zoom.value) return
  const x = (box.scrollLeft + box.clientWidth / 2) / box.scrollWidth
  const y = (box.scrollTop + box.clientHeight / 2) / box.scrollHeight
  zoom.value = value
  await nextTick()
  if (props.selectedKey) revealSelection()
  else {
    box.scrollLeft = box.scrollWidth * x - box.clientWidth / 2
    box.scrollTop = box.scrollHeight * y - box.clientHeight / 2
  }
  syncRegion()
}
</script>

<template>
  <div class="board">
    <div class="legend" aria-label="四态统计">
      <button v-for="state in DISPLAY_STATE_ORDER" :key="state" type="button"
        :style="{ '--tone': DISPLAY_STATE_META[state].color }" :aria-pressed="focus === state"
        :title="'突出显示' + DISPLAY_STATE_META[state].label"
        @click="focus = focus === state ? null : state">
        <svg viewBox="-10 -10 20 20" aria-hidden="true">
          <SeatIcon :icon="DISPLAY_STATE_META[state].icon"/>
        </svg>
        <span>{{ DISPLAY_STATE_META[state].label }}</span> <b>{{ summary.counts[state] }}</b>
      </button>
    </div>
    <div v-if="!replay && (summary.locked || summary.pending)" class="restrictions">
      <span v-if="summary.locked">
        <svg width="16" height="16" viewBox="0 0 16 16" aria-hidden="true">
          <rect x="2" y="6" width="12" height="9" rx="2" fill="currentColor" />
          <path d="M5 6V5a3 3 0 0 1 6 0v1" fill="none" stroke="currentColor" stroke-width="2"/>
        </svg>
        暂停推荐 {{ summary.locked }}
      </span>
      <span v-if="summary.pending">! 限制待核 {{ summary.pending }}</span>
      <small>已计入四态，不计入可推荐空座</small>
    </div>
    <div class="plot">
      <div class="toolbar">
        <button v-if="scrollable" class="overview" aria-label="移动座位图视野" title="点按小图快速定位" @click="pan">
          <svg width="100%" height="100%" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
            <rect v-for="seat in layout.items" :key="seat.seatKey" rx="1" width="3" height="4"
              :x="seat.cx * 100 / layout.width - 1.5" :y="seat.cy * 100 / layout.height - 2"
              :fill="seat.seatKey === selectedKey ? '#073d32' : '#95b1a6'"/>
            <rect v-bind="region" fill="#16ab7f25" stroke="#006d59" stroke-width="2" vector-effect="non-scaling-stroke" />
          </svg>
        </button>
        <span>讲　台</span>
        <div class="controls">
          <button type="button" aria-label="缩小" :disabled="zoom <= 1" @click="setZoom(zoom - 0.25)">
            <Glyph name="ZoomOut"/>
          </button>
          <button type="button" aria-label="重置缩放" @click="setZoom(1)">{{ zoom * 100 }}%</button>
          <button type="button" aria-label="放大" :disabled="zoom >= 2" @click="setZoom(zoom + 0.25)">
            <Glyph name="ZoomIn"/>
          </button>
        </div>
      </div>
      <div class="scroll" ref="viewport" @scroll.passive="syncRegion" tabindex="0" role="region" aria-label="可滚动座位图">
        <svg class="canvas" :width="layout.width * zoom" :height="layout.height * zoom"
          :viewBox="'0 0 ' + layout.width + ' ' + layout.height"
          :role="selectable ? 'group' : 'img'" :aria-label="replay ? '历史座位分布' : '座位分布'">
          <g v-for="mark in marks" :key="mark.seat.seatKey"
            :transform="'translate(' + mark.seat.cx + ' ' + mark.seat.cy + ')'"
            :class="['seat', mark.state, { pick: selectable, pending: mark.unknownRestriction,
              match: focus === mark.state, chosen: selectedKey === mark.seat.seatKey }]"
            :style="{ color: mark.color }"
            :role="selectable ? 'button' : undefined" :tabindex="selectable ? 0 : undefined"
            :aria-label="mark.accessibleLabel" :aria-pressed="selectable ? selectedKey === mark.seat.seatKey : undefined"
            @click="choose(mark.seat)" @keydown.enter.prevent="choose(mark.seat)" @keydown.space.prevent="choose(mark.seat)">
            <title>{{ mark.accessibleLabel }}</title>
            <rect :x="-TARGET_SIZE / 2" :y="-TARGET_SIZE / 2" :width="TARGET_SIZE" :height="TARGET_SIZE" fill="transparent"/>
            <rect class="ring" x="-20" y="-20" width="40" height="40" rx="10" />
            <rect x="-15" y="-15" width="30" height="30" rx="7" stroke="currentColor" stroke-width="1.5" fill="var(--fill)"/>
            <path d="M-10 11H10" stroke="currentColor" stroke-width="2.5" stroke-linecap="round"/>
            <SeatIcon :icon="mark.icon" transform="scale(1.12)"/>
            <g v-if="!replay && (mark.seat.restricted || mark.unknownRestriction)" transform="translate(13 -13)">
              <circle r="8.5" fill="#273c38" stroke="white" stroke-width="1.5"/>
              <text v-if="mark.unknownRestriction" text-anchor="middle" y="4" fill="white" font-size="12" font-weight="bold">!</text>
              <g v-else>
                <rect x="-4" y="-1" width="8" height="6" rx="1.5" fill="white"/>
                <path d="M-2.5 0v-2.5a2.5 2.5 0 0 1 5 0V0" fill="none" stroke="white" stroke-width="1.6"/>
              </g>
            </g>
          </g>
        </svg>
      </div>
    </div>
    <p class="hint">{{ scrollable ? '滑动或点按小图定位，' : '' }}点图例突出对应座位。</p>
  </div>
</template>

<style scoped>
.board {min-width: 0}
.legend {display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 6px; margin: 12px 0}
.legend button {display: flex; padding: 5px 8px; align-items: center; gap: 6px; background: #f5f8f7; border-radius: 9px; font-size: 13px; white-space: nowrap}
.legend button[aria-pressed="true"] {box-shadow: inset 0 0 0 2px var(--tone)}
.legend svg {color: var(--tone); border: 1.5px solid; border-radius: 5px; width: 21px; height: 21px; flex-shrink: 0}
.legend b {margin-left: auto; font-size: 16px}
.restrictions, .restrictions span {display: flex; align-items: center; gap: 5px}
.restrictions {flex-wrap: wrap; margin-bottom: 12px; font-size: 14px; gap: 5px 16px}
.restrictions small, .hint {color: var(--muted); font-size: 13px}
.plot {border: 1px solid var(--line); background: #f7faf9; border-radius: 13px; padding: 6px}
.toolbar {display: grid; grid-template-columns: 1fr auto 1fr; align-items: center; margin-bottom: 6px}
.overview {width: 86px; height: 48px; padding: 2px; border: 1px solid #adcabf; border-radius: 6px; background: white}
.toolbar > span {grid-column: 2; background: #e5ece9; color: #415e56; padding: 4px; border-radius: 3px 3px 10px 10px; text-align: center; font-size: 14px; width: 138px}
.controls {display: flex; justify-self: end; background: white; border-radius: 9px; border: 1px solid var(--line)}
.controls button {display: grid; place-items: center; border-radius: 8px; padding: 4px; background: transparent; color: var(--accent); font-size: 14px}
.controls button:hover:not(:disabled) {background: var(--pale)}
.scroll {overflow: auto; max-height: clamp(270px, 55vh, 590px); scroll-padding: 5px; scrollbar-color: #96b4a9 #eff4f1}
.canvas {display: block; margin: 0 auto; max-width: none; user-select: none}
.seat {--fill: #edf0f3; outline: none}
.FREE {--fill: #caf1de}
.OCCUPIED {--fill: #dce9fa}
.RESERVED_BY_ITEM {--fill: #ffedc7}
.pending.FREE {--fill: #edf0f3}
.ring {fill: none; stroke-width: 2.5}
.pick {cursor: pointer; -webkit-tap-highlight-color: transparent}
.match .ring, .pick:hover .ring {stroke: currentColor; stroke-dasharray: 4 2}
.pick.chosen .ring, .pick:focus-visible .ring {stroke: #083e34; stroke-dasharray: none; fill: #a8e9d2}
.pick:focus-visible .ring {stroke-width: 4px}
.hint {margin-top: 9px; text-align: center}
@media (max-width: 1060px) and (min-width: 901px), (max-width: 675px) {
  .legend {grid-template-columns: repeat(2, minmax(0, 1fr))}
  .toolbar {display: flex; justify-content: space-between; gap: 5px}
  .toolbar > span {width: min(100px, 35%); font-size: 13px}
  .overview {flex-shrink: 0; width: min(24%, 84px)}
}
@media (max-width: 385px) {
  .toolbar > span {font-size: 12px; padding-inline: 0}
  .overview {width: 52px}
  .controls button {padding: 0; font-size: 13px}
  .toolbar {gap: 3px}
}
@media (max-width: 600px) {
  .legend {grid-template-columns: repeat(4, minmax(0, 1fr)); margin: 8px 0; gap: 5px}
  .legend button {display: grid; grid-template-columns: auto auto; justify-content: center;
    gap: 1px 5px; padding: 6px 2px; font-size: 13px; line-height: 1.45}
  .legend svg {width: 18px; height: 18px; color: var(--tone)}
  .legend span {grid-column: 1 / -1; grid-row: 2}
  .legend b {grid-area: 1 / 2; font-size: 16px; line-height: 1.25}
  .plot {padding: 4px}
  .toolbar {margin-bottom: 3px}
}
@media (max-width: 360px) {
  .legend button {font-size: 12px; column-gap: 3px}
  .legend b {font-size: 15px}
}
</style>

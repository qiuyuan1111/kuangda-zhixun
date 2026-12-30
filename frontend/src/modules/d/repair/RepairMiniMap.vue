<script setup lang="ts">
import { computed } from 'vue'
import type { SeatPoint } from '@/modules/d/rules'

const props = defineProps<{
  seats: SeatPoint[]
  originalKey: string | null
}>()

const VIEW_WIDTH = 320
const VIEW_HEIGHT = 132
const PADDING = 14

const geometry = computed(() => {
  const seats = props.seats
  if (seats.length === 0) return { items: [], hasOriginal: false }
  const xs = seats.map(seat => seat.x)
  const ys = seats.map(seat => seat.y)
  const minX = Math.min(...xs)
  const maxX = Math.max(...xs)
  const minY = Math.min(...ys)
  const maxY = Math.max(...ys)
  const spanX = maxX - minX || 1
  const spanY = maxY - minY || 1
  const width = VIEW_WIDTH - PADDING * 2
  const height = VIEW_HEIGHT - PADDING * 2
  const items = seats.map(seat => ({
    key: seat.seatKey,
    state: seat.displayState,
    restricted: seat.restricted === true,
    original: props.originalKey !== null && seat.seatKey === props.originalKey,
    cx: Number((PADDING + ((seat.x - minX) / spanX) * width).toFixed(2)),
    cy: Number((PADDING + ((seat.y - minY) / spanY) * height).toFixed(2)),
  }))
  return { items, hasOriginal: items.some(item => item.original) }
})
</script>

<template>
  <div class="mini-map" data-testid="repair-mini-map">
    <div class="mini-canvas">
      <svg
        v-if="geometry.items.length"
        :viewBox="`0 0 ${VIEW_WIDTH} ${VIEW_HEIGHT}`"
        role="img"
        :aria-label="
          geometry.hasOriginal
            ? '原故障座位核对小地图：仅原座以橙色外框高亮，其余为座位状态缩略图，不显示座位编号'
            : '座位状态缩略图：当前页面未找到原故障座位'
        "
      >
        <g
          v-for="item in geometry.items"
          :key="item.key"
          :transform="`translate(${item.cx} ${item.cy})`"
          :class="['mini-seat', item.state, { original: item.original, locked: item.restricted }]"
        >
          <title v-if="item.original">原故障座（待核对）</title>
          <rect
            v-if="item.original"
            class="mini-original-ring"
            x="-9"
            y="-9"
            width="18"
            height="18"
            rx="6"
          />
          <rect class="mini-dot" x="-4" y="-4" width="8" height="8" rx="2.2" />
        </g>
      </svg>
      <p v-else class="muted mini-empty">暂无座位缩略图</p>
    </div>
    <div class="mini-meta">
      <span v-if="geometry.hasOriginal" class="mini-legend"
        ><i aria-hidden="true" />原故障座（待核对）</span
      >
      <span v-else class="mini-missing">当前页面未找到原座，请关闭后重新点选确认。</span>
      <small class="muted">状态缩略图 · 不显示编号</small>
    </div>
  </div>
</template>

<style scoped>
.mini-map {
  display: grid;
  gap: 5px;
  min-width: 0;
}
.mini-canvas {
  border: 1px solid #e0ebe7;
  border-radius: 11px;
  background: linear-gradient(170deg, #f8fbfa 0%, #f1f7f5 100%);
  padding: 2px 4px;
  overflow: hidden;
}
.mini-canvas svg {
  display: block;
  width: 100%;
  height: auto;
  max-height: 132px;
}
.mini-seat {
  --dot: #dce9fa;
}
.mini-seat.FREE {
  --dot: #8ed8bd;
}
.mini-seat.RESERVED_BY_ITEM {
  --dot: #f4c675;
}
.mini-seat.UNCONFIRMED {
  --dot: #cbd6db;
}
.mini-dot {
  fill: var(--dot);
  stroke: #3c5d55;
  stroke-width: 0.8;
}
.mini-seat.locked .mini-dot {
  stroke: #263e39;
  stroke-dasharray: 1.6 1.2;
  stroke-width: 1.2;
}
.mini-original-ring {
  fill: #fff8ec;
  stroke: #b45309;
  stroke-width: 2.5;
}
.mini-seat.original .mini-dot {
  stroke: #7c3c06;
  stroke-width: 1;
}
.mini-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 2px 8px;
  min-height: 18px;
}
.mini-legend {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  font-weight: 650;
  color: #87470a;
}
.mini-legend i {
  width: 11px;
  height: 11px;
  border-radius: 4px;
  border: 2.5px solid #b45309;
  background: #fff8ec;
  display: inline-block;
}
.mini-missing {
  font-size: 11.5px;
  color: #9b3b28;
  font-weight: 600;
}
.mini-empty {
  padding: 38px 0;
  text-align: center;
  font-size: 12px;
}
.mini-meta small {
  font-size: 10.5px;
}
</style>

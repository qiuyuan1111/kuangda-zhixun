<script setup lang="ts">
import { computed } from 'vue'
import { displayStateLabel, displayStateMeta, layoutSeats, type SeatPoint } from '../rules'

const props = withDefaults(
  defineProps<{
    seats: SeatPoint[]
    selectedKey?: string | null
    interactive?: boolean
  }>(),
  { selectedKey: null, interactive: false },
)

const emit = defineEmits<{ select: [seat: SeatPoint] }>()

const layout = computed(() => layoutSeats(props.seats))

function choose(seat: SeatPoint) {
  if (props.interactive) emit('select', seat)
}
</script>

<template>
  <div class="seat-svg-wrap">
    <svg
      :viewBox="`0 0 ${layout.width} ${layout.height}`"
      class="seat-svg"
      role="img"
      :aria-label="interactive ? '可点选的四态座位分布图' : '只读四态座位分布图'"
    >
      <rect
        x="0"
        y="0"
        :width="layout.width"
        :height="layout.height"
        rx="10"
        fill="#f8fafc"
        stroke="#d7dee8"
      />
      <g
        v-for="seat in layout.items"
        :key="seat.seatKey"
        class="seat-node"
        :class="{ selectable: interactive, selected: seat.seatKey === selectedKey }"
        :tabindex="interactive ? 0 : undefined"
        :role="interactive ? 'button' : undefined"
        :aria-label="`${displayStateLabel(seat.displayState)}${seat.restricted === true ? '，暂停推荐' : ''}`"
        :aria-pressed="interactive ? seat.seatKey === selectedKey : undefined"
        @click="choose(seat)"
        @keydown.enter.prevent="choose(seat)"
        @keydown.space.prevent="choose(seat)"
      >
        <title>
          {{ displayStateLabel(seat.displayState) }}
          {{ seat.restricted === true ? '（安全提示：暂停推荐）' : '' }}
        </title>
        <rect
          v-if="seat.seatKey === selectedKey"
          :x="seat.cx - 29"
          :y="seat.cy - 21"
          width="58"
          height="42"
          rx="10"
          fill="none"
          stroke="#245b91"
          stroke-width="3"
          stroke-dasharray="5 3"
        />
        <rect
          :x="seat.cx - 26"
          :y="seat.cy - 18"
          width="52"
          height="36"
          rx="7"
          :fill="displayStateMeta(seat.displayState).color"
          fill-opacity="0.16"
          :stroke="displayStateMeta(seat.displayState).color"
          stroke-width="2"
        />
        <text
          :x="seat.cx"
          :y="seat.cy + 6"
          text-anchor="middle"
          font-size="16"
          font-weight="700"
          :fill="displayStateMeta(seat.displayState).color"
        >
          {{ displayStateMeta(seat.displayState).icon }}
        </text>
        <text
          v-if="seat.restricted === true"
          :x="seat.cx + 22"
          :y="seat.cy - 12"
          text-anchor="middle"
          font-size="11"
          font-weight="700"
          fill="#b42318"
        >
          !
        </text>
      </g>
    </svg>
  </div>
</template>

<style scoped>
.seat-svg-wrap {
  width: 100%;
  overflow-x: auto;
}
.seat-svg {
  display: block;
  width: 100%;
  min-width: 300px;
  max-height: 420px;
  height: auto;
}
.seat-node.selectable {
  cursor: pointer;
}
.seat-node.selectable:focus {
  outline: none;
}
.seat-node.selectable:hover rect {
  filter: brightness(0.96);
}
.seat-node.selectable:focus-visible rect {
  stroke-width: 3;
}
</style>

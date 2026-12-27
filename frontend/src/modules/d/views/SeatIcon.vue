<script setup lang="ts">
import type { DisplayStateMeta } from '../rules'

defineProps<{ icon: DisplayStateMeta['icon'] }>()
</script>

<template>
  <!-- 沿用 studio/SeatBoard 的四个图形，座位、图例和回放共用。 -->
  <g class="seat-icon" :data-icon="icon" fill="currentColor" aria-hidden="true">
    <path v-if="icon === 'check'" d="M-4-1l3 3 6-6" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
    <g v-else-if="icon === 'person'">
      <circle cy="-4.5" r="3.2"/>
      <path d="M-6 5q0-6 6-6t6 6z"/>
    </g>
    <path v-else-if="icon === 'bag'" d="M-6-3H6L7 5H-7ZM-3-3v-2a3 3 0 0 1 6 0v2"
      fill="none" stroke="currentColor" stroke-width="2"/>
    <text v-else text-anchor="middle" y="4" font-size="14" font-weight="bold">?</text>
  </g>
</template>

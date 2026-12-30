<script setup lang="ts">
import type { GuideView } from '../agent/v3/types'

defineProps<{ explanation: GuideView['explanation'] }>()
</script>

<template>
  <p class="result-summary">{{ explanation.summary }}</p>
  <ul v-if="explanation.reasons.length" class="reasons">
    <li v-for="reason in explanation.reasons" :key="reason">{{ reason }}</li>
  </ul>
  <p v-if="explanation.memoryNote" class="memory-note">{{ explanation.memoryNote }}</p>
</template>

<style scoped>
.result-summary, .reasons, .memory-note { margin: 5px 0; font-size: 14px; line-height: 1.6; color: #455e57; }
.reasons { padding-left: 1.35em; }
.reasons li + li { margin-top: 4px; }
.memory-note { color: #006d59; }
</style>

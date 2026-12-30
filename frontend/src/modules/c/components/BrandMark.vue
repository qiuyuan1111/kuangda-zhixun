<script setup lang="ts">
withDefaults(defineProps<{ size?: number }>(), { size: 32 })
</script>

<template>
  <svg :width="size" :height="size" viewBox="0 0 40 40" fill="none" aria-hidden="true" class="brand-mark">
    <rect width="40" height="40" rx="12" fill="#006B59" />
    <path d="M8 14l12-6 12 6-12 6z" fill="#F4CA7D" />
    <path
      d="M11 19v6l9 4 9-4v-6M14 28v3m12-3v3"
      stroke="white"
      stroke-width="2.8"
      stroke-linejoin="round"
      stroke-linecap="round"
    />
  </svg>
</template>

<style scoped>
.brand-mark { display: block; flex: none; }
</style>
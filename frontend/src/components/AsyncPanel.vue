<script setup lang="ts">
defineProps<{
  loading?: boolean
  error?: string
  empty?: boolean
  emptyText?: string
}>()

defineEmits<{ retry: [] }>()
</script>

<template>
  <div class="async-panel" aria-live="polite">
    <div v-if="loading" class="async-loading">
      <el-skeleton :rows="4" animated />
    </div>
    <el-alert v-else-if="error" type="error" :closable="false" show-icon class="async-error">
      <template #title>加载失败</template>
      <div class="error-text">{{ error }}</div>
      <el-button size="small" type="primary" plain @click="$emit('retry')">重试</el-button>
    </el-alert>
    <el-empty v-else-if="empty" :description="emptyText || '暂无数据'" />
    <slot v-else />
  </div>
</template>

<style scoped>
.async-error :deep(.el-alert__content) {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: flex-start;
}
</style>

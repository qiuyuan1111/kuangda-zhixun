<script setup lang="ts">
import { RouterLink } from 'vue-router'
</script>

<template>
  <div class="page-card">
    <h1 class="page-title">页面不存在</h1>
    <p class="page-subtitle">请检查地址，或返回首页继续使用。</p>
    <RouterLink to="/"><el-button type="primary">返回首页</el-button></RouterLink>
  </div>
</template>

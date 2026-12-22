<script setup lang="ts">
import { RouterLink } from 'vue-router'
</script>

<template>
  <div class="page-card">
    <h1 class="page-title">403 无权限</h1>
    <p class="page-subtitle">当前身份无权访问该页面，请切换身份或返回授权首页。</p>
    <RouterLink to="/"><el-button type="primary">返回首页</el-button></RouterLink>
  </div>
</template>

<script setup lang="ts">
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { useSessionStore } from '@/stores/session'
const route=useRoute()
const router=useRouter()
const session=useSessionStore()
const localDemo=typeof document!=='undefined' && !!document.getElementById('classroom')
function openCollection(){
  if(!localDemo)return
  session.setRole('RESOURCE_ADMIN')
  void router.replace('/admin/resource/collection')
}
</script>

<template>
  <div class="page-card">
    <h1 class="page-title">403 无权限</h1>
    <p class="page-subtitle">当前身份无权访问该页面，请切换身份或返回授权首页。</p>
    <el-button v-if="localDemo && ['/admin/resource/rooms','/admin/resource/collection'].includes(String(route.query.from))" style="margin-right:12px" @click="openCollection">切换到资源管理员，查看教务采集</el-button>
    <RouterLink to="/"><el-button type="primary">返回首页</el-button></RouterLink>
  </div>
</template>

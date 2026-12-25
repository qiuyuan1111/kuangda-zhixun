<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import Glyph from '@/studio/Glyph.vue'
import {shortTime} from '@/studio/context'
import { listMyFeedbacks, type MyFeedbackItem } from '../api'
import { problemTypeLabel, ticketStatusLabel } from '../rules'

const items = ref<MyFeedbackItem[]>([])
const page = ref(1)
const pageSize = ref(10)
const total = ref(0)
const statusFilter = ref('')
const loading = ref(false)
const errorMessage = ref('')

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '加载失败'
}

function statusTagType(status: string): 'info' | 'warning' | 'success' | 'danger' {
  if (status === 'CLOSED') return 'info'
  if (status === 'REPAIRED') return 'success'
  if (status === 'PENDING') return 'warning'
  return 'danger'
}

async function load() {
  loading.value = true
  errorMessage.value = ''
  try {
    const result = await listMyFeedbacks({
      page: page.value,
      pageSize: pageSize.value,
      status: statusFilter.value || undefined,
    })
    items.value = result.data.items
    total.value = result.data.total
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

function onPageChange(next: number) {
  page.value = next
  load()
}

watch(statusFilter, () => {
  page.value = 1
  load()
})

onMounted(load)
</script>
<template>
  <div class="split topline">
    <div><h1>我的反馈</h1><p class="muted">查看已提交的问题与最新处理进度。</p></div>
    <div class="row">
      <select v-model="statusFilter" aria-label="工单状态">
        <option value="">全部状态</option>
        <option v-for="s in ['PENDING','PROCESSING','MANUAL_REVIEW','REPAIRED','CLOSED']" :key="s" :value="s">{{ticketStatusLabel(s)}}</option>
      </select>
      <button class="btn" @click="load" :disabled="loading"><Glyph name="Refresh" :size="16"/>刷新</button>
    </div>
  </div>
  <div v-if="errorMessage" class="alert">{{errorMessage}}</div>
  <div v-else-if="!items.length" class="panel blank empty">
    <Glyph name="ChatDotSquare" :size="42"/>
    <h2>{{loading?'读取中…':statusFilter?'该状态下暂无反馈':'还没有提交过反馈'}}</h2>
    <p>遇到座位问题时，可在教室座位图上选择位置并提交反馈。</p>
    <RouterLink class="btn primary" to="/search">查找教室</RouterLink>
  </div>
  <div v-else class="stack">
    <article class="panel padded" v-for="item in items" :key="item.ticketNo">
      <div class="split"><h3>{{problemTypeLabel(item.type)}}</h3><el-tag :type="statusTagType(item.status)">{{ticketStatusLabel(item.status)}}</el-tag></div>
      <p>{{item.description}}</p>
      <footer class="split muted small"><span>工单 {{item.ticketNo}}</span><span>更新于 {{shortTime(item.updatedAt)}}</span></footer>
    </article>
    <el-pagination v-if="total>pageSize" :page-size="pageSize" :total="total" :current-page="page" layout="prev,pager,next" @current-change="onPageChange"/>
  </div>
</template>
<style scoped>.topline p{margin-top:5px}.empty{padding:80px 20px}.empty .el-icon{color:var(--teal)}.empty h2{color:var(--ink)}article p{overflow-wrap:anywhere;margin:18px 0}footer{border-top:1px solid var(--line);padding-top:13px}</style>

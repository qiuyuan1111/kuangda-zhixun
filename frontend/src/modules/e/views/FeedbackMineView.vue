<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import AsyncPanel from '@/components/AsyncPanel.vue'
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
  <div class="page-card">
    <h1 class="page-title">我的反馈</h1>
    <p class="page-subtitle">查看本人提交的反馈工单和当前处理状态。</p>

    <div class="toolbar">
      <el-select v-model="statusFilter" placeholder="全部状态" clearable size="small" style="width: 150px">
        <el-option label="待受理" value="PENDING" />
        <el-option label="处理中" value="PROCESSING" />
        <el-option label="已修复" value="REPAIRED" />
        <el-option label="已关闭" value="CLOSED" />
      </el-select>
      <el-button size="small" @click="load">刷新</el-button>
    </div>

    <AsyncPanel
      :loading="loading"
      :error="errorMessage"
      :empty="!loading && !errorMessage && items.length === 0"
      empty-text="暂无反馈记录"
      @retry="load"
    >
      <el-table :data="items" stripe style="width: 100%">
        <el-table-column prop="ticketNo" label="工单号" min-width="180" />
        <el-table-column label="问题类型" width="150">
          <template #default="{ row }">{{ problemTypeLabel(row.type) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.status)" size="small">{{ ticketStatusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="问题描述" min-width="220" show-overflow-tooltip />
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ row.createdAt }}</template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination
          layout="total, prev, pager, next"
          :total="total"
          :page-size="pageSize"
          :current-page="page"
          @current-change="onPageChange"
        />
      </div>
    </AsyncPanel>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
.pager {
  margin-top: 12px;
  display: flex;
  justify-content: flex-end;
}
</style>

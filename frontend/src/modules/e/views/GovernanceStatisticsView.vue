<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import { getStatistics, type StatisticsView } from '../api'

const filters = reactive({
  groupBy: 'type' as 'roomId' | 'type' | 'status',
  roomId: '',
  from: '',
  to: '',
})
const result = ref<StatisticsView | null>(null)
const loading = ref(false)
const errorMessage = ref('')

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

async function load() {
  loading.value = true
  errorMessage.value = ''
  try {
    const response = await getStatistics({
      groupBy: filters.groupBy,
      roomId: filters.roomId.trim() || undefined,
      from: filters.from.trim() || undefined,
      to: filters.to.trim() || undefined,
    })
    result.value = response.data
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="statistics">
    <div class="split topline">
      <div>
        <h1>分类统计</h1>
        <p class="muted">按教室、问题类型或工单状态统计反馈工单数量。</p>
      </div>
      <button class="btn" :disabled="loading" @click="load">刷新统计</button>
    </div>
    <div class="filters panel">
      <el-select v-model="filters.groupBy" style="width: 160px" aria-label="分组维度">
        <el-option label="按教室统计" value="roomId" />
        <el-option label="按问题类型统计" value="type" />
        <el-option label="按工单状态统计" value="status" />
      </el-select>
      <el-input v-model="filters.roomId" placeholder="教室（可选，如 B2-B204）" clearable style="width: 190px" />
      <el-input v-model="filters.from" placeholder="起始时间 ISO（可选）" clearable style="width: 210px" />
      <el-input v-model="filters.to" placeholder="结束时间 ISO（可选）" clearable style="width: 210px" />
      <el-button type="primary" :loading="loading" @click="load">查询</el-button>
    </div>
    <p v-if="errorMessage" role="alert" class="alert">{{ errorMessage }}</p>
    <div v-if="result" class="panel padded">
      <p class="muted">统计时刻：{{ result.snapshotAt }}，共 {{ result.items.length }} 个分组</p>
      <table aria-label="分类统计结果">
        <thead><tr><th>分组</th><th>工单数量</th></tr></thead>
        <tbody>
          <tr v-for="item in result.items" :key="item.key"><td>{{ item.key || '（空）' }}</td><td>{{ item.count }}</td></tr>
          <tr v-if="!result.items.length"><td colspan="2" class="empty">暂无统计数据</td></tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.statistics{display:grid;gap:18px}.filters{display:flex;flex-wrap:wrap;gap:10px;align-items:center}
table{width:100%;border-collapse:collapse;margin-top:10px}th,td{padding:10px;border-bottom:1px solid var(--line);text-align:left;font-size:13px}
.empty{text-align:center;color:var(--muted);padding:20px}.alert{color:#b42318}
</style>

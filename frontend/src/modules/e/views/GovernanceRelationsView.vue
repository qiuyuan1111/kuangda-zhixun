<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import { decideRelation, listRelations, type RelationItem } from '../api'

const ticketNo = ref('')
const items = ref<RelationItem[]>([])
const reasons = reactive<Record<string, string>>({})
const loading = ref(false)
const loadingId = ref('')
const errorMessage = ref('')
const message = ref('')

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

async function query() {
  if (!ticketNo.value.trim() || loading.value) return
  loading.value = true
  errorMessage.value = ''
  message.value = ''
  try {
    const result = await listRelations(ticketNo.value.trim())
    items.value = result.data.items
  } catch (error) {
    items.value = []
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function decide(item: RelationItem, action: 'CONFIRM' | 'REJECT') {
  if (loadingId.value) return
  const reason = (reasons[item.relationId] ?? '').trim() || (action === 'CONFIRM' ? '确认同座位重复反馈' : '拒绝关联')
  loadingId.value = item.relationId
  errorMessage.value = ''
  message.value = ''
  try {
    const result = await decideRelation(item.relationId, { action, reason })
    message.value = `关联 ${result.data.relationId} 已${result.data.status === 'CONFIRMED' ? '确认' : '拒绝'}`
    await query()
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loadingId.value = ''
  }
}
</script>

<template>
  <div class="relations">
    <div class="split topline">
      <div>
        <h1>关联处置</h1>
        <p class="muted">查询工单的同座位重复反馈关联，并确认或拒绝待处置关联。</p>
      </div>
    </div>
    <div class="filters panel">
      <el-input v-model="ticketNo" placeholder="工单号（如 FB-20261227-...）" clearable style="width: 280px" @keyup.enter="query" />
      <el-button type="primary" :loading="loading" @click="query">查询关联</el-button>
    </div>
    <p v-if="errorMessage" role="alert" class="alert">{{ errorMessage }}</p>
    <p v-if="message" class="muted">{{ message }}</p>
    <div class="panel table-wrap">
      <table aria-label="工单关联列表">
        <thead><tr><th>关联编号</th><th>关联工单号</th><th>状态</th><th>处置原因</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="item in items" :key="item.relationId">
            <td>{{ item.relationId }}</td>
            <td>{{ item.relatedTicketNo }}</td>
            <td><el-tag :type="item.status === 'CONFIRMED' ? 'success' : item.status === 'REJECTED' ? 'info' : 'warning'">{{ item.status }}</el-tag></td>
            <td><el-input v-model="reasons[item.relationId]" placeholder="处置原因（可选）" size="small" /></td>
            <td class="actions">
              <template v-if="item.status === 'PENDING'">
                <el-button type="primary" size="small" :loading="loadingId === item.relationId" @click="decide(item, 'CONFIRM')">确认</el-button>
                <el-button size="small" :loading="loadingId === item.relationId" @click="decide(item, 'REJECT')">拒绝</el-button>
              </template>
              <span v-else class="muted">已处置</span>
            </td>
          </tr>
          <tr v-if="!items.length"><td colspan="5" class="empty">{{ loading ? '加载中…' : '输入工单号查询关联' }}</td></tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.relations{display:grid;gap:18px}.filters{display:flex;flex-wrap:wrap;gap:10px;align-items:center}
table{width:100%;border-collapse:collapse}th,td{padding:10px;border-bottom:1px solid var(--line);text-align:left;font-size:13px}
.table-wrap{overflow-x:auto}.actions{display:flex;gap:6px}.empty{text-align:center;color:var(--muted);padding:24px}.alert{color:#b42318}
</style>

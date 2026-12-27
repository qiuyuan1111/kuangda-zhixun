<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import { getHealthEvent, listHealthEvents, type HealthEventDetail, type HealthEventSummary } from '../api'

const filters = reactive({ page: 1, pageSize: 10, roomId: '', status: '' })
const events = ref<HealthEventSummary[]>([])
const total = ref(0)
const loading = ref(false)
const errorMessage = ref('')
const detailVisible = ref(false)
const detailLoading = ref(false)
const detail = ref<HealthEventDetail | null>(null)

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
    const result = await listHealthEvents({
      page: filters.page,
      pageSize: filters.pageSize,
      roomId: filters.roomId.trim() || undefined,
      status: filters.status || undefined,
    })
    events.value = result.data.items
    total.value = result.data.total
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function openDetail(event: HealthEventSummary) {
  detail.value = null
  detailVisible.value = true
  detailLoading.value = true
  try {
    const result = await getHealthEvent(event.eventId)
    detail.value = result.data
  } catch (error) {
    errorMessage.value = errorText(error)
    detailVisible.value = false
  } finally {
    detailLoading.value = false
  }
}

function search() {
  filters.page = 1
  void load()
}

function onPageChange(next: number) {
  filters.page = next
  void load()
}

onMounted(load)
</script>

<template>
  <div class="events">
    <div class="split topline">
      <div>
        <h1>健康事件</h1>
        <p class="muted">查看 A/B 健康诊断事件与处理日志轨迹。</p>
      </div>
      <button class="btn" :disabled="loading" @click="load">刷新事件</button>
    </div>
    <div class="filters panel">
      <el-select v-model="filters.status" placeholder="全部状态" clearable style="width: 140px">
        <el-option label="进行中 OPEN" value="OPEN" />
        <el-option label="已恢复 RECOVERED" value="RECOVERED" />
      </el-select>
      <el-input v-model="filters.roomId" placeholder="教室（如 B2-B204）" clearable style="width: 180px" />
      <el-button type="primary" @click="search">查询</el-button>
      <el-button @click="filters.status='';filters.roomId='';search()">重置</el-button>
    </div>
    <p v-if="errorMessage" role="alert" class="alert">{{ errorMessage }}</p>
    <div class="panel table-wrap">
      <table aria-label="健康事件列表">
        <thead><tr><th>事件编号</th><th>来源</th><th>类型</th><th>状态</th><th>发生时间</th><th>检测时间</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="event in events" :key="event.eventId">
            <td>{{ event.eventId }}</td><td>{{ event.sourceModule }}</td><td>{{ event.healthType }}</td>
            <td><el-tag :type="event.status === 'OPEN' ? 'warning' : 'success'">{{ event.status }}</el-tag></td>
            <td>{{ event.occurredAt }}</td><td>{{ event.detectedAt }}</td>
            <td><button class="btn compact" @click="openDetail(event)">查看详情</button></td>
          </tr>
          <tr v-if="!events.length"><td colspan="7" class="empty">{{ loading ? '加载中…' : '暂无健康事件' }}</td></tr>
        </tbody>
      </table>
      <div class="pager">
        <el-button size="small" :disabled="filters.page <= 1 || loading" @click="onPageChange(filters.page - 1)">上一页</el-button>
        <span class="muted">第 {{ filters.page }} 页 / 共 {{ total }} 条</span>
        <el-button size="small" :disabled="filters.page * filters.pageSize >= total || loading" @click="onPageChange(filters.page + 1)">下一页</el-button>
      </div>
    </div>
    <el-dialog v-model="detailVisible" title="健康事件详情" width="min(760px, 94vw)">
      <div v-if="detailLoading" class="muted">加载中…</div>
      <div v-else-if="detail" class="stack">
        <p><b>事件：</b>{{ detail.eventId }}｜<b>类型：</b>{{ detail.healthType }}｜<b>状态：</b>{{ detail.status }}</p>
        <div v-if="!detail.logs.length" class="muted">暂无日志记录</div>
        <div v-for="(log, index) in detail.logs" :key="index" class="log-item panel padded">
          <b>{{ log.action }}</b><span class="muted"> {{ log.occurredAt }}</span>
          <pre v-if="log.evidence">{{ JSON.stringify(log.evidence, null, 2) }}</pre>
        </div>
      </div>
    </el-dialog>
  </div>
</template>

<style scoped>
.events{display:grid;gap:18px}.filters{display:flex;flex-wrap:wrap;gap:10px;align-items:center}
table{width:100%;border-collapse:collapse}th,td{padding:10px;border-bottom:1px solid var(--line);text-align:left;font-size:13px}
.table-wrap{overflow-x:auto}.pager{display:flex;gap:12px;align-items:center;justify-content:flex-end;padding-top:12px}
.empty{text-align:center;color:var(--muted);padding:24px}.alert{color:#b42318}
.log-item{margin-top:8px}pre{margin:8px 0 0;white-space:pre-wrap;word-break:break-all;font-size:12px}
</style>

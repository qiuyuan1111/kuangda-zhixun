<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import AsyncPanel from '@/components/AsyncPanel.vue'
import {
  acceptTicket,
  closeTicket,
  getTicket,
  listTickets,
  PROBLEM_TYPE_OPTIONS,
  repairTicket,
  verifyTicket,
  type AdminTicketSummary,
  type TicketDetail,
} from '../api'
import { problemTypeLabel, ticketNextStep, ticketStatusLabel } from '../rules'

const filters = reactive({ status: '', type: '', roomId: '' })
const tickets = ref<AdminTicketSummary[]>([])
const page = ref(1)
const pageSize = ref(10)
const total = ref(0)
const loading = ref(false)
const errorMessage = ref('')

const detailVisible = ref(false)
const detailLoading = ref(false)
const selectedTicketNo = ref('')
const detail = ref<TicketDetail | null>(null)
const actionLoading = ref(false)
const actionMessage = ref('')
const actionError = ref('')
const conditionByTicket = ref<Record<string, string>>({})

const verifyForm = reactive({ affectsUse: true, conclusion: '', evidence: '' })
const repairForm = reactive({ conditionId: '', conclusion: '', evidence: '' })
const closeForm = reactive({ conclusion: '', closeReason: '' })

const verified = computed(() => detail.value?.audit?.some((item) => item.action === 'VERIFY') ?? false)
const nextStep = computed(() =>
  detail.value ? ticketNextStep(detail.value.ticket.status, verified.value) : 'readonly',
)

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

function statusTagType(status: string): 'info' | 'warning' | 'success' | 'danger' {
  if (status === 'CLOSED') return 'info'
  if (status === 'REPAIRED') return 'success'
  if (status === 'PENDING') return 'warning'
  return 'danger'
}

async function loadTickets() {
  loading.value = true
  errorMessage.value = ''
  try {
    const result = await listTickets({
      page: page.value,
      pageSize: pageSize.value,
      status: filters.status || undefined,
      type: filters.type || undefined,
      roomId: filters.roomId.trim() || undefined,
    })
    tickets.value = result.data.items
    total.value = result.data.total
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function loadDetail(ticketNo: string) {
  detailLoading.value = true
  try {
    const result = await getTicket(ticketNo)
    detail.value = result.data
    repairForm.conditionId = conditionByTicket.value[ticketNo] ?? repairForm.conditionId
  } catch (error) {
    actionError.value = errorText(error)
  } finally {
    detailLoading.value = false
  }
}

function resetForms() {
  verifyForm.affectsUse = true
  verifyForm.conclusion = ''
  verifyForm.evidence = ''
  repairForm.conditionId = conditionByTicket.value[selectedTicketNo.value] ?? ''
  repairForm.conclusion = ''
  repairForm.evidence = ''
  closeForm.conclusion = ''
  closeForm.closeReason = ''
}

async function openTicket(row: AdminTicketSummary) {
  selectedTicketNo.value = row.ticketNo
  detail.value = null
  actionMessage.value = ''
  actionError.value = ''
  detailVisible.value = true
  resetForms()
  await loadDetail(row.ticketNo)
}

async function refreshAction(ticketNo: string) {
  await Promise.all([loadTickets(), loadDetail(ticketNo)])
}

function handleActionError(error: unknown) {
  if (error instanceof ApiError && error.code === 40901) {
    actionError.value = `${errorText(error)}；已重新加载最新工单，请确认后重试`
    void refreshAction(selectedTicketNo.value)
    return
  }
  actionError.value = errorText(error)
}

async function doAccept() {
  if (!detail.value || actionLoading.value) return
  actionLoading.value = true
  actionError.value = ''
  actionMessage.value = ''
  try {
    await acceptTicket(detail.value.ticket.ticketNo, detail.value.ticket.version)
    actionMessage.value = '工单已受理'
    await refreshAction(detail.value.ticket.ticketNo)
  } catch (error) {
    handleActionError(error)
  } finally {
    actionLoading.value = false
  }
}

async function doVerify() {
  if (!detail.value || actionLoading.value) return
  if (!verifyForm.conclusion.trim() || !verifyForm.evidence.trim()) {
    actionError.value = '请填写核实结论和证据描述'
    return
  }
  actionLoading.value = true
  actionError.value = ''
  actionMessage.value = ''
  try {
    const result = await verifyTicket(detail.value.ticket.ticketNo, {
      version: detail.value.ticket.version,
      affectsUse: verifyForm.affectsUse,
      conclusion: verifyForm.conclusion.trim(),
      evidence: verifyForm.evidence.trim(),
    })
    if (result.data.conditionId) {
      conditionByTicket.value[detail.value.ticket.ticketNo] = result.data.conditionId
      repairForm.conditionId = result.data.conditionId
    }
    actionMessage.value = result.data.conditionId
      ? `核实完成，已生成限制单 ${result.data.conditionId}`
      : '核实完成（未影响使用，未生成推荐限制）'
    await refreshAction(detail.value.ticket.ticketNo)
  } catch (error) {
    handleActionError(error)
  } finally {
    actionLoading.value = false
  }
}

async function doRepair() {
  if (!detail.value || actionLoading.value) return
  if (!repairForm.conditionId.trim() || !repairForm.conclusion.trim() || !repairForm.evidence.trim()) {
    actionError.value = '请填写限制单号、修复结论和修复证据'
    return
  }
  actionLoading.value = true
  actionError.value = ''
  actionMessage.value = ''
  try {
    await repairTicket(detail.value.ticket.ticketNo, {
      version: detail.value.ticket.version,
      conditionId: repairForm.conditionId.trim(),
      conclusion: repairForm.conclusion.trim(),
      evidence: repairForm.evidence.trim(),
    })
    actionMessage.value = '修复已确认'
    await refreshAction(detail.value.ticket.ticketNo)
  } catch (error) {
    handleActionError(error)
  } finally {
    actionLoading.value = false
  }
}

async function doClose() {
  if (!detail.value || actionLoading.value) return
  if (!closeForm.conclusion.trim() || !closeForm.closeReason.trim()) {
    actionError.value = '请填写关闭结论和关闭原因'
    return
  }
  actionLoading.value = true
  actionError.value = ''
  actionMessage.value = ''
  try {
    await closeTicket(detail.value.ticket.ticketNo, {
      version: detail.value.ticket.version,
      conclusion: closeForm.conclusion.trim(),
      closeReason: closeForm.closeReason.trim(),
    })
    actionMessage.value = '工单已关闭'
    await refreshAction(detail.value.ticket.ticketNo)
  } catch (error) {
    handleActionError(error)
  } finally {
    actionLoading.value = false
  }
}

function search() {
  page.value = 1
  loadTickets()
}

function resetFilters() {
  filters.status = ''
  filters.type = ''
  filters.roomId = ''
  page.value = 1
  loadTickets()
}

function onPageChange(next: number) {
  page.value = next
  loadTickets()
}

onMounted(loadTickets)
</script>

<template>
  <div class="page-card">
    <h1 class="page-title">治理工单</h1>
    <p class="page-subtitle">查看学生反馈工单，完成受理、核实、修复确认和关闭。</p>

    <div class="filters">
      <el-select v-model="filters.status" placeholder="全部状态" clearable size="small" style="width: 140px">
        <el-option label="待受理" value="PENDING" />
        <el-option label="处理中" value="PROCESSING" />
        <el-option label="人工复核" value="MANUAL_REVIEW" />
        <el-option label="已修复" value="REPAIRED" />
        <el-option label="已关闭" value="CLOSED" />
      </el-select>
      <el-select v-model="filters.type" placeholder="全部类型" clearable size="small" style="width: 170px">
        <el-option
          v-for="item in PROBLEM_TYPE_OPTIONS"
          :key="item.value"
          :label="item.label"
          :value="item.value"
        />
      </el-select>
      <el-input v-model="filters.roomId" placeholder="教室（如 B2-B204）" clearable size="small" style="width: 180px" />
      <el-button type="primary" size="small" @click="search">查询</el-button>
      <el-button size="small" @click="resetFilters">重置</el-button>
    </div>

    <AsyncPanel
      :loading="loading"
      :error="errorMessage"
      :empty="!loading && !errorMessage && tickets.length === 0"
      empty-text="当前筛选条件下没有工单"
      @retry="loadTickets"
    >
      <el-table :data="tickets" stripe style="width: 100%">
        <el-table-column prop="ticketNo" label="工单号" min-width="180" />
        <el-table-column label="类型" width="140">
          <template #default="{ row }">{{ problemTypeLabel(row.type) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.status)" size="small">{{ ticketStatusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="roomId" label="教室" width="110" />
        <el-table-column prop="description" label="问题描述" min-width="200" show-overflow-tooltip />
        <el-table-column prop="createdAt" label="创建时间" width="180" />
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link @click="openTicket(row)">查看/处理</el-button>
          </template>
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

    <el-dialog v-model="detailVisible" title="工单详情与流转" width="min(760px, 94vw)" destroy-on-close>
      <div v-if="detailLoading && !detail">
        <el-skeleton :rows="6" animated />
      </div>
      <div v-else-if="detail">
        <el-alert v-if="actionMessage" type="success" :title="actionMessage" :closable="false" show-icon class="dialog-alert" />
        <el-alert v-if="actionError" type="error" :title="actionError" :closable="false" show-icon class="dialog-alert" />

        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="工单号">{{ detail.ticket.ticketNo }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="statusTagType(detail.ticket.status)" size="small">
              {{ ticketStatusLabel(detail.ticket.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="类型">{{ problemTypeLabel(detail.ticket.type) }}</el-descriptions-item>
          <el-descriptions-item label="版本">{{ detail.ticket.version }}</el-descriptions-item>
          <el-descriptions-item label="教室">{{ detail.ticket.roomId }}</el-descriptions-item>
          <el-descriptions-item label="座位">{{ detail.ticket.posId }}</el-descriptions-item>
          <el-descriptions-item label="描述" :span="2">{{ detail.ticket.description }}</el-descriptions-item>
          <el-descriptions-item label="创建时间" :span="2">{{ detail.ticket.createdAt }}</el-descriptions-item>
        </el-descriptions>

        <div class="workflow-box">
          <h3>流转操作</h3>
          <p v-if="nextStep === 'readonly'" class="muted">当前工单状态无需进一步操作。</p>

          <div v-else-if="nextStep === 'accept'">
            <el-button type="primary" :loading="actionLoading" @click="doAccept">受理工单</el-button>
          </div>

          <el-form v-else-if="nextStep === 'verify'" label-position="top" size="small">
            <el-form-item label="是否影响使用">
              <el-switch v-model="verifyForm.affectsUse" active-text="影响使用（生成推荐限制）" inactive-text="不影响" />
            </el-form-item>
            <el-form-item label="核实结论" required>
              <el-input v-model="verifyForm.conclusion" placeholder="例如：现场确认座位损坏，影响使用" />
            </el-form-item>
            <el-form-item label="核实证据" required>
              <el-input v-model="verifyForm.evidence" type="textarea" :rows="2" placeholder="例如：现场照片/巡检记录编号" />
            </el-form-item>
            <el-button type="primary" :loading="actionLoading" @click="doVerify">提交核实</el-button>
          </el-form>

          <el-form v-else-if="nextStep === 'repair'" label-position="top" size="small">
            <el-form-item label="限制单号 conditionId" required>
              <el-input v-model="repairForm.conditionId" placeholder="核实后自动带出；如已刷新可重新核实获取" />
            </el-form-item>
            <el-form-item label="修复结论" required>
              <el-input v-model="repairForm.conclusion" placeholder="例如：已更换损坏面板并复检" />
            </el-form-item>
            <el-form-item label="修复证据" required>
              <el-input v-model="repairForm.evidence" type="textarea" :rows="2" placeholder="例如：维修记录/修复照片编号" />
            </el-form-item>
            <el-button type="primary" :loading="actionLoading" @click="doRepair">提交修复确认</el-button>
          </el-form>

          <el-form v-else-if="nextStep === 'close'" label-position="top" size="small">
            <el-form-item label="关闭结论" required>
              <el-input v-model="closeForm.conclusion" placeholder="例如：修复验证通过，关闭工单" />
            </el-form-item>
            <el-form-item label="关闭原因" required>
              <el-input v-model="closeForm.closeReason" placeholder="例如：已修复并复核" />
            </el-form-item>
            <el-button type="primary" :loading="actionLoading" @click="doClose">关闭工单</el-button>
          </el-form>
        </div>

        <div class="record-section">
          <h3>审计记录</h3>
          <el-table :data="detail.audit" size="small" border>
            <el-table-column prop="action" label="动作" width="110" />
            <el-table-column prop="operatorId" label="操作人" width="140" />
            <el-table-column prop="occurredAt" label="时间" width="180" />
            <el-table-column prop="conclusion" label="说明" />
          </el-table>
        </div>
        <div class="record-section">
          <h3>证据记录</h3>
          <el-empty v-if="!detail.evidence.length" description="暂无证据记录" :image-size="48" />
          <ul v-else class="evidence-list">
            <li v-for="item in detail.evidence" :key="item.evidenceId">{{ item.description }}</li>
          </ul>
        </div>
      </div>
    </el-dialog>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
  align-items: center;
}
.pager {
  margin-top: 12px;
  display: flex;
  justify-content: flex-end;
}
.dialog-alert {
  margin-bottom: 12px;
}
.workflow-box {
  margin-top: 16px;
  padding: 14px;
  border: 1px solid var(--c-border);
  border-radius: var(--radius);
  background: #fbfcfe;
}
.workflow-box h3,
.record-section h3 {
  margin: 0 0 10px;
  font-size: 15px;
}
.record-section {
  margin-top: 16px;
}
.evidence-list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
}
</style>

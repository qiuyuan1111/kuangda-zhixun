<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import { shortTime } from '@/studio/context'
import Glyph from '@/studio/Glyph.vue'
import AsyncPanel from '@/components/AsyncPanel.vue'
import {
  acceptTicket,
  closeTicket,
  getTicket,
  handoverTicket,
  layoutMappingTicket,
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
const layoutForm = reactive({ newLayoutVersion: 2, newPosId: '', reliable: true, evidence: '' })
const handoverForm = reactive({ noticeVersion: '', date: '', slot: '', evidence: '' })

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
    repairForm.conditionId = conditionByTicket.value[ticketNo] ?? sessionStorage.getItem('condition:'+ticketNo) ?? ''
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
  layoutForm.newLayoutVersion = 2
  layoutForm.newPosId = ''
  layoutForm.reliable = true
  layoutForm.evidence = ''
  handoverForm.noticeVersion = ''
  handoverForm.date = ''
  handoverForm.slot = ''
  handoverForm.evidence = ''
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
      sessionStorage.setItem('condition:'+detail.value.ticket.ticketNo, result.data.conditionId)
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

async function doLayoutMapping() {
  if (!detail.value || actionLoading.value) return
  if (!layoutForm.evidence.trim() || (layoutForm.reliable && !layoutForm.newPosId.trim())) {
    actionError.value = '请填写布局映射证据；可靠映射还需填写新位置标识'
    return
  }
  actionLoading.value = true
  actionError.value = ''
  actionMessage.value = ''
  try {
    await layoutMappingTicket(detail.value.ticket.ticketNo, {
      version: detail.value.ticket.version,
      newLayoutVersion: Number(layoutForm.newLayoutVersion),
      newPosId: layoutForm.reliable ? layoutForm.newPosId.trim() : null,
      reliable: layoutForm.reliable,
      evidence: layoutForm.evidence.trim(),
    })
    actionMessage.value = '布局映射已登记'
    await refreshAction(detail.value.ticket.ticketNo)
  } catch (error) {
    handleActionError(error)
  } finally {
    actionLoading.value = false
  }
}

async function doHandover() {
  if (!detail.value || actionLoading.value) return
  if (!handoverForm.noticeVersion.trim() || !handoverForm.date.trim()
    || !handoverForm.slot.trim() || !handoverForm.evidence.trim()) {
    actionError.value = '请填写公告版本、日期、时段和移交证据'
    return
  }
  actionLoading.value = true
  actionError.value = ''
  actionMessage.value = ''
  try {
    await handoverTicket(detail.value.ticket.ticketNo, {
      version: detail.value.ticket.version,
      noticeVersion: handoverForm.noticeVersion.trim(),
      date: handoverForm.date.trim(),
      slot: handoverForm.slot.trim(),
      evidence: handoverForm.evidence.trim(),
    })
    actionMessage.value = '公告错误移交已登记'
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
  <div class="tickets">
    <div class="split topline"><div><h1>反馈工单</h1><p class="muted">核实学生反馈，跟踪处理进度与座位恢复情况。</p></div>
    <button class="btn" :disabled="loading" @click="loadTickets"><Glyph name="Refresh"/>刷新工单</button></div>
    <div class="filters panel">
      <el-select v-model="filters.status" placeholder="全部状态" clearable  style="width: 140px">
        <el-option label="待受理" value="PENDING" />
        <el-option label="处理中" value="PROCESSING" />
        <el-option label="人工复核" value="MANUAL_REVIEW" />
        <el-option label="已修复" value="REPAIRED" />
        <el-option label="已关闭" value="CLOSED" />
      </el-select>
      <el-select v-model="filters.type" placeholder="全部类型" clearable  style="width: 170px">
        <el-option
          v-for="item in PROBLEM_TYPE_OPTIONS"
          :key="item.value"
          :label="item.label"
          :value="item.value"
        />
      </el-select>
      <el-input v-model="filters.roomId" placeholder="教室（如 B2-B204）" clearable  style="width: 180px" />
      <el-button type="primary"  @click="search">查询</el-button>
      <el-button  @click="resetFilters">重置</el-button>
    </div>

    <AsyncPanel
      :loading="loading"
      :error="errorMessage"
      :empty="!loading && !errorMessage && tickets.length === 0"
      empty-text="暂无匹配工单"
      @retry="loadTickets"
    >
      <div class="stack">
        <article v-for="item in tickets" :key="item.ticketNo" class="panel ticket">
          <div class="info">
            <div class="row"><b>{{item.roomId}}</b><strong>{{problemTypeLabel(item.type)}}</strong>
              <el-tag :type="statusTagType(item.status)">{{ticketStatusLabel(item.status)}}</el-tag>
            </div>
            <p>{{item.description}}</p>
            <span class="muted small">工单 {{item.ticketNo}}　·　位置 {{item.posId}}　·　{{shortTime(item.createdAt)}}</span>
          </div>
          <button class="btn" @click="openTicket(item)">查看详情 <Glyph name="ArrowRight" :size="14"/></button>
        </article>
      </div>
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

    <el-dialog v-model="detailVisible" title="处理工单" width="min(760px, 94vw)" destroy-on-close>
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
          <el-descriptions-item label="创建时间" :span="2">{{ shortTime(detail.ticket.createdAt) }}</el-descriptions-item>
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

        <div v-if="detail.ticket.status !== 'CLOSED'" class="workflow-box">
          <h3>布局映射（E-API-16）</h3>
          <el-form label-position="top" size="small">
            <el-form-item label="新布局版本" required>
              <el-input-number v-model="layoutForm.newLayoutVersion" :min="1" />
            </el-form-item>
            <el-form-item label="是否可靠映射">
              <el-switch v-model="layoutForm.reliable" active-text="可靠" inactive-text="不可靠（转人工复核）" />
            </el-form-item>
            <el-form-item label="新位置标识" :required="layoutForm.reliable">
              <el-input v-model="layoutForm.newPosId" placeholder="可靠映射时必填，如 P-B2B204-V2-0106" />
            </el-form-item>
            <el-form-item label="映射依据" required>
              <el-input v-model="layoutForm.evidence" type="textarea" :rows="2" placeholder="例如：布局 V2 坐标对照记录" />
            </el-form-item>
            <el-button type="primary" :loading="actionLoading" @click="doLayoutMapping">提交布局映射</el-button>
          </el-form>
        </div>

        <div v-if="detail.ticket.status === 'PROCESSING' || detail.ticket.status === 'MANUAL_REVIEW'" class="workflow-box">
          <h3>公告错误人工移交（E-API-14）</h3>
          <el-form label-position="top" size="small">
            <el-form-item label="原公告版本" required>
              <el-input v-model="handoverForm.noticeVersion" placeholder="如 NTC-20261227-000001" maxlength="36" />
            </el-form-item>
            <el-form-item label="目标日期" required>
              <el-input v-model="handoverForm.date" placeholder="如 2026-12-27" maxlength="10" />
            </el-form-item>
            <el-form-item label="时段" required>
              <el-input v-model="handoverForm.slot" placeholder="如 S3" maxlength="16" />
            </el-form-item>
            <el-form-item label="移交证据" required>
              <el-input v-model="handoverForm.evidence" type="textarea" :rows="2" placeholder="例如：现场公告截图与核对依据" />
            </el-form-item>
            <el-button type="primary" :loading="actionLoading" @click="doHandover">提交人工移交</el-button>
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
.tickets .filters{padding:20px;margin-bottom:18px;gap:12px}
.topline p{margin-top:6px}.ticket{display:flex;align-items:center;justify-content:space-between;padding:24px;gap:14px;flex-wrap:wrap}.info{min-width:0}
.info b{font-size:19px}.info strong{font-weight:500;color:#48685d}.info p{margin:13px 0;overflow-wrap:anywhere}
.tickets :deep(.el-dialog__body){max-height:65vh;overflow-y:auto}.ticket .btn{color:var(--teal)}.tickets :deep(.el-alert){margin-bottom:12px}
</style>

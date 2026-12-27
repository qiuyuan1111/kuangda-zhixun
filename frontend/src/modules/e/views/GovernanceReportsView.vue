<script setup lang="ts">
import { onBeforeUnmount, reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import { createReport, downloadReport, getReport, type ReportView } from '../api'

const form = reactive({ from: '', to: '', roomId: '', prompt: '' })
const report = ref<ReportView | null>(null)
const loading = ref(false)
const downloading = ref(false)
const errorMessage = ref('')
const message = ref('')
let timer: number | undefined

function stopPolling() {
  if (timer !== undefined) {
    window.clearInterval(timer)
    timer = undefined
  }
}

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

function statusTag(status: string): 'info' | 'warning' | 'success' | 'danger' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'PENDING') return 'warning'
  return 'info'
}

async function refreshReport(reportId: string) {
  try {
    const result = await getReport(reportId)
    report.value = result.data
    if (result.data.status === 'SUCCESS' || result.data.status === 'FAILED') stopPolling()
  } catch (error) {
    stopPolling()
    errorMessage.value = errorText(error)
  }
}

function startPolling(reportId: string) {
  stopPolling()
  timer = window.setInterval(() => {
    void refreshReport(reportId)
  }, 1500)
}

async function submit() {
  if (loading.value) return
  errorMessage.value = ''
  message.value = ''
  if (!form.from.trim() && !form.to.trim() && !form.roomId.trim() && !form.prompt.trim()) {
    errorMessage.value = '请至少填写时间范围、教室或自然语言描述之一'
    return
  }
  loading.value = true
  stopPolling()
  try {
    const result = await createReport({
      from: form.from.trim() || undefined,
      to: form.to.trim() || undefined,
      roomId: form.roomId.trim() || undefined,
      prompt: form.prompt.trim() || undefined,
    })
    report.value = result.data
    message.value = result.data.status === 'PENDING' ? '报告任务已提交，正在生成…' : '报告已生成'
    if (result.data.status === 'PENDING' || result.data.status === 'RUNNING') startPolling(result.data.reportId)
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function download() {
  const url = report.value?.downloadUrl
  if (!url || downloading.value) return
  downloading.value = true
  errorMessage.value = ''
  try {
    const blob = await downloadReport(url)
    const href = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = href
    link.download = `${report.value?.reportId ?? 'report'}.docx`
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(href)
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    downloading.value = false
  }
}

onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="reports">
    <div class="split topline">
      <div>
        <h1>运营报告</h1>
        <p class="muted">按时间范围、教室或自然语言生成运营报告，成功后下载 DOCX 文件。</p>
      </div>
    </div>
    <div class="panel padded stack">
      <div class="filters">
        <label>起始时间<input v-model="form.from" placeholder="如 2026-12-27T00:00:00Z" /></label>
        <label>结束时间<input v-model="form.to" placeholder="如 2026-12-27T23:59:59.999Z" /></label>
        <label>教室标识<input v-model="form.roomId" placeholder="如 B2-B204" maxlength="64" /></label>
      </div>
      <label>自然语言范围<input v-model="form.prompt" placeholder="如 2026-12-27 教室 B2-B204 的运营报告" maxlength="500" /></label>
      <div class="row">
        <button class="btn primary" :disabled="loading" @click="submit">{{ loading ? '提交中…' : '生成报告' }}</button>
      </div>
      <p v-if="errorMessage" role="alert" class="alert">{{ errorMessage }}</p>
      <p v-if="message" class="muted">{{ message }}</p>
    </div>
    <div v-if="report" class="panel padded stack">
      <div class="split">
        <div>
          <h3>报告任务 {{ report.reportId }}</h3>
          <p class="muted">创建时间：{{ report.createdAt }}</p>
        </div>
        <el-tag :type="statusTag(report.status)">{{ report.status }}</el-tag>
      </div>
      <div class="row">
        <button class="btn primary" :disabled="!report.downloadUrl || downloading" @click="download">
          {{ downloading ? '下载中…' : '下载 DOCX 报告' }}
        </button>
        <span v-if="!report.downloadUrl && report.status === 'SUCCESS'" class="muted">下载链接暂未返回</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.reports{display:grid;gap:18px}.filters{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:12px}
label{display:grid;gap:6px;font-size:13px;color:var(--muted)}input{height:36px;border:1px solid var(--line);border-radius:8px;padding:0 10px}
.row{display:flex;align-items:center;gap:12px}.alert{color:#b42318}
</style>

<script setup lang="ts">
import { ref } from 'vue'
import { ApiError } from '@/api/client'
import {
  confirmAgentProposal,
  createAgentSession,
  rejectAgentProposal,
  sendAgentMessage,
  type AgentMessageResult,
  type AgentProposal,
} from '../api'

interface ChatItem {
  role: 'user' | 'assistant'
  text: string
  toolCalls?: AgentMessageResult['toolCalls']
  proposal?: AgentProposal | null
}

const sessionId = ref('')
const input = ref('')
const loading = ref(false)
const deciding = ref('')
const items = ref<ChatItem[]>([])
const errorMessage = ref('')

const quickQuestions = [
  '今天有哪些待受理工单',
  '按类型统计',
  '查看健康事件',
  '给我一份效能摘要',
  '导出 2026-12-20 教室 B2-B204 的运营报告',
]

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

async function ensureSession(): Promise<string> {
  if (sessionId.value) return sessionId.value
  const result = await createAgentSession()
  sessionId.value = result.data.sessionId
  return sessionId.value
}

async function send(preset?: string) {
  const message = (preset ?? input.value).trim()
  if (!message || loading.value) return
  errorMessage.value = ''
  items.value.push({ role: 'user', text: message })
  if (!preset) input.value = ''
  loading.value = true
  try {
    const sid = await ensureSession()
    const result = await sendAgentMessage(sid, message)
    items.value.push({
      role: 'assistant',
      text: result.data.reply,
      toolCalls: result.data.toolCalls,
      proposal: result.data.proposal,
    })
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function decide(item: ChatItem, action: 'confirm' | 'reject') {
  if (!item.proposal || deciding.value) return
  errorMessage.value = ''
  deciding.value = item.proposal.proposalId
  try {
    const result = action === 'confirm'
      ? await confirmAgentProposal(item.proposal.proposalId)
      : await rejectAgentProposal(item.proposal.proposalId)
    item.proposal = result.data
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    deciding.value = ''
  }
}

function resetSession() {
  sessionId.value = ''
  items.value = []
  errorMessage.value = ''
}
</script>

<template>
  <div class="agent">
    <div class="split topline">
      <div>
        <h1>治理助手</h1>
        <p class="muted">E 模块治理效能 Agent（GEA）：只读查询工单、统计、健康事件与关联候选，给出处置建议；写操作生成待确认提案，人工确认后才执行。</p>
      </div>
      <button class="btn" type="button" @click="resetSession">新会话</button>
    </div>
    <div class="panel padded stack">
      <div class="quick">
        <button v-for="q in quickQuestions" :key="q" class="chip" type="button" :disabled="loading" @click="send(q)">{{ q }}</button>
      </div>
      <div class="chat">
        <p v-if="items.length === 0" class="muted">输入问题或点击上方快捷问题开始。</p>
        <div v-for="(item, index) in items" :key="index" class="msg" :class="item.role">
          <div class="bubble">
            <p class="text">{{ item.text }}</p>
            <details v-if="item.toolCalls && item.toolCalls.length" class="tools">
              <summary>工具调用（{{ item.toolCalls.length }}）</summary>
              <p v-for="(tool, i) in item.toolCalls" :key="i" class="tool">
                {{ tool.tool }} · {{ tool.status }} · {{ tool.durationMs }}ms
              </p>
            </details>
            <div v-if="item.proposal" class="proposal">
              <p><strong>动作提案：</strong>{{ item.proposal.action }}（目标 {{ item.proposal.targetRef || '-' }}）</p>
              <p class="muted">{{ item.proposal.reason }}</p>
              <p class="muted">状态：{{ item.proposal.status }}</p>
              <div v-if="item.proposal.status === 'PENDING'" class="row">
                <button class="btn primary" type="button" :disabled="deciding === item.proposal.proposalId" @click="decide(item, 'confirm')">确认执行</button>
                <button class="btn" type="button" :disabled="deciding === item.proposal.proposalId" @click="decide(item, 'reject')">否决</button>
              </div>
            </div>
          </div>
        </div>
      </div>
      <form class="row" @submit.prevent="send()">
        <input v-model="input" placeholder="例如：今天有哪些待受理工单" maxlength="1000" />
        <button class="btn primary" type="submit" :disabled="loading">{{ loading ? '处理中…' : '发送' }}</button>
      </form>
      <p v-if="errorMessage" role="alert" class="alert">{{ errorMessage }}</p>
    </div>
  </div>
</template>

<style scoped>
.agent{display:grid;gap:18px}
.split{display:flex;justify-content:space-between;align-items:flex-start;gap:12px}
.stack{display:grid;gap:12px}
.quick{display:flex;flex-wrap:wrap;gap:8px}
.chip{border:1px solid var(--line);background:#fff;border-radius:16px;padding:4px 12px;font-size:12px;cursor:pointer}
.chat{display:grid;gap:10px;max-height:460px;overflow:auto}
.msg{display:flex}
.msg.user{justify-content:flex-end}
.bubble{border:1px solid var(--line);border-radius:10px;padding:8px 12px;max-width:80%;background:#fff}
.msg.user .bubble{background:#eef6f2}
.text{white-space:pre-wrap;margin:0}
.tools{margin-top:6px;font-size:12px;color:var(--muted)}
.tool{margin:2px 0}
.proposal{margin-top:8px;border-top:1px dashed var(--line);padding-top:6px}
.row{display:flex;gap:8px;align-items:center}
input{flex:1;height:36px;border:1px solid var(--line);border-radius:8px;padding:0 10px}
.alert{color:#b42318}
</style>

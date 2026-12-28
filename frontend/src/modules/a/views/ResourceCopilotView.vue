<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '@/api/client'
import { listBuildings, todayInCampus, type BuildingItem } from '../api'
import { listNotices, type NoticeListItem } from '../noticeApi'
import {
  confirmCopilotProposal,
  fetchCopilotCapabilities,
  listCopilotSessions,
  rejectCopilotProposal,
  runCopilotSession,
  type AgentActionProposal,
  type AgentSessionRecord,
  type CopilotCapabilities,
} from '../copilotApi'
import {
  COPILOT_DEMO_PRESETS,
  formatActionType,
  formatFsmState,
  riskTagType,
  validateCopilotImage,
  type CopilotMode,
  type CopilotPreset,
  type PlannerPreference,
} from '../copilotRules'

const router = useRouter()

const loadingCaps = ref(false)
const running = ref(false)
const actionBusyId = ref<string | null>(null)
const errorText = ref('')

const capabilities = ref<CopilotCapabilities | null>(null)
const pendingNotices = ref<NoticeListItem[]>([])
const teachingBuildings = ref<BuildingItem[]>([])
const sessions = ref<AgentSessionRecord[]>([])
const currentSession = ref<AgentSessionRecord | null>(null)
const fileInputRef = ref<HTMLInputElement | null>(null)

const llmDialogVisible = ref(false)
const llmForm = reactive({
  baseUrl: '',
  apiKey: '',
  model: 'gpt-4o-mini',
})

const form = reactive({
  mode: 'PATROL' as CopilotMode,
  instruction: COPILOT_DEMO_PRESETS[0].instruction,
  noticeId: '',
  targetDate: todayInCampus(),
  buildingId: 'B2',
  periodPair: '3-4',
  rawNoticeText: '',
  imageBase64: '',
  imageMimeType: '',
  imageFileName: '',
  plannerPreference: 'AUTO' as PlannerPreference,
  simulateTimeout: false,
})

const buildingOptions = computed(() => {
  const teaching = teachingBuildings.value.filter((b) => b.buildingType === 'TEACHING')
  if (teaching.length > 0) {
    return teaching.map((b) => ({
      value: b.buildingId,
      label: `${b.buildingId} · ${b.buildingName}`,
    }))
  }
  return ['B1', 'B2', 'B3', 'B4', 'B5'].map((b) => ({ value: b, label: b }))
})

const hasRuntimeLlmKey = computed(() => Boolean(llmForm.apiKey.trim() && llmForm.baseUrl.trim()))

function formatErr(err: unknown): string {
  if (err instanceof ApiError) {
    const traceSuffix = err.traceId ? `（traceId: ${err.traceId}）` : ''
    return `[${err.code}] ${err.message}${traceSuffix}`
  }
  return err instanceof Error ? err.message : '操作失败'
}

async function bootstrap() {
  loadingCaps.value = true
  errorText.value = ''
  try {
    const [capRes, sesRes, noticeRes, bldgRes] = await Promise.all([
      fetchCopilotCapabilities(),
      listCopilotSessions(15),
      listNotices({ status: 'PENDING_REVIEW', page: 1, pageSize: 30 }).catch(() => null),
      listBuildings(true).catch(() => null),
    ])
    capabilities.value = capRes.data
    sessions.value = sesRes.data.items
    if (sesRes.data.items.length > 0 && !currentSession.value) {
      currentSession.value = sesRes.data.items[0]
    }
    if (noticeRes) {
      pendingNotices.value = noticeRes.data.items
      if (!form.noticeId && pendingNotices.value.length > 0) {
        form.noticeId = pendingNotices.value[0].noticeId
      }
    }
    if (bldgRes) {
      teachingBuildings.value = bldgRes.data.items
    }
  } catch (err) {
    errorText.value = formatErr(err)
  } finally {
    loadingCaps.value = false
  }
}

function applyPreset(preset: CopilotPreset) {
  form.mode = preset.mode
  form.instruction = preset.instruction
  form.rawNoticeText = preset.rawNoticeText ?? ''
  form.simulateTimeout = Boolean(preset.simulateTimeout)
  errorText.value = ''
}

function handleImageSelect(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) {
    return
  }
  const err = validateCopilotImage(file)
  if (err) {
    ElMessage.error(err)
    input.value = ''
    return
  }
  const reader = new FileReader()
  reader.onload = () => {
    const result = typeof reader.result === 'string' ? reader.result : ''
    form.imageBase64 = result
    form.imageMimeType = file.type
    form.imageFileName = file.name
  }
  reader.readAsDataURL(file)
}

function clearImage() {
  form.imageBase64 = ''
  form.imageMimeType = ''
  form.imageFileName = ''
  if (fileInputRef.value) {
    fileInputRef.value.value = ''
  }
}

function clearLlmConfig() {
  llmForm.apiKey = ''
  llmForm.baseUrl = ''
  llmForm.model = capabilities.value?.defaultModel ?? 'gpt-4o-mini'
  llmDialogVisible.value = false
  ElMessage.info('已清空内存中的临时大模型配置')
}

async function handleRun() {
  running.value = true
  errorText.value = ''
  try {
    const res = await runCopilotSession(
      {
        mode: form.mode,
        instruction: form.instruction.trim() || undefined,
        noticeId: form.mode === 'DIAGNOSE_NOTICE' ? form.noticeId || undefined : undefined,
        targetDate: form.mode === 'NOTICE_INGEST' ? form.targetDate || undefined : undefined,
        buildingId: form.mode === 'NOTICE_INGEST' ? form.buildingId || undefined : undefined,
        periodPair: form.mode === 'NOTICE_INGEST' ? form.periodPair || undefined : undefined,
        rawNoticeText:
          form.mode === 'NOTICE_INGEST' ? form.rawNoticeText.trim() || undefined : undefined,
        imageBase64: form.mode === 'NOTICE_INGEST' ? form.imageBase64 || undefined : undefined,
        imageMimeType: form.mode === 'NOTICE_INGEST' ? form.imageMimeType || undefined : undefined,
        plannerPreference: form.plannerPreference,
        simulateTimeout: form.simulateTimeout,
      },
      hasRuntimeLlmKey.value
        ? { baseUrl: llmForm.baseUrl, apiKey: llmForm.apiKey, model: llmForm.model }
        : undefined,
    )
    currentSession.value = res.data
    const listRes = await listCopilotSessions(15)
    sessions.value = listRes.data.items
  } catch (err) {
    errorText.value = formatErr(err)
  } finally {
    running.value = false
  }
}

async function handleConfirm(proposal: AgentActionProposal) {
  if (!currentSession.value) return
  try {
    const { value: note } = await ElMessageBox.prompt(
      `即将以资源管理员身份真实执行「${proposal.title}」。请输入人工复核确认备注（可选）：`,
      '人工复核确认（HITL）',
      {
        confirmButtonText: '确认执行',
        cancelButtonText: '取消',
        inputPlaceholder: '例如：已核对原件与台账，同意执行',
      },
    )
    actionBusyId.value = proposal.proposalId
    const res = await confirmCopilotProposal(
      currentSession.value.sessionId,
      proposal.proposalId,
      note,
    )
    currentSession.value = res.data
    ElMessage.success('已按人工确认执行生效并写入审计日志')
    await bootstrap()
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(formatErr(err))
    }
  } finally {
    actionBusyId.value = null
  }
}

async function handleReject(proposal: AgentActionProposal) {
  if (!currentSession.value) return
  try {
    const { value: reason } = await ElMessageBox.prompt(
      `拒绝建议「${proposal.title}」不会修改任何业务数据。请输入拒绝原因（可选）：`,
      '拒绝建议',
      {
        confirmButtonText: '确认拒绝',
        cancelButtonText: '取消',
        inputPlaceholder: '例如：经人工核实无需变更',
      },
    )
    actionBusyId.value = proposal.proposalId
    const res = await rejectCopilotProposal(
      currentSession.value.sessionId,
      proposal.proposalId,
      reason,
    )
    currentSession.value = res.data
    ElMessage.info('已记录人工拒绝决定，业务数据零变更')
    const listRes = await listCopilotSessions(15).catch(() => null)
    if (listRes) {
      sessions.value = listRes.data.items
    }
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(formatErr(err))
    }
  } finally {
    actionBusyId.value = null
  }
}

onMounted(() => {
  void bootstrap()
})
</script>

<template>
  <section class="copilot-page stack">
    <header class="page-card copilot-head split">
      <div>
        <h1 class="page-title">智能核验助手（ResourceCopilot Agent）</h1>
        <p class="page-subtitle">
          模块 A 专属管理端智能体：基于「规则引擎 + LLM 白名单工具调用 + 有限状态机」实现多模态公告解析、异常诊断与突发调度，所有写操作强制人工复核确认。
        </p>
      </div>
      <div class="row head-chips">
        <span class="chip">工具白名单 {{ capabilities?.allowedTools.length ?? 6 }} 项</span>
        <span class="chip blue">硬超时 {{ capabilities?.timeoutMs ?? 3000 }}ms 降级</span>
        <span class="chip warm">强制人工确认（HITL）</span>
        <el-button size="small" @click="llmDialogVisible = true">
          {{ hasRuntimeLlmKey ? 'LLM 已配置（内存态）' : '配置外部 LLM（可选）' }}
        </el-button>
      </div>
    </header>

    <div v-if="errorText" class="alert" role="alert">{{ errorText }}</div>

    <div class="copilot-grid">
      <!-- 左侧：感知输入与场景控制台 -->
      <aside class="page-card stack control-col">
        <div class="split">
          <h2>感知输入与场景</h2>
          <el-button text size="small" :loading="loadingCaps" @click="bootstrap">刷新上下文</el-button>
        </div>

        <div class="preset-bar">
          <button
            v-for="preset in COPILOT_DEMO_PRESETS"
            :key="preset.id"
            type="button"
            class="btn compact"
            @click="applyPreset(preset)"
          >
            {{ preset.label }}
          </button>
        </div>

        <label class="field">
          <span class="field-label">运行模式</span>
          <el-select v-model="form.mode" style="width: 100%">
            <el-option value="PATROL" label="一键巡检（待审逾期 + 采集失败）" />
            <el-option value="DIAGNOSE_NOTICE" label="异常公告深度诊断（错楼 / 候选修正 / 容量差）" />
            <el-option value="SCHEDULE_PARSE" label="突发闭馆/停楼自然语言调度" />
            <el-option value="NOTICE_INGEST" label="公众号截图 / 文本公告智能录入" />
            <el-option value="AUTO" label="自动识别意图（AUTO）" />
          </el-select>
        </label>

        <label v-if="form.mode === 'DIAGNOSE_NOTICE'" class="field">
          <span class="field-label">目标待审公告（可选，留空自动选异常最多项）</span>
          <el-select
            v-model="form.noticeId"
            clearable
            filterable
            placeholder="选择待审公告"
            style="width: 100%"
          >
            <el-option
              v-for="n in pendingNotices"
              :key="n.noticeId"
              :value="n.noticeId"
              :label="`${n.date} ${n.buildingId} ${n.periodPair}节 · 异常 ${n.unresolvedErrorCount}`
                + ` · ${n.noticeId}`"
            />
          </el-select>
        </label>

        <label class="field">
          <span class="field-label">管理员指令</span>
          <el-input
            v-model="form.instruction"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
            placeholder="输入巡检、诊断或突发闭馆/停楼指令..."
          />
        </label>

        <template v-if="form.mode === 'NOTICE_INGEST'">
          <div class="row scope-row">
            <label class="field grow">
              <span class="field-label">日期</span>
              <input v-model="form.targetDate" type="date" class="control" />
            </label>
            <label class="field grow">
              <span class="field-label">教学楼</span>
              <el-select v-model="form.buildingId" style="width: 100%">
                <el-option
                  v-for="b in buildingOptions"
                  :key="b.value"
                  :value="b.value"
                  :label="b.label"
                />
              </el-select>
            </label>
            <label class="field grow">
              <span class="field-label">双节段</span>
              <el-select v-model="form.periodPair" style="width: 100%">
                <el-option
                  v-for="p in ['1-2', '3-4', '5-6', '7-8', '9-10', '11-12']"
                  :key="p"
                  :value="p"
                  :label="`${p}节`"
                />
              </el-select>
            </label>
          </div>

          <label class="field">
            <span class="field-label">粘贴公众号/教务群空教室文本</span>
            <el-input
              v-model="form.rawNoticeText"
              type="textarea"
              :rows="4"
              placeholder="例：2026-12-27 博2 3-4节空闲教室：博2-B204（110座）、博2-A302（106座）"
            />
          </label>

          <div class="field">
            <span class="field-label">上传公众号公告截图（PNG/JPG/WEBP ≤ 5MB，可选）</span>
            <div class="row">
              <input
                ref="fileInputRef"
                type="file"
                accept="image/png,image/jpeg,image/webp"
                @change="handleImageSelect"
              />
              <el-button
                v-if="form.imageFileName"
                size="small"
                text
                type="danger"
                @click="clearImage"
              >
                移除 {{ form.imageFileName }}
              </el-button>
            </div>
            <img
              v-if="form.imageBase64"
              :src="form.imageBase64"
              :alt="form.imageFileName || '公众号公告预览图'"
              class="upload-preview"
            />
          </div>
        </template>

        <div class="row split options-row">
          <el-radio-group v-model="form.plannerPreference" size="small">
            <el-radio-button value="AUTO">自动</el-radio-button>
            <el-radio-button value="RULES">纯规则</el-radio-button>
            <el-radio-button value="LLM">LLM 优先</el-radio-button>
          </el-radio-group>
          <el-checkbox v-model="form.simulateTimeout">模拟 3s 超时降级</el-checkbox>
        </div>

        <el-button type="primary" size="large" :loading="running" @click="handleRun">
          启动智能体分析（只读诊断，不自动写库）
        </el-button>

        <div class="history-box stack">
          <h3>最近会话轨迹（{{ sessions.length }}）</h3>
          <div v-if="sessions.length === 0" class="muted small">暂无历史会话</div>
          <button
            v-for="item in sessions"
            :key="item.sessionId"
            type="button"
            class="session-item"
            :class="{ selected: currentSession?.sessionId === item.sessionId }"
            @click="currentSession = item"
          >
            <div class="split">
              <strong>{{ item.sessionId }}</strong>
              <el-tag size="small" :type="riskTagType(item.riskLevel)">
                {{ formatFsmState(item.state) }}
              </el-tag>
            </div>
            <p class="muted small clamp">{{ item.diagnosisSummary }}</p>
          </button>
        </div>
      </aside>

      <!-- 右侧：FSM 状态机、工具轨迹与人工复核提案 -->
      <main class="stack result-col">
        <div v-if="!currentSession" class="page-card blank">
          <h3>尚未执行智能体分析</h3>
          <p class="muted">可在左侧选择任一快捷场景或输入自然语言指令，观察 Agent 完整的感知 → 决策 → 工具执行 → 人工确认闭环。</p>
        </div>

        <template v-else>
          <section class="page-card stack">
            <div class="split">
              <div>
                <h2>诊断结论 · {{ currentSession.sessionId }}</h2>
                <p class="muted small">
                  规划引擎：{{ currentSession.plannerUsed }}
                  <span v-if="currentSession.modelName">（{{ currentSession.modelName }}）</span>
                  · 提示版本：{{ currentSession.promptVersion }}
                  · 总耗时 {{ currentSession.totalDurationMs }}ms
                </p>
              </div>
              <div class="row">
                <el-tag :type="riskTagType(currentSession.riskLevel)">
                  风险：{{ currentSession.riskLevel }}
                </el-tag>
                <el-tag type="info">状态：{{ formatFsmState(currentSession.state) }}</el-tag>
                <el-tag v-if="currentSession.degraded" type="warning">已触发平滑降级</el-tag>
              </div>
            </div>

            <p class="summary-box">{{ currentSession.diagnosisSummary }}</p>

            <!-- FSM 状态迁移链 -->
            <div class="fsm-strip">
              <span
                v-for="(tr, idx) in currentSession.stateTransitions"
                :key="`${tr.toState}-${idx}`"
                class="fsm-node"
                :class="{
                  danger: tr.toState === 'REJECTED',
                  warn: tr.toState === 'DEGRADED_FALLBACK',
                }"
              >
                {{ formatFsmState(tr.toState) }}
              </span>
            </div>
          </section>

          <!-- 待人工确认提案卡片（HITL） -->
          <section class="page-card stack">
            <div class="split">
              <h2>待人工确认建议（{{ currentSession.proposals.length }}）</h2>
              <div class="row">
                <el-button size="small" text @click="router.push('/admin/resource/notices')">
                  前往公告核验
                </el-button>
                <el-button size="small" text @click="router.push('/admin/resource/rooms')">
                  前往教室管理
                </el-button>
              </div>
            </div>

            <div v-if="currentSession.proposals.length === 0" class="muted">
              当前会话未生成写操作建议（安全拦截或系统运行健康无需变更）。
            </div>

            <article
              v-for="prop in currentSession.proposals"
              :key="prop.proposalId"
              class="proposal-card stack"
            >
              <div class="split">
                <div>
                  <h3>{{ prop.title }}</h3>
                  <p class="muted small">
                    {{ formatActionType(prop.actionType) }}
                    · 目标 {{ prop.targetType }}:{{ prop.targetId }}
                    · 置信度 {{ Math.round(prop.confidence * 100) }}%
                  </p>
                </div>
                <div class="row">
                  <el-tag size="small" :type="riskTagType(prop.riskLevel)">
                    风险 {{ prop.riskLevel }}
                  </el-tag>
                  <el-tag
                    size="small"
                    :type="
                      prop.status === 'CONFIRMED'
                        ? 'success'
                        : prop.status === 'REJECTED'
                          ? 'info'
                          : 'warning'
                    "
                  >
                    {{
                      prop.status === 'CONFIRMED'
                        ? '已人工确认执行'
                        : prop.status === 'REJECTED'
                          ? '已人工拒绝'
                          : '待人工确认'
                    }}
                  </el-tag>
                </div>
              </div>

              <p class="rationale">{{ prop.rationale }}</p>

              <details class="payload-details">
                <summary class="muted small">查看结构化执行参数（JSON）</summary>
                <pre class="code-box">{{ JSON.stringify(prop.payload, null, 2) }}</pre>
              </details>

              <div v-if="prop.status === 'PENDING_CONFIRM'" class="row">
                <el-button
                  type="primary"
                  size="small"
                  :loading="actionBusyId === prop.proposalId"
                  @click="handleConfirm(prop)"
                >
                  确认采纳并执行
                </el-button>
                <el-button
                  size="small"
                  :disabled="actionBusyId === prop.proposalId"
                  @click="handleReject(prop)"
                >
                  拒绝建议
                </el-button>
              </div>

              <div v-else class="stack decision-box">
                <div class="decision-meta muted small">
                  处置人：{{ prop.decidedBy }} · 时间：{{ prop.decidedAt }} · 备注：{{ prop.decisionNote }}
                </div>
                <details
                  v-if="prop.executionResult && Object.keys(prop.executionResult).length > 0"
                  class="payload-details"
                >
                  <summary class="muted small">查看执行回执（JSON）</summary>
                  <pre class="code-box">{{ JSON.stringify(prop.executionResult, null, 2) }}</pre>
                </details>
              </div>
            </article>
          </section>

          <!-- 工具调用轨迹与状态迁移详情 -->
          <section class="page-card stack">
            <h2>决策与白名单工具调用轨迹（{{ currentSession.stepTraces.length }} 步）</h2>
            <el-table :data="currentSession.stepTraces" size="small" border>
              <el-table-column prop="stepNo" label="#" width="52" />
              <el-table-column prop="phase" label="阶段" width="110" />
              <el-table-column prop="toolName" label="工具 / 引擎" width="210" />
              <el-table-column prop="outputSummary" label="观测结果摘要" min-width="260" />
              <el-table-column prop="durationMs" label="耗时(ms)" width="88" />
              <el-table-column prop="status" label="状态" width="96" />
            </el-table>
          </section>
        </template>
      </main>
    </div>

    <el-dialog v-model="llmDialogVisible" title="临时外部 LLM 配置（仅内存态，不落盘）" width="480px">
      <div class="stack">
        <p class="muted small">
          仅用于实时切换 OpenAI / DeepSeek 兼容大模型进行多步规划与视觉读图；密钥仅保存在当前页面内存，刷新或清空即销毁，绝不写入浏览器存储或数据库。
        </p>
        <label class="field">
          <span class="field-label">兼容接口 Base URL（HTTPS）</span>
          <el-input v-model="llmForm.baseUrl" placeholder="例如：https://api.deepseek.com/v1" />
        </label>
        <label class="field">
          <span class="field-label">模型名称</span>
          <el-input v-model="llmForm.model" placeholder="gpt-4o-mini / deepseek-chat" />
        </label>
        <label class="field">
          <span class="field-label">API Key（仅本次会话请求头透传）</span>
          <el-input v-model="llmForm.apiKey" type="password" show-password placeholder="sk-..." />
        </label>
      </div>
      <template #footer>
        <el-button @click="clearLlmConfig">清空并关闭</el-button>
        <el-button type="primary" @click="llmDialogVisible = false">保存至内存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.copilot-grid {
  display: grid;
  grid-template-columns: minmax(320px, 410px) minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}
.head-chips {
  gap: 8px;
}
.preset-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.field {
  display: grid;
  gap: 6px;
}
.field-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink);
}
.scope-row .grow {
  flex: 1 1 100px;
}
.options-row {
  padding-top: 4px;
}
.summary-box {
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--pale);
  color: var(--ink);
  line-height: 1.6;
}
.fsm-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.fsm-node {
  padding: 5px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  background: var(--paper);
  border: 1px solid var(--line);
  color: var(--teal);
}
.fsm-node.warn {
  color: var(--c-reserved);
  border-color: var(--c-reserved);
}
.fsm-node.danger {
  color: var(--c-occupied);
  border-color: var(--c-occupied);
}
.proposal-card {
  padding: 16px;
  border-radius: 12px;
  border: 1px solid var(--line);
  background: var(--paper);
}
.rationale {
  color: var(--ink);
  font-size: 13px;
}
.code-box {
  margin: 8px 0 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--c-surface);
  border: 1px solid var(--line);
  font-size: 12px;
  overflow-x: auto;
}
.history-box {
  border-top: 1px solid var(--line);
  padding-top: 14px;
}
.session-item {
  display: grid;
  gap: 4px;
  text-align: left;
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid var(--line);
  background: var(--c-surface);
}
.session-item.selected {
  border-color: var(--teal);
  background: var(--pale);
}
.clamp {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.upload-preview {
  max-width: 100%;
  max-height: 180px;
  object-fit: contain;
  border-radius: 10px;
  border: 1px solid var(--line);
  background: var(--c-surface);
}
@media (max-width: 960px) {
  .copilot-grid {
    grid-template-columns: 1fr;
  }
}
</style>

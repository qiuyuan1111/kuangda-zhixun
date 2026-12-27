import {
  apiGet,
  apiRequest,
  createIdempotencyKey,
  type ApiResult,
} from '@/api/client'
import type { AgentFsmState, CopilotMode, PlannerPreference } from './copilotRules'

export interface CopilotCapabilities {
  agentName: string
  module: string
  promptVersion: string
  defaultPlanner: string
  llmServerConfigured: boolean
  defaultModel: string
  timeoutMs: number
  maxSteps: number
  allowedTools: string[]
  fsmStates: AgentFsmState[]
  humanConfirmationRequired: boolean
  supportedModes: CopilotMode[]
}

export interface AgentStateTransition {
  fromState: string
  toState: string
  event: string
  timestamp: string
  detail: string
}

export interface AgentStepTrace {
  stepNo: number
  phase: string
  toolName: string
  inputSummary: string
  outputSummary: string
  durationMs: number
  status: string
}

export interface AgentActionProposal {
  proposalId: string
  actionType: string
  title: string
  targetType: string
  targetId: string
  riskLevel: 'LOW' | 'MEDIUM' | 'HIGH' | string
  confidence: number
  rationale: string
  payload: Record<string, unknown>
  status: 'PENDING_CONFIRM' | 'CONFIRMED' | 'REJECTED' | string
  decidedBy: string | null
  decidedAt: string | null
  decisionNote: string | null
  executionResult: Record<string, unknown> | null
}

export interface AgentSessionRecord {
  sessionId: string
  mode: string
  operatorId: string
  instruction: string
  state: AgentFsmState
  plannerMode: string
  plannerUsed: string
  modelName: string | null
  promptVersion: string
  degraded: boolean
  degradeReason: string | null
  riskLevel: string
  diagnosisSummary: string
  extractedNoticeDraft: Record<string, unknown> | null
  stateTransitions: AgentStateTransition[]
  stepTraces: AgentStepTrace[]
  proposals: AgentActionProposal[]
  createdAt: string
  updatedAt: string
  totalDurationMs: number
}

export interface RunCopilotRequest {
  mode: CopilotMode
  instruction?: string
  noticeId?: string
  targetDate?: string
  buildingId?: string
  periodPair?: string
  rawNoticeText?: string
  imageBase64?: string
  imageMimeType?: string
  plannerPreference?: PlannerPreference
  simulateTimeout?: boolean
}

export interface RuntimeLlmConfig {
  baseUrl?: string
  apiKey?: string
  model?: string
}

export function fetchCopilotCapabilities(): Promise<ApiResult<CopilotCapabilities>> {
  return apiGet<CopilotCapabilities>('/api/v1/resource/copilot/capabilities')
}

export function runCopilotSession(
  body: RunCopilotRequest,
  llmConfig?: RuntimeLlmConfig,
): Promise<ApiResult<AgentSessionRecord>> {
  const headers: Record<string, string> = {}
  if (llmConfig?.apiKey?.trim()) {
    headers['X-Agent-Llm-Key'] = llmConfig.apiKey.trim()
  }
  if (llmConfig?.baseUrl?.trim()) {
    headers['X-Agent-Llm-Base-Url'] = llmConfig.baseUrl.trim()
  }
  if (llmConfig?.model?.trim()) {
    headers['X-Agent-Llm-Model'] = llmConfig.model.trim()
  }
  return apiRequest<AgentSessionRecord>('/api/v1/resource/copilot/sessions', {
    method: 'POST',
    body,
    headers,
  })
}

export function listCopilotSessions(
  limit = 20,
): Promise<ApiResult<{ items: AgentSessionRecord[]; total: number }>> {
  return apiGet<{ items: AgentSessionRecord[]; total: number }>(
    `/api/v1/resource/copilot/sessions?limit=${encodeURIComponent(String(limit))}`,
  )
}

export function getCopilotSession(sessionId: string): Promise<ApiResult<AgentSessionRecord>> {
  const encodedId = encodeURIComponent(sessionId)
  return apiGet<AgentSessionRecord>(`/api/v1/resource/copilot/sessions/${encodedId}`)
}

export function confirmCopilotProposal(
  sessionId: string,
  proposalId: string,
  note?: string,
  overrides?: Record<string, unknown>,
): Promise<ApiResult<AgentSessionRecord>> {
  const encodedSession = encodeURIComponent(sessionId)
  const encodedProposal = encodeURIComponent(proposalId)
  return apiRequest<AgentSessionRecord>(
    `/api/v1/resource/copilot/sessions/${encodedSession}/proposals/${encodedProposal}/confirm`,
    {
      method: 'POST',
      headers: { 'Idempotency-Key': createIdempotencyKey('copilot-confirm') },
      body: { note: note?.trim() || undefined, overrides },
    },
  )
}

export function rejectCopilotProposal(
  sessionId: string,
  proposalId: string,
  reason?: string,
): Promise<ApiResult<AgentSessionRecord>> {
  const encodedSession = encodeURIComponent(sessionId)
  const encodedProposal = encodeURIComponent(proposalId)
  return apiRequest<AgentSessionRecord>(
    `/api/v1/resource/copilot/sessions/${encodedSession}/proposals/${encodedProposal}/reject`,
    {
      method: 'POST',
      body: { reason: reason?.trim() || undefined },
    },
  )
}

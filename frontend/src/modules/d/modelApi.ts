import { apiGet, apiPost } from '@/api/client'
import type { GuidePowerPatch, GuideStructuredPreferencePatch } from './agent/v3/types'
import type { IssueUnderstanding } from './repair/types'

export interface ModelStatusData {
  configured: boolean
  reason?: 'MISSING' | 'INCOMPLETE' | 'INVALID' | 'UNREADABLE'
}

export interface ModelTestData {
  ok: true
  kind: 'preference'
  durationMs: number
}

export interface ModelPreferenceSuggestion {
  groupSize?: number
  seatedCount?: number
  gap?: number
  reseatCount?: number
  power?: GuidePowerPatch
  patch: GuideStructuredPreferencePatch
  clarification: string | null
}

export type ModelRepairUnderstanding = IssueUnderstanding

export function fetchModelStatus(signal?: AbortSignal) {
  return apiGet<ModelStatusData>('/api/local/model/status', { role: 'STUDENT', signal })
}

export function testModelConnection() {
  return apiPost<ModelTestData>('/api/local/model/test', {}, { role: 'STUDENT' })
}

export function parseModelPreference(text: string, signal?: AbortSignal) {
  return apiPost<ModelPreferenceSuggestion>(
    '/api/local/model/parse',
    { kind: 'preference', text },
    { role: 'STUDENT', signal },
  )
}

export function parseModelRepair(text: string, signal?: AbortSignal) {
  return apiPost<ModelRepairUnderstanding>(
    '/api/local/model/parse',
    { kind: 'repair', text },
    { role: 'STUDENT', signal },
  )
}

/**
 * 报修上报的接口适配层：统一复用 api 客户端的 traceId、错误码、身份头与无存储约束。
 * 不记录、不返回 ctx 到任何日志或浏览器存储；请求超时仅作为“结果待核实”，不自动另起新单。
 */

import { ApiError, apiGet, apiPost, createTraceId } from '@/api/client'
import type {
  CreateFeedbackRequest,
  IssueContextRequest,
  MineQuery,
  MyFeedbackPage,
  PendingTicketReceipt,
  RepairApiAdapter,
} from './types'

export const E_CREATE_TIMEOUT_MS = 5000
export const D_CONTEXT_TIMEOUT_MS = 5000

function isAbortError(error: unknown): boolean {
  return (
    (typeof DOMException !== 'undefined' &&
      error instanceof DOMException &&
      error.name === 'AbortError') ||
    (error instanceof Error && error.name === 'AbortError')
  )
}

async function withRequestTimeout<T>(
  timeoutMs: number,
  timeoutMessage: string,
  action: (signal: AbortSignal) => Promise<T>,
): Promise<T> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    return await action(controller.signal)
  } catch (error) {
    if (isAbortError(error)) {
      throw new ApiError(timeoutMessage, 0, createTraceId(), 0)
    }
    throw error
  } finally {
    clearTimeout(timer)
  }
}

export function createRepairApiAdapter(
  options: { createTimeoutMs?: number; contextTimeoutMs?: number } = {},
): RepairApiAdapter {
  const createTimeoutMs = options.createTimeoutMs ?? E_CREATE_TIMEOUT_MS
  const contextTimeoutMs = options.contextTimeoutMs ?? D_CONTEXT_TIMEOUT_MS
  return {
    issueContext(input: IssueContextRequest) {
      return withRequestTimeout(
        contextTimeoutMs,
        '签发反馈上下文超时，未向 E 提交',
        async signal => {
          const result = await apiPost<{ ctx: string; expiresAt: string }>(
            `/api/v1/seatmap/rooms/${encodeURIComponent(input.roomId)}/feedback-contexts`,
            { seatKey: input.seatKey, layoutVersion: input.layoutVersion },
            {
              role: 'STUDENT',
              headers: { 'X-Page-Id': input.pageId },
              idempotencyKey: input.idempotencyKey,
              signal,
            },
          )
          return result.data
        },
      )
    },
    createFeedback(input: CreateFeedbackRequest) {
      return withRequestTimeout(createTimeoutMs, '提交请求超时，结果待核实', async signal => {
        const result = await apiPost<PendingTicketReceipt>(
          '/api/v1/governance/feedbacks',
          { ctx: input.ctx, type: input.type, description: input.description },
          {
            role: 'STUDENT',
            headers: { 'Idempotency-Key': input.idempotencyKey },
            signal,
          },
        )
        return result.data
      })
    },
    async fetchMine(query: MineQuery) {
      const params = new URLSearchParams({
        page: String(query.page),
        pageSize: String(query.pageSize),
      })
      if (query.status) params.set('status', query.status)
      const result = await apiGet<MyFeedbackPage>(
        `/api/v1/governance/feedbacks/mine?${params.toString()}`,
        { role: 'STUDENT' },
      )
      return result.data
    },
  }
}

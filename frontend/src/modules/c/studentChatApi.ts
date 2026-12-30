import { apiGet, apiPost, apiRequest } from '@/api/client'
import { MAX_STORED_CHAT_MESSAGES } from './chatHistory'

export interface RemoteChatHistory<T = unknown> {
  messages: T[]
  anonymousSessionId: string
}

function headersFor(token: string): Record<string, string> {
  return { 'X-Student-Session': token }
}

function normalize<T>(raw: unknown): RemoteChatHistory<T> {
  const row = (typeof raw === 'object' && raw !== null ? raw : {}) as Record<string, unknown>
  return {
    messages: Array.isArray(row.messages) ? (row.messages as T[]) : [],
    anonymousSessionId: typeof row.anonymousSessionId === 'string' ? row.anonymousSessionId : '',
  }
}

/** 读取服务端保存的学生对话记录（跨设备登录后恢复）。 */
export async function fetchRemoteChatHistory<T>(token: string): Promise<RemoteChatHistory<T>> {
  const { data } = await apiGet<unknown>('/api/v1/search/student/chat-history', {
    role: 'STUDENT',
    headers: headersFor(token),
  })
  return normalize<T>(data)
}

/** 保存学生对话记录到服务端；只保留最近 80 条。 */
export async function saveRemoteChatHistory<T>(
  token: string,
  messages: T[],
  anonymousSessionId: string,
): Promise<void> {
  const normalizedSessionId = anonymousSessionId.trim().slice(0, 128)
  await apiRequest<unknown>('/api/v1/search/student/chat-history', {
    method: 'PUT',
    role: 'STUDENT',
    headers: headersFor(token),
    body: {
      messages: messages.slice(-MAX_STORED_CHAT_MESSAGES),
      anonymousSessionId: normalizedSessionId || null,
    },
  })
}

/** 清空服务端学生对话记录。 */
export async function clearRemoteChatHistory(token: string): Promise<void> {
  await apiPost<unknown>('/api/v1/search/student/chat-history/clear', undefined, {
    role: 'STUDENT',
    headers: headersFor(token),
  })
}
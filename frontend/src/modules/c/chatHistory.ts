export interface ChatHistorySnapshot<T = unknown> {
  messages: T[]
  anonymousSessionId: string
}

const CHAT_HISTORY_PREFIX = 'campus.chat.history.v1:'
export const MAX_STORED_CHAT_MESSAGES = 80

export function chatHistoryKey(ownerKey: string): string {
  return `${CHAT_HISTORY_PREFIX}${encodeURIComponent(ownerKey || 'guest')}`
}

function storageOrNull(): Storage | null {
  try {
    return globalThis.localStorage ?? null
  } catch {
    return null
  }
}

export function loadChatHistory<T>(ownerKey: string): ChatHistorySnapshot<T> | null {
  const storage = storageOrNull()
  if (!storage) return null
  try {
    const raw = storage.getItem(chatHistoryKey(ownerKey))
    if (!raw) return null
    const parsed: unknown = JSON.parse(raw)
    if (typeof parsed !== 'object' || parsed === null) return null
    const row = parsed as Record<string, unknown>
    const messages = Array.isArray(row.messages) ? (row.messages as T[]) : []
    const anonymousSessionId =
      typeof row.anonymousSessionId === 'string' ? row.anonymousSessionId : ''
    return {
      messages: messages.slice(-MAX_STORED_CHAT_MESSAGES),
      anonymousSessionId,
    }
  } catch {
    return null
  }
}

export function saveChatHistory<T>(
  ownerKey: string,
  messages: T[],
  anonymousSessionId: string,
): void {
  const storage = storageOrNull()
  if (!storage) return
  try {
    if (!messages.length) {
      storage.removeItem(chatHistoryKey(ownerKey))
      return
    }
    const snapshot: ChatHistorySnapshot<T> = {
      messages: messages.slice(-MAX_STORED_CHAT_MESSAGES),
      anonymousSessionId,
    }
    storage.setItem(chatHistoryKey(ownerKey), JSON.stringify(snapshot))
  } catch {
    // 本地存储已满或不可用时忽略持久化，不影响当前对话
  }
}

export function clearChatHistory(ownerKey: string): void {
  const storage = storageOrNull()
  if (!storage) return
  try {
    storage.removeItem(chatHistoryKey(ownerKey))
  } catch {
    // 忽略本地存储异常
  }
}
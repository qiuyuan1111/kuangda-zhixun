import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  chatHistoryKey,
  clearChatHistory,
  loadChatHistory,
  MAX_STORED_CHAT_MESSAGES,
  saveChatHistory,
} from './chatHistory'

class MemoryStorage {
  private map = new Map<string, string>()
  getItem(key: string) { return this.map.get(key) ?? null }
  setItem(key: string, value: string) { this.map.set(key, value) }
  removeItem(key: string) { this.map.delete(key) }
}

beforeEach(() => {
  vi.stubGlobal('localStorage', new MemoryStorage())
})

describe('C 对话历史本地持久化', () => {
  it('按学生账号隔离保存对话和匿名会话 ID', () => {
    saveChatHistory('student:u1', [
      { id: 1, role: 'user', text: '明天下午2点哪里有空教室' },
      { id: 2, role: 'assistant', text: '全校范围...' },
    ], 'session-1')

    const u1 = loadChatHistory<{ id: number; role: string; text: string }>('student:u1')
    expect(u1?.messages).toHaveLength(2)
    expect(u1?.messages[0]?.text).toBe('明天下午2点哪里有空教室')
    expect(u1?.anonymousSessionId).toBe('session-1')
    expect(loadChatHistory('student:u2')).toBeNull()
    expect(chatHistoryKey('guest')).toBe('campus.chat.history.v1:guest')
  })

  it('只保留最近 80 条消息，清空后移除记录', () => {
    const messages = Array.from({ length: 100 }, (_, index) => ({ id: index + 1, role: 'user', text: `q${index + 1}` }))
    saveChatHistory('guest', messages, 's')
    const snapshot = loadChatHistory<{ id: number }>('guest')
    expect(snapshot?.messages).toHaveLength(MAX_STORED_CHAT_MESSAGES)
    expect(snapshot?.messages[0]?.id).toBe(21)
    clearChatHistory('guest')
    expect(loadChatHistory('guest')).toBeNull()
  })
})
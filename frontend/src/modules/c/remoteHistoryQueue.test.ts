import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'

const saveRemoteChatHistory = vi.fn()
const clearRemoteChatHistory = vi.fn()

vi.mock('./studentChatApi', () => ({
  saveRemoteChatHistory: (...args: unknown[]) => saveRemoteChatHistory(...args),
  clearRemoteChatHistory: (...args: unknown[]) => clearRemoteChatHistory(...args),
}))

import { createRemoteHistoryQueue } from './remoteHistoryQueue'

function flush() {
  return new Promise((resolve) => setTimeout(resolve, 0))
}

describe('createRemoteHistoryQueue', () => {
  beforeEach(() => {
    saveRemoteChatHistory.mockReset().mockResolvedValue(undefined)
    clearRemoteChatHistory.mockReset().mockResolvedValue(undefined)
  })

  it('coalesces pending saves per owner and sends only the latest snapshot immediately', async () => {
    const queue = createRemoteHistoryQueue<{ id: number; role: string; text: string }>({
      currentToken: () => 'token-1',
      onUnauthorized: vi.fn(),
    })
    queue.save('student:u1', 'token-1', [{ id: 1, role: 'user', text: 'first' }], 's-1', true)
    queue.save('student:u1', 'token-1', [{ id: 2, role: 'user', text: 'latest' }], 's-1', true)
    await flush()
    await flush()
    expect(saveRemoteChatHistory).toHaveBeenCalledTimes(2)
    expect(saveRemoteChatHistory.mock.calls[0][1]).toEqual([{ id: 1, role: 'user', text: 'first' }])
    expect(saveRemoteChatHistory.mock.calls[1][1]).toEqual([{ id: 2, role: 'user', text: 'latest' }])
  })

  it('ignores guests and clears remote history on explicit local clear', async () => {
    const queue = createRemoteHistoryQueue({ currentToken: () => 'token-1', onUnauthorized: vi.fn() })
    queue.save('guest', 'token-1', [{ id: 1 }], 's-1', true)
    queue.clear('student:u1', '')
    await flush()
    expect(saveRemoteChatHistory).not.toHaveBeenCalled()
    expect(clearRemoteChatHistory).not.toHaveBeenCalled()

    queue.clear('student:u1', 'token-1')
    await flush()
    expect(clearRemoteChatHistory).toHaveBeenCalledWith('token-1')
  })

  it('expires the student session when a save returns 401 for the current token', async () => {
    const onUnauthorized = vi.fn()
    saveRemoteChatHistory.mockRejectedValueOnce(new ApiError('登录已失效', 40101, 'trace-1', 401))
    const queue = createRemoteHistoryQueue({
      currentToken: () => 'token-current',
      onUnauthorized,
    })
    queue.save('student:u1', 'token-current', [{ id: 1 }], 's-1', true)
    await flush()
    expect(onUnauthorized).toHaveBeenCalledTimes(1)
  })
})
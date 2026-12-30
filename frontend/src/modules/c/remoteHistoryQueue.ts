import { ApiError } from '@/api/client'
import { clearRemoteChatHistory, saveRemoteChatHistory } from './studentChatApi'

type RemoteHistoryJob<T> =
  | { kind: 'save'; owner: string; token: string; messages: T[]; anonymousSessionId: string }
  | { kind: 'clear'; owner: string; token: string }

export interface RemoteHistoryQueue<T> {
  save(owner: string, token: string, messages: T[], anonymousSessionId: string, immediate?: boolean): void
  clear(owner: string, token: string): void
  dispose(): void
}

interface QueueOptions {
  currentToken(): string
  onUnauthorized(): void
}

/**
 * 学生对话历史的远端串行同步队列：同一账号只保留最后一个待同步任务，串行提交，401 时通知登录态过期。
 * 仅负责传输编排，不依赖页面状态。
 */
export function createRemoteHistoryQueue<T>(options: QueueOptions): RemoteHistoryQueue<T> {
  let timer: number | undefined
  let draining = false
  let queue: RemoteHistoryJob<T>[] = []

  async function drain() {
    if (draining) return
    draining = true
    try {
      while (queue.length) {
        const job = queue.shift() as RemoteHistoryJob<T>
        try {
          if (job.kind === 'clear') await clearRemoteChatHistory(job.token)
          else await saveRemoteChatHistory(job.token, job.messages as unknown[], job.anonymousSessionId)
        } catch (error) {
          if (error instanceof ApiError && error.status === 401 && job.token === options.currentToken()) {
            options.onUnauthorized()
          }
          // 服务端保存失败时保留本地缓存；下次对话变化会再次尝试保存
        }
      }
    } finally {
      draining = false
      if (queue.length) void drain()
    }
  }

  function schedule(immediate: boolean) {
    if (immediate) {
      if (timer !== undefined) window.clearTimeout(timer)
      timer = undefined
      void drain()
      return
    }
    if (timer === undefined) {
      timer = window.setTimeout(() => {
        timer = undefined
        void drain()
      }, 250)
    }
  }

  return {
    save(owner, token, messages, anonymousSessionId, immediate = false) {
      if (!token || !owner.startsWith('student:')) return
      const snapshot = JSON.parse(JSON.stringify(messages.slice(-80))) as T[]
      queue = queue.filter((job) => job.owner !== owner)
      if (!snapshot.length) {
        queue.push({ kind: 'clear', owner, token })
      } else {
        queue.push({ kind: 'save', owner, token, messages: snapshot, anonymousSessionId })
      }
      schedule(immediate)
    },
    clear(owner, token) {
      if (!token || !owner.startsWith('student:')) return
      queue = queue.filter((job) => job.owner !== owner)
      queue.push({ kind: 'clear', owner, token })
      schedule(true)
    },
    dispose() {
      if (timer !== undefined) window.clearTimeout(timer)
      timer = undefined
      queue = []
    },
  }
}
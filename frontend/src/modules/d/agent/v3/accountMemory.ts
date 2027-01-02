import { ref, watch } from 'vue'
import { useStudentStore } from '@/modules/c/stores/student'
import { useSessionStore } from '@/stores/session'
import type { GuideMemoryStorage } from './memory'

// 只用学生账户的内部 ID 分区。旧的无归属键、姓名、学号、会话令牌均不参与存储。
export async function accountKey(id: string): Promise<string | null> {
  if (!id.trim()) return null
  try {
    const data = new TextEncoder().encode('seatmate.guide.v2/' + id)
    const digest = await globalThis.crypto.subtle.digest('SHA-256', data)
    return 'seatmate.guide.v2.' + Array.from(new Uint8Array(digest), x => x.toString(16).padStart(2, '0')).join('')
  } catch {
    return null
  }
}

export function accountStorage(key: string | null, active: () => boolean): GuideMemoryStorage | null {
  if (!key) return null
  function storage() {
    if (!active()) throw new Error('学生会话已变化')
    return globalThis.localStorage
  }
  return {
    getItem: () => storage().getItem(key!),
    setItem: (_, value) => storage().setItem(key!, value),
    removeItem: () => storage().removeItem(key!),
  }
}

// C 负责身份和会话。D 仅在学生登录期间使用已分区的偏好，失效时由父组件卸载旧助手。
export function useGuideAccount(reset: () => void) {
  const profile = useStudentStore()
  const session = useSessionStore()
  const key = ref<string | null>(null)
  const current = () => session.isStudent && profile.isLoggedIn ? profile.currentStudent?.id ?? '' : ''
  const expiry = () => Date.parse(profile.tokenExpiresAt)
  watch([current, () => profile.tokenExpiresAt, () => session.role], ([id], previous, cleanup) => {
    if (previous.length) reset()
    key.value = null
    let cancelled = false
    let timer: ReturnType<typeof setTimeout> | undefined
    cleanup(() => { cancelled = true; clearTimeout(timer) })
    if (!id || !(expiry() > Date.now())) return
    function checkExpiry() {
      const remaining = expiry() - Date.now()
      if (remaining > 0) timer = setTimeout(checkExpiry, Math.min(remaining, 2_147_483_647))
      else { key.value = null; reset() }
    }
    checkExpiry()
    void accountKey(id).then(result => {
      if (!cancelled && expiry() > Date.now()) key.value = result
    })
  }, { immediate: true, flush: 'sync' })
  return { key, active: (owner: string) => Boolean(owner && owner === key.value && current() && expiry() > Date.now()) }
}

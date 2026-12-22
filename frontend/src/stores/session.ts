import { defineStore } from 'pinia'

export type DemoRole = 'STUDENT' | 'GOVERNANCE_ADMIN'

const STORAGE_KEY = 'campus.demo.role'

export function normalizeDemoRole(value: unknown): DemoRole {
  return value === 'GOVERNANCE_ADMIN' ? 'GOVERNANCE_ADMIN' : 'STUDENT'
}

export function readDemoRole(): DemoRole {
  try {
    return normalizeDemoRole(globalThis.localStorage?.getItem(STORAGE_KEY))
  } catch {
    return 'STUDENT'
  }
}

export function writeDemoRole(role: DemoRole): void {
  try {
    globalThis.localStorage?.setItem(STORAGE_KEY, role)
  } catch {
    // 本地存储不可用时仍可继续当前会话
  }
}

export const useSessionStore = defineStore('session', {
  state: () => ({ role: readDemoRole() }),
  getters: {
    isAdmin: (state) => state.role === 'GOVERNANCE_ADMIN',
  },
  actions: {
    setRole(role: DemoRole) {
      this.role = normalizeDemoRole(role)
      writeDemoRole(this.role)
    },
  },
})

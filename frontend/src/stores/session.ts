import { defineStore } from 'pinia'

export type DemoRole = 'STUDENT' | 'RESOURCE_ADMIN' | 'MONITOR_ADMIN' | 'GOVERNANCE_ADMIN'

const STORAGE_KEY = 'campus.demo.role'
const ROLES: DemoRole[] = ['STUDENT', 'RESOURCE_ADMIN', 'MONITOR_ADMIN', 'GOVERNANCE_ADMIN']

export const DEMO_ROLE_OPTIONS: Array<{ value: DemoRole; label: string }> = [
  { value: 'STUDENT', label: '学生' },
  { value: 'RESOURCE_ADMIN', label: '资源管理员' },
  { value: 'MONITOR_ADMIN', label: '监测管理员' },
  { value: 'GOVERNANCE_ADMIN', label: '治理管理员' },
]

export function normalizeDemoRole(value: unknown): DemoRole {
  return typeof value === 'string' && (ROLES as string[]).includes(value)
    ? (value as DemoRole)
    : 'STUDENT'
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
    isStudent: (state) => state.role === 'STUDENT',
    isResourceAdmin: (state) => state.role === 'RESOURCE_ADMIN',
    isMonitorAdmin: (state) => state.role === 'MONITOR_ADMIN',
    isGovernanceAdmin: (state) => state.role === 'GOVERNANCE_ADMIN',
  },
  actions: {
    setRole(role: DemoRole) {
      this.role = normalizeDemoRole(role)
      writeDemoRole(this.role)
    },
  },
})

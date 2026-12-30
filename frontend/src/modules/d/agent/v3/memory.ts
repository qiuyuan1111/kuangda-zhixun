import type { GuideMemory, RegionPreference } from './types'

export const GUIDE_MEMORY_STORAGE_KEY = 'seatmate.guide.memory.v1'

export interface GuideMemoryStorage {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem(key: string): void
}

const REGIONS: RegionPreference[] = [
  'ANY',
  'LEFT',
  'CENTER',
  'RIGHT',
  'FRONT',
  'MIDDLE',
  'BACK',
  'FRONT_LEFT',
  'FRONT_CENTER',
  'FRONT_RIGHT',
  'MIDDLE_LEFT',
  'MIDDLE_CENTER',
  'MIDDLE_RIGHT',
  'BACK_LEFT',
  'BACK_CENTER',
  'BACK_RIGHT',
]

export function defaultGuideMemory(): GuideMemory {
  return {
    version: 1,
    remember: false,
    region: 'ANY',
    regionLevel: 'soft',
    neighborBothEmpty: false,
    goalPriority: 'connect',
    powerNear: false,
    updatedAt: null,
  }
}

export function cloneGuideMemory(memory: GuideMemory): GuideMemory {
  return { ...memory }
}

export function sanitizeGuideMemory(value: unknown): GuideMemory | null {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return null
  const item = value as Record<string, unknown>
  if (item.version !== 1) return null
  if (typeof item.remember !== 'boolean') return null
  if (typeof item.region !== 'string' || !(REGIONS as string[]).includes(item.region)) return null
  if (item.regionLevel !== 'hard' && item.regionLevel !== 'soft') return null
  if (typeof item.neighborBothEmpty !== 'boolean') return null
  if (item.goalPriority !== 'keep' && item.goalPriority !== 'connect') return null
  const updatedAt = typeof item.updatedAt === 'string' && Number.isFinite(Date.parse(item.updatedAt))
    ? item.updatedAt
    : null
  return {
    version: 1,
    remember: item.remember,
    region: item.region as RegionPreference,
    regionLevel: item.regionLevel,
    neighborBothEmpty: item.neighborBothEmpty,
    goalPriority: item.goalPriority,
    powerNear: item.powerNear === true,
    updatedAt,
  }
}

export function loadGuideMemory(storage: GuideMemoryStorage | null | undefined): GuideMemory {
  if (!storage) return defaultGuideMemory()
  try {
    const raw = storage.getItem(GUIDE_MEMORY_STORAGE_KEY)
    if (!raw) return defaultGuideMemory()
    return sanitizeGuideMemory(JSON.parse(raw)) ?? defaultGuideMemory()
  } catch {
    return defaultGuideMemory()
  }
}

export function saveGuideMemory(storage: GuideMemoryStorage | null | undefined, memory: GuideMemory): boolean {
  if (!storage) return false
  try {
    if (!memory.remember) {
      storage.removeItem(GUIDE_MEMORY_STORAGE_KEY)
      return false
    }
    storage.setItem(GUIDE_MEMORY_STORAGE_KEY, JSON.stringify({
      version: 1,
      remember: true,
      region: memory.region,
      regionLevel: memory.regionLevel,
      neighborBothEmpty: memory.neighborBothEmpty,
      goalPriority: memory.goalPriority,
      powerNear: memory.powerNear === true,
      updatedAt: memory.updatedAt,
    }))
    return true
  } catch {
    return false
  }
}

export function clearGuideMemory(storage: GuideMemoryStorage | null | undefined): void {
  try {
    storage?.removeItem(GUIDE_MEMORY_STORAGE_KEY)
  } catch {
    // 本地存储不可用时忽略
  }
}

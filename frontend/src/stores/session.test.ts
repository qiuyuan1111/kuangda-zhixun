import { describe, expect, it } from 'vitest'
import { normalizeDemoRole } from './session'

describe('demo role normalization', () => {
  it('accepts the four supported demo roles', () => {
    expect(normalizeDemoRole('STUDENT')).toBe('STUDENT')
    expect(normalizeDemoRole('RESOURCE_ADMIN')).toBe('RESOURCE_ADMIN')
    expect(normalizeDemoRole('MONITOR_ADMIN')).toBe('MONITOR_ADMIN')
    expect(normalizeDemoRole('GOVERNANCE_ADMIN')).toBe('GOVERNANCE_ADMIN')
  })

  it('defaults unexpected values to STUDENT', () => {
    expect(normalizeDemoRole(undefined)).toBe('STUDENT')
    expect(normalizeDemoRole('SUPER_ADMIN')).toBe('STUDENT')
  })
})

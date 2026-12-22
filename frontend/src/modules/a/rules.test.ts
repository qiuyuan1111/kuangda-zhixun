import { describe, expect, it } from 'vitest'
import type { RoomEligibilityItem } from './api'
import {
  buildingTypeLabel,
  eligibilityLabel,
  eligibilityReasonLabel,
  filterRoomsByKeyword,
  formatCampusTime,
  layoutStatusLabel,
  normalizeRoomIdInput,
  seatPointPercent,
} from './rules'

const SAMPLE_ROOMS: RoomEligibilityItem[] = [
  {
    roomId: 'B2-B204',
    buildingId: 'B2',
    buildingName: '博学楼2号楼',
    floor: 2,
    roomNo: 'B204',
    venueCategory: '公用多媒体',
    eligibility: 'AVAILABLE',
    reason: null,
    temporarilyClosed: false,
    noticeVersion: 'NTC-20261222-001',
    ruleVersion: 'RULE-2026-V1.0',
    validFrom: '2026-12-22T00:00:00Z',
    validTo: '2026-12-22T04:00:00Z',
  },
  {
    roomId: 'B1-A203',
    buildingId: 'B1',
    buildingName: '博学楼1号楼',
    floor: 2,
    roomNo: 'A203',
    venueCategory: '公用多媒体',
    eligibility: 'UNAVAILABLE',
    reason: 'CLOSED',
    temporarilyClosed: true,
    noticeVersion: null,
    ruleVersion: 'RULE-2026-V1.0',
    validFrom: null,
    validTo: null,
  },
]

describe('A resource room rules', () => {
  it('maps eligibility statuses to Chinese labels', () => {
    expect(eligibilityLabel('AVAILABLE')).toBe('可自习')
    expect(eligibilityLabel('UNAVAILABLE')).toBe('不可自习')
    expect(eligibilityLabel('OTHER')).toBe('OTHER')
  })

  it('maps all 6 frozen eligibility reason codes plus null/unknown', () => {
    expect(eligibilityReasonLabel(null)).toBe('正常开放')
    expect(eligibilityReasonLabel('')).toBe('正常开放')
    expect(eligibilityReasonLabel('DISABLED')).toBe('已停用')
    expect(eligibilityReasonLabel('CLOSED')).toBe('临时关闭')
    expect(eligibilityReasonLabel('SOURCE_UNAVAILABLE')).toBe('公告源暂不可用')
    expect(eligibilityReasonLabel('NO_NOTICE')).toBe('暂无有效公告')
    expect(eligibilityReasonLabel('NOT_LISTED')).toBe('不在开放清单内')
    expect(eligibilityReasonLabel('EXPIRED')).toBe('公告已过期')
    expect(eligibilityReasonLabel('CUSTOM_REASON')).toBe('CUSTOM_REASON')
  })

  it('maps building types and layout statuses', () => {
    expect(buildingTypeLabel('TEACHING')).toBe('教学楼')
    expect(buildingTypeLabel('DORM')).toBe('宿舍')
    expect(buildingTypeLabel('CANTEEN')).toBe('食堂')
    expect(layoutStatusLabel('PUBLISHED')).toBe('已发布（现行）')
    expect(layoutStatusLabel('ARCHIVED')).toBe('已归档')
  })

  it('normalizes roomId and filters rooms case-insensitively', () => {
    expect(normalizeRoomIdInput('  b2-b204 ')).toBe('B2-B204')
    expect(filterRoomsByKeyword(SAMPLE_ROOMS, '')).toHaveLength(2)
    expect(filterRoomsByKeyword(SAMPLE_ROOMS, 'b2-b204').map((r) => r.roomId)).toEqual(['B2-B204'])
    expect(filterRoomsByKeyword(SAMPLE_ROOMS, '1号楼').map((r) => r.roomId)).toEqual(['B1-A203'])
    expect(filterRoomsByKeyword(SAMPLE_ROOMS, 'B9-999')).toHaveLength(0)
  })

  it('clamps normalized seat coordinates to safe percentages', () => {
    expect(seatPointPercent(0.25)).toBe(25)
    expect(seatPointPercent('0.5123')).toBe(51.23)
    expect(seatPointPercent(-0.2)).toBe(0)
    expect(seatPointPercent(1.5)).toBe(100)
    expect(seatPointPercent('invalid')).toBe(0)
  })

  it('formats campus timestamps safely', () => {
    expect(formatCampusTime(null)).toBe('—')
    expect(formatCampusTime('')).toBe('—')
    expect(formatCampusTime('not-a-date')).toBe('not-a-date')
    expect(formatCampusTime('2026-12-22T02:00:00Z')).toContain('10:00:00')
  })
})

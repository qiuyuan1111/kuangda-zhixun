import { describe, expect, it } from 'vitest'
import type { RoomEligibilityItem } from './api'
import {
  buildingTypeLabel,
  buildGridSeatPositions,
  eligibilityLabel,
  eligibilityReasonLabel,
  extractConflictVersion,
  filterRoomsByKeyword,
  formatCampusTime,
  layoutStatusLabel,
  normalizeRoomIdInput,
  parseAisleCols,
  seatPointPercent,
  validatePatchRoomForm,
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

  it('validates IF-A-09 room status patch forms', () => {
    expect(validatePatchRoomForm({ version: 0, temporarilyClosed: true })).toBe(
      '乐观锁版本号 version 必须是大于等于 1 的整数',
    )
    expect(validatePatchRoomForm({ version: 1.5, enabled: false })).toBe(
      '乐观锁版本号 version 必须是大于等于 1 的整数',
    )
    expect(validatePatchRoomForm({ version: 1 })).toBe(
      'enabled 与 temporarilyClosed 至少需要指定一项',
    )
    expect(
      validatePatchRoomForm({ version: 1, temporarilyClosed: true, closeReason: 'a'.repeat(256) }),
    ).toBe('关闭原因长度不能超过 255 个字符')
    expect(
      validatePatchRoomForm({ version: 2, temporarilyClosed: true, closeReason: '临时检修' }),
    ).toBeNull()
    expect(validatePatchRoomForm({ version: 2, temporarilyClosed: false })).toBeNull()
    expect(validatePatchRoomForm({ version: 1, enabled: false })).toBeNull()
    expect(validatePatchRoomForm({ version: 3, enabled: true })).toBeNull()
  })

  it('extracts current version from 40901 conflict messages', () => {
    expect(extractConflictVersion('教室版本冲突，期望 version=1，当前 version=3')).toBe(3)
    expect(extractConflictVersion('当前version=12')).toBe(12)
    expect(extractConflictVersion('参数错误')).toBeNull()
    expect(extractConflictVersion(null)).toBeNull()
  })

  it('builds grid seat positions with aisles and prevPosId inheritance', () => {
    expect(parseAisleCols('3, 5', 6)).toEqual([3, 5])
    expect(parseAisleCols('', 6)).toEqual([])
    expect(() => parseAisleCols('7', 6)).toThrow()

    const prevSeats = [
      { posId: 'P-B2B204-V1-0101', row: 1, col: 1, x: 0.06, y: 0.1, prevPosId: null },
    ]
    const seats = buildGridSeatPositions({
      roomId: 'B2-B204',
      gridRows: 2,
      gridCols: 4,
      nextVersion: 2,
      aisleCols: [2],
      prevSeats,
    })
    expect(seats).toHaveLength(6)
    expect(seats[0]).toMatchObject({
      posId: 'P-B2B204-V2-0101',
      row: 1,
      col: 1,
      x: 0.06,
      y: 0.1,
      prevPosId: 'P-B2B204-V1-0101',
    })
    expect(seats.some((s) => s.col === 2)).toBe(false)
    expect(
      seats.every(
        (s) => Number(s.x) > 0 && Number(s.x) < 1 && Number(s.y) > 0 && Number(s.y) < 1,
      ),
    ).toBe(true)
    expect(new Set(seats.map((s) => s.posId)).size).toBe(6)
  })

  it('clears prevPosId when grid dimensions or aisle columns change', () => {
    const fullPrevSeats = [
      { posId: 'P-B2B204-V1-0101', row: 1, col: 1, x: 0.06, y: 0.1, prevPosId: null },
      { posId: 'P-B2B204-V1-0103', row: 1, col: 3, x: 0.6467, y: 0.1, prevPosId: null },
      { posId: 'P-B2B204-V1-0104', row: 1, col: 4, x: 0.94, y: 0.1, prevPosId: null },
      { posId: 'P-B2B204-V1-0201', row: 2, col: 1, x: 0.06, y: 0.92, prevPosId: null },
      { posId: 'P-B2B204-V1-0203', row: 2, col: 3, x: 0.6467, y: 0.92, prevPosId: null },
      { posId: 'P-B2B204-V1-0204', row: 2, col: 4, x: 0.94, y: 0.92, prevPosId: null },
    ]

    const sameStructure = buildGridSeatPositions({
      roomId: 'B2-B204',
      gridRows: 2,
      gridCols: 4,
      nextVersion: 2,
      aisleCols: [2],
      prevSeats: fullPrevSeats,
      prevGridRows: 2,
      prevGridCols: 4,
    })
    expect(sameStructure.every((s) => s.prevPosId !== null)).toBe(true)

    const rowChanged = buildGridSeatPositions({
      roomId: 'B2-B204',
      gridRows: 3,
      gridCols: 4,
      nextVersion: 2,
      aisleCols: [2],
      prevSeats: fullPrevSeats,
      prevGridRows: 2,
      prevGridCols: 4,
    })
    expect(rowChanged.every((s) => s.prevPosId === null)).toBe(true)

    const aisleChanged = buildGridSeatPositions({
      roomId: 'B2-B204',
      gridRows: 2,
      gridCols: 4,
      nextVersion: 2,
      aisleCols: [3],
      prevSeats: fullPrevSeats,
      prevGridRows: 2,
      prevGridCols: 4,
    })
    expect(aisleChanged.every((s) => s.prevPosId === null)).toBe(true)
  })
})

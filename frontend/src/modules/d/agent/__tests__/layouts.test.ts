import { describe, expect, it } from 'vitest'
import {
  LayoutMappingError,
  bindSnapshot,
  buildAdjacency,
  cellIdOf,
  computeZoneModel,
  coordinateKey,
  distanceForCells,
  dominantZoneOf,
  eligibleSetOf,
  isEligibleCell,
  normalizeTemplate,
  pendingSeatCountOf,
  roundCoord,
  zoneOfCell,
} from '../layouts'
import { PLANNER_TEMPLATES, TEMPLATE_REPLAY_FIXTURE, TEMPLATE_V1, TEMPLATE_V2 } from '../templates'
import { NOW, buildSnapshot, iso, stageSnapshot } from './helpers'

function mappingCode(fn: () => unknown): string {
  try {
    fn()
  } catch (error) {
    if (error instanceof LayoutMappingError) return error.code
    throw error
  }
  return 'NO_ERROR'
}

describe('布局版本绑定与几何映射', () => {
  it('已核对的 B204 v1 模板为 9×16、110 座，且不含内部 posId', () => {
    expect(TEMPLATE_V1.roomId).toBe('B2-B204')
    expect(TEMPLATE_V1.layoutVersion).toBe(1)
    expect(TEMPLATE_V1.gridRows).toBe(9)
    expect(TEMPLATE_V1.gridCols).toBe(16)
    expect(TEMPLATE_V1.cells).toHaveLength(110)
    expect(TEMPLATE_V1.cells.some(cell => 'posId' in cell)).toBe(false)
    expect(new Set(TEMPLATE_V1.cells.map(cell => cell.id)).size).toBe(110)
    expect(new Set(TEMPLATE_V1.cells.map(cell => `${cell.x},${cell.y}`)).size).toBe(110)
    expect(PLANNER_TEMPLATES.map(item => item.layoutVersion)).toEqual([1, 2])
  })

  it('演示 v2 为 106 座且与 v1 共用 9×16 网格；两份 110 座布局只有 102 个位置相同', () => {
    expect(TEMPLATE_V2.cells).toHaveLength(106)
    const v1Ids = new Set(TEMPLATE_V1.cells.map(cell => cell.id))
    const missing = TEMPLATE_V1.cells.filter(
      cell => !v1Ids.has(cell.id) || !TEMPLATE_V2.cells.some(c => c.id === cell.id),
    )
    expect(missing.map(cell => cell.id)).toEqual(['1-6', '1-11', '9-15', '9-16'])
    const rcV1 = new Set(TEMPLATE_V1.cells.map(cell => cell.id))
    const rcReplay = new Set(TEMPLATE_REPLAY_FIXTURE.cells.map(cell => cell.id))
    const xyV1 = new Set(TEMPLATE_V1.cells.map(cell => `${cell.x.toFixed(6)},${cell.y.toFixed(6)}`))
    const xyReplay = new Set(
      TEMPLATE_REPLAY_FIXTURE.cells.map(cell => `${cell.x.toFixed(6)},${cell.y.toFixed(6)}`),
    )
    expect([...rcV1].filter(id => rcReplay.has(id))).toHaveLength(102)
    expect([...xyV1].filter(key => xyReplay.has(key))).toHaveLength(102)
  })

  it('模板校验拒绝重复行列、重复坐标、越界与空模板', () => {
    expect(() => normalizeTemplate(null)).toThrow('必须是对象')
    expect(() => normalizeTemplate({ ...TEMPLATE_V1, roomId: ' ' })).toThrow('roomId')
    expect(() => normalizeTemplate({ ...TEMPLATE_V1, layoutVersion: 0 })).toThrow('正整数')
    expect(() => normalizeTemplate({ ...TEMPLATE_V1, gridRows: 0 })).toThrow('行列数')
    expect(() => normalizeTemplate({ ...TEMPLATE_V1, cells: [] })).toThrow('坐标')
    expect(() =>
      normalizeTemplate({
        ...TEMPLATE_V1,
        cells: [
          { row: 1, col: 1, x: 0.1, y: 0.1 },
          { row: 1, col: 1, x: 0.2, y: 0.2 },
        ],
      }),
    ).toThrow('重复行列')
    expect(() =>
      normalizeTemplate({
        ...TEMPLATE_V1,
        cells: [
          { row: 1, col: 1, x: 0.1, y: 0.1 },
          { row: 1, col: 2, x: 0.1, y: 0.1 },
        ],
      }),
    ).toThrow('重复坐标')
    expect(() =>
      normalizeTemplate({ ...TEMPLATE_V1, cells: [{ row: 10, col: 1, x: 0.1, y: 0.1 }] }),
    ).toThrow('超出网格')
    expect(() =>
      normalizeTemplate({ ...TEMPLATE_V1, cells: [{ row: 1, col: 1, x: 1.2, y: 0.1 }] }),
    ).toThrow('归一化')
    expect(() =>
      normalizeTemplate({ ...TEMPLATE_V1, cells: [{ row: 1, col: 1, x: Number.NaN, y: 0.1 }] }),
    ).toThrow('坐标无效')
    expect(() =>
      normalizeTemplate({ ...TEMPLATE_V1, cells: [{ row: 1, col: 0, x: 0.1, y: 0.1 }] }),
    ).toThrow('正整数')
    expect(() => normalizeTemplate({ ...TEMPLATE_V1, cells: ['bad'] })).toThrow('必须是对象')
  })

  it('坐标按 6 位小数归一，-0 转为 0，非法数字报错', () => {
    expect(roundCoord(0.35330000001)).toBe(0.3533)
    expect(Object.is(roundCoord(-0.0000001), 0)).toBe(true)
    expect(coordinateKey(0.06, 0.1)).toBe('0.060000|0.100000')
    expect(() => roundCoord(Number.POSITIVE_INFINITY)).toThrow(LayoutMappingError)
  })

  it('邻接表仅沿横向连续真实座位与前后正对真实座位建边，不跨过道或缺失列', () => {
    const adjacency = buildAdjacency(TEMPLATE_V1)
    expect(adjacency.size).toBe(110)
    const horizontalEdges =
      [...adjacency.values()].reduce((sum, item) => sum + item.horizontal.length, 0) / 2
    const verticalEdges =
      [...adjacency.values()].reduce((sum, item) => sum + item.vertical.length, 0) / 2
    expect(horizontalEdges).toBe(87)
    expect(verticalEdges).toBe(96)
    const left = adjacency.get('2-4')!
    expect(left.horizontal).toEqual(['2-3'])
    expect(left.horizontal).not.toContain('2-6')
    expect(adjacency.get('6-11')!.horizontal).not.toContain('6-13')
    expect(adjacency.get('7-4')!.vertical).not.toContain('8-4')
    expect(adjacency.get('1-10')!.vertical).toEqual(['2-10'])
    expect(adjacency.get('2-10')!.vertical).toEqual(['1-10', '3-10'])
    expect(adjacency.get('9-16')!.vertical).toEqual(['8-16'])
  })

  it('偏好区域由行三等分与真实列块生成，曼哈顿距离与主区域判定稳定', () => {
    const zones = computeZoneModel(TEMPLATE_V1)
    expect(zones.rowBands).toEqual([
      { zone: 'FRONT', minRow: 1, maxRow: 3 },
      { zone: 'MIDDLE', minRow: 4, maxRow: 6 },
      { zone: 'BACK', minRow: 7, maxRow: 9 },
    ])
    expect(zones.definitions.FRONT_CENTER.center).toEqual({ row: 2, col: 8.5 })
    expect(zones.definitions.FRONT_LEFT.center).toEqual({ row: 2, col: 2.5 })
    expect(zones.definitions.BACK_RIGHT.center).toEqual({ row: 8, col: 14.5 })
    expect(zoneOfCell(zones, { row: 1, col: 6 })).toBe('FRONT_CENTER')
    expect(zoneOfCell(zones, { row: 6, col: 13 })).toBe('MIDDLE_RIGHT')
    expect(zoneOfCell(zones, { row: 7, col: 2 })).toBe('BACK_LEFT')
    expect(zoneOfCell(zones, { row: 9, col: 16 })).toBe('BACK_RIGHT')
    expect(zoneOfCell(zones, { row: 2, col: 5 })).toBeNull()
    const frontTrio = [
      { row: 2, col: 7 },
      { row: 2, col: 8 },
      { row: 2, col: 9 },
    ]
    expect(distanceForCells(frontTrio, 'FRONT_CENTER', zones)).toBe(2.5)
    expect(distanceForCells(frontTrio, 'ANY', zones)).toBe(0)
    expect(distanceForCells(frontTrio, 'BACK_RIGHT', zones)).toBe(37.5)
    expect(dominantZoneOf(frontTrio, zones)).toBe('FRONT_CENTER')
    expect(
      dominantZoneOf(
        [
          { row: 6, col: 13 },
          { row: 6, col: 14 },
          { row: 7, col: 14 },
        ],
        zones,
      ),
    ).toBe('MIDDLE_RIGHT')
  })

  it('computeZoneModel 处理两列块与缺失行带而不抛错', () => {
    const small = normalizeTemplate({
      roomId: 'X-1',
      layoutVersion: 1,
      source: 'TEST',
      gridRows: 2,
      gridCols: 4,
      cells: [
        { row: 1, col: 1, x: 0.1, y: 0.2 },
        { row: 2, col: 1, x: 0.1, y: 0.5 },
        { row: 1, col: 3, x: 0.6, y: 0.2 },
        { row: 2, col: 3, x: 0.6, y: 0.5 },
      ],
    })
    const zones = computeZoneModel(small)
    expect(zones.definitions.FRONT_LEFT.center.col).toBe(1)
    expect(zones.definitions.FRONT_RIGHT.center.col).toBe(3)
    expect(zones.colByColumn.get(1)).toBe('LEFT')
    expect(zones.colByColumn.get(3)).toBe('RIGHT')
    const fiveRows = normalizeTemplate({
      roomId: 'X-2',
      layoutVersion: 1,
      source: 'TEST',
      gridRows: 5,
      gridCols: 2,
      cells: [
        { row: 1, col: 1, x: 0.1, y: 0.1 },
        { row: 2, col: 1, x: 0.1, y: 0.3 },
        { row: 4, col: 1, x: 0.1, y: 0.7 },
        { row: 5, col: 1, x: 0.1, y: 0.9 },
      ],
    })
    expect(computeZoneModel(fiveRows).rowBands.length).toBeGreaterThanOrEqual(2)
  })

  it('合法快照按坐标一一绑定临时键并保留限制缺省为待核', () => {
    const { input } = stageSnapshot(TEMPLATE_V1, 'S0', { patch: { '2-7': { restricted: null } } })
    const board = bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, input.seats)
    expect(board.cells).toHaveLength(110)
    expect(eligibleSetOf(board).size).toBe(5)
    expect(isEligibleCell(board.byId.get('2-8')!)).toBe(true)
    expect(isEligibleCell(board.byId.get('2-7')!)).toBe(false)
    expect(board.byId.get('2-7')!.restricted).toBeUndefined()
    expect(pendingSeatCountOf(board)).toBe(1)
    expect(board.byId.get('2-7')!.seatKey).toBe(
      input.seats.find(seat => seat.x === 0.412 && seat.y === 0.2025)!.seatKey,
    )
  })

  it('坐标经 6 位小数归一后仍能准确绑定', () => {
    const { input } = stageSnapshot(TEMPLATE_V1, 'S0')
    const noisy = input.seats.map(seat => ({ ...seat, x: seat.x + 1e-9, y: seat.y - 1e-9 }))
    const board = bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, noisy)
    expect(board.cells).toHaveLength(110)
  })

  it('未知版本、人数不符、坐标重复、坐标不符与重复临时键都拒绝映射', () => {
    const { input } = stageSnapshot(TEMPLATE_V1, 'S0')
    expect(mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 99, input.seats))).toBe(
      'UNKNOWN_LAYOUT',
    )
    expect(
      mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, input.seats.slice(0, 109))),
    ).toBe('COUNT_MISMATCH')
    expect(
      mappingCode(() =>
        bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, [
          input.seats[0]!,
          { ...input.seats[0]!, seatKey: 'dup-key-coordinate' },
          ...input.seats.slice(2),
        ]),
      ),
    ).toBe('DUPLICATE_COORDINATE')
    const wrongCoord = input.seats.map((seat, index) =>
      index === 0 ? { ...seat, x: 0.999999 } : seat,
    )
    expect(mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, wrongCoord))).toBe(
      'COORDINATE_MISMATCH',
    )
    const dupKey = input.seats.map((seat, index) =>
      index === 1 ? { ...seat, seatKey: input.seats[0]!.seatKey } : seat,
    )
    expect(mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, dupKey))).toBe(
      'DUPLICATE_SEAT_KEY',
    )
    const badSeat = input.seats.map((seat, index) =>
      index === 0 ? { ...seat, seatKey: ' ' } : seat,
    )
    expect(mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, badSeat))).toBe(
      'INVALID_SEAT',
    )
    expect(mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, null as never))).toBe(
      'COUNT_MISMATCH',
    )
  })

  it('同名同容量不同布局不能互换：110 座 replay 布局绑定 v1 必须被拒绝', () => {
    const replayBuilt = buildSnapshot(TEMPLATE_REPLAY_FIXTURE, { stage: 'S0' })
    expect(
      mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, replayBuilt.input.seats)),
    ).toBe('COORDINATE_MISMATCH')
    const v2Built = buildSnapshot(TEMPLATE_V2, { stage: 'S0' })
    expect(
      mappingCode(() => bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, v2Built.input.seats)),
    ).toBe('COUNT_MISMATCH')
    const mappedV2 = bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 2, v2Built.input.seats)
    expect(mappedV2.cells).toHaveLength(106)
  })

  it('未知显示状态按暂未确认处理，空快照最低限校验', () => {
    const { input } = stageSnapshot(TEMPLATE_V1, 'S0')
    const mutated = input.seats.map((seat, index) =>
      index === 0 ? { ...seat, displayState: 'BROKEN' as never, restricted: false } : seat,
    )
    const board = bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, mutated)
    expect(board.byId.get('1-6')!.displayState).toBe('UNCONFIRMED')
    expect(cellIdOf(1, 6)).toBe('1-6')
    expect(iso(NOW)).toBe('2026-12-28T02:00:00.000Z')
  })
})

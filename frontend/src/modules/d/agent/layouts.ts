import {
  COL_ZONES,
  ROW_ZONES,
  ZONE_IDS,
  LayoutMappingError,
  zoneIdOf,
  zoneLabel,
  type AdjacentCells,
  type BoundCell,
  type ColZone,
  type ConcreteZoneId,
  type DisplayState,
  type LayoutTemplate,
  type PlanBoard,
  type RowZone,
  type SnapshotSeat,
  type TemplateCell,
  type ZoneDefinition,
  type ZoneId,
  type ZoneModel,
} from './types'

export { LayoutMappingError, zoneLabel } from './types'

const DISPLAY_STATES: ReadonlyArray<DisplayState> = [
  'FREE',
  'OCCUPIED',
  'RESERVED_BY_ITEM',
  'UNCONFIRMED',
]

export function roundCoord(value: number): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    throw new LayoutMappingError('INVALID_SEAT', '座位坐标不是有效数字，无法建立连座映射')
  }
  const rounded = Math.round(value * 1_000_000) / 1_000_000
  return rounded === 0 ? 0 : rounded
}

export function coordinateKey(x: number, y: number): string {
  return `${roundCoord(x).toFixed(6)}|${roundCoord(y).toFixed(6)}`
}

export function cellIdOf(row: number, col: number): string {
  return `${row}-${col}`
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function isPositiveInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value > 0
}

export function normalizeTemplate(raw: unknown): LayoutTemplate {
  if (!isRecord(raw)) throw new Error('布局模板必须是对象')
  const roomId = typeof raw.roomId === 'string' ? raw.roomId.trim() : ''
  if (!roomId) throw new Error('布局模板缺少 roomId')
  if (!isPositiveInt(raw.layoutVersion)) throw new Error('布局模板 layoutVersion 必须是正整数')
  if (!isPositiveInt(raw.gridRows) || !isPositiveInt(raw.gridCols)) {
    throw new Error('布局模板行列数必须是正整数')
  }
  if (!Array.isArray(raw.cells) || raw.cells.length === 0) {
    throw new Error('布局模板缺少座位坐标')
  }
  const seenRC = new Set<string>()
  const seenXY = new Set<string>()
  const cells: TemplateCell[] = []
  for (const item of raw.cells) {
    if (!isRecord(item)) throw new Error('布局模板座位项必须是对象')
    const { row, col, x, y } = item
    if (!isPositiveInt(row) || !isPositiveInt(col)) throw new Error('布局模板行列必须为正整数')
    if (row > raw.gridRows || col > raw.gridCols) throw new Error('布局模板座位超出网格范围')
    if (
      typeof x !== 'number' ||
      typeof y !== 'number' ||
      !Number.isFinite(x) ||
      !Number.isFinite(y)
    ) {
      throw new Error('布局模板坐标无效')
    }
    if (x < 0 || x > 1 || y < 0 || y > 1) throw new Error('布局模板坐标应归一化到 0～1')
    const rc = cellIdOf(row, col)
    if (seenRC.has(rc)) throw new Error(`布局模板存在重复行列：${rc}`)
    seenRC.add(rc)
    const coord = coordinateKey(x, y)
    if (seenXY.has(coord)) throw new Error('布局模板存在重复坐标')
    seenXY.add(coord)
    cells.push({ id: rc, row, col, x: roundCoord(x), y: roundCoord(y) })
  }
  cells.sort(compareCellsRowMajor)
  return {
    roomId,
    layoutVersion: raw.layoutVersion,
    source: typeof raw.source === 'string' ? raw.source : 'UNKNOWN',
    gridRows: raw.gridRows,
    gridCols: raw.gridCols,
    changeSummary: typeof raw.changeSummary === 'string' ? raw.changeSummary : undefined,
    cells,
  }
}

export function compareCellsRowMajor(
  a: Pick<TemplateCell, 'row' | 'col'>,
  b: Pick<TemplateCell, 'row' | 'col'>,
): number {
  return a.row - b.row || a.col - b.col
}

export function compareCellListsRowMajor(
  a: ReadonlyArray<TemplateCell>,
  b: ReadonlyArray<TemplateCell>,
): number {
  const length = Math.min(a.length, b.length)
  for (let index = 0; index < length; index += 1) {
    const order = compareCellsRowMajor(a[index]!, b[index]!)
    if (order !== 0) return order
  }
  return a.length - b.length
}

export function buildAdjacency(template: LayoutTemplate): Map<string, AdjacentCells> {
  const byId = new Map(template.cells.map(cell => [cell.id, cell]))
  const adjacency = new Map<string, AdjacentCells>()
  for (const cell of template.cells) {
    adjacency.set(cell.id, { horizontal: [], vertical: [] })
  }
  for (const cell of template.cells) {
    const right = byId.get(cellIdOf(cell.row, cell.col + 1))
    if (right) {
      adjacency.get(cell.id)!.horizontal.push(right.id)
      adjacency.get(right.id)!.horizontal.push(cell.id)
    }
    const front = byId.get(cellIdOf(cell.row + 1, cell.col))
    if (front) {
      adjacency.get(cell.id)!.vertical.push(front.id)
      adjacency.get(front.id)!.vertical.push(cell.id)
    }
  }
  for (const neighbors of adjacency.values()) {
    const byIdOrder = (id: string) => byId.get(id)!
    neighbors.horizontal.sort((a, b) => compareCellsRowMajor(byIdOrder(a), byIdOrder(b)))
    neighbors.vertical.sort((a, b) => compareCellsRowMajor(byIdOrder(a), byIdOrder(b)))
  }
  return adjacency
}

export function computeZoneModel(template: LayoutTemplate): ZoneModel {
  const third = (value: number) => Math.max(1, Math.round(value / 3))
  const frontMax = Math.min(template.gridRows, third(template.gridRows))
  const middleMax = Math.min(
    template.gridRows,
    Math.max(frontMax, template.gridRows - third(template.gridRows)),
  )
  const rawBands: Array<{ zone: RowZone; minRow: number; maxRow: number }> = [
    { zone: 'FRONT', minRow: 1, maxRow: frontMax },
    { zone: 'MIDDLE', minRow: frontMax + 1, maxRow: middleMax },
    { zone: 'BACK', minRow: middleMax + 1, maxRow: template.gridRows },
  ]
  const bands = rawBands.filter(band => band.minRow <= band.maxRow)
  if (bands.length === 3) {
    // 9 行布局通常得到 1–3 / 4–6 / 7–9；如果取整后中间带为空，则按实际行三等分。
    const distinctRows = [...new Set(template.cells.map(cell => cell.row))].sort((a, b) => a - b)
    const cut1 = distinctRows[Math.floor((distinctRows.length - 1) / 3)] ?? 1
    const cut2 = distinctRows[Math.floor(((distinctRows.length - 1) * 2) / 3)] ?? cut1
    if (cut1 === cut2) {
      bands[0] = { zone: 'FRONT', minRow: bands[0]!.minRow, maxRow: cut1 }
      bands[1] = { zone: 'MIDDLE', minRow: cut1 + 1, maxRow: Math.min(template.gridRows, cut1 + 1) }
      bands[2] = { zone: 'BACK', minRow: bands[1].maxRow + 1, maxRow: template.gridRows }
    }
  }

  const populatedCols = [...new Set(template.cells.map(cell => cell.col))].sort((a, b) => a - b)
  const rawBlocks: Array<{ minCol: number; maxCol: number }> = []
  for (const col of populatedCols) {
    const last = rawBlocks[rawBlocks.length - 1]
    if (last && col === last.maxCol + 1) last.maxCol = col
    else rawBlocks.push({ minCol: col, maxCol: col })
  }
  const colBlocks: Array<{ zone: ColZone; minCol: number; maxCol: number }> = rawBlocks.map(
    (block, index) => {
      let zone: ColZone = 'CENTER'
      if (rawBlocks.length >= 3) {
        zone = index === 0 ? 'LEFT' : index === rawBlocks.length - 1 ? 'RIGHT' : 'CENTER'
      } else if (rawBlocks.length === 2) {
        zone = index === 0 ? 'LEFT' : 'RIGHT'
      }
      return { zone, ...block }
    },
  )
  const colByColumn = new Map<number, ColZone>()
  for (const block of colBlocks) {
    for (let col = block.minCol; col <= block.maxCol; col += 1) colByColumn.set(col, block.zone)
  }

  const colCenters: Record<ColZone, number> = {
    LEFT: (1 + template.gridCols / 3) / 2,
    CENTER: (template.gridCols + 1) / 2,
    RIGHT: (template.gridCols * (2 / 3) + 1 + template.gridCols) / 2,
  }
  for (const { zone } of COL_ZONES) {
    const block = colBlocks.find(item => item.zone === zone)
    if (block) colCenters[zone] = (block.minCol + block.maxCol) / 2
  }

  const definitions = {} as Record<ConcreteZoneId, ZoneDefinition>
  for (const { zone: rowZone } of ROW_ZONES) {
    const band = bands.find(item => item.zone === rowZone)
    const rowCenter = band ? (band.minRow + band.maxRow) / 2 : (template.gridRows + 1) / 2
    for (const { zone: colZone } of COL_ZONES) {
      const id = zoneIdOf(rowZone, colZone)
      definitions[id] = {
        id,
        rowZone,
        colZone,
        label: zoneLabel(id),
        center: { row: rowCenter, col: colCenters[colZone] },
      }
    }
  }
  return { rowBands: bands, colBlocks, colByColumn, definitions }
}

export function zoneOfCell(
  zones: ZoneModel,
  cell: Pick<TemplateCell, 'row' | 'col'>,
): ConcreteZoneId | null {
  const band = zones.rowBands.find(item => cell.row >= item.minRow && cell.row <= item.maxRow)
  const colZone = zones.colByColumn.get(cell.col)
  if (!band || !colZone) return null
  return zoneIdOf(band.zone, colZone)
}

export function distanceForCells(
  cells: ReadonlyArray<Pick<TemplateCell, 'row' | 'col'>>,
  preferenceZone: ZoneId,
  zones: ZoneModel,
): number {
  if (preferenceZone === 'ANY') return 0
  const center = zones.definitions[preferenceZone].center
  const total = cells.reduce(
    (sum, cell) => sum + Math.abs(cell.row - center.row) + Math.abs(cell.col - center.col),
    0,
  )
  return Math.round(total * 10_000) / 10_000
}

export function dominantZoneOf(
  cells: ReadonlyArray<Pick<TemplateCell, 'row' | 'col'>>,
  zones: ZoneModel,
): ConcreteZoneId {
  const counts = new Map<ConcreteZoneId, number>()
  const ordered = [...cells].sort(compareCellsRowMajor)
  let best: ConcreteZoneId = ZONE_IDS[0]!
  let bestCount = 0
  for (const cell of ordered) {
    const zone = zoneOfCell(zones, cell)
    if (!zone) continue
    const count = (counts.get(zone) ?? 0) + 1
    counts.set(zone, count)
    if (count > bestCount) {
      best = zone
      bestCount = count
    }
  }
  return best
}

export function uniqueZonesOf(
  cells: ReadonlyArray<Pick<TemplateCell, 'row' | 'col'>>,
  zones: ZoneModel,
): ConcreteZoneId[] {
  const found = new Set<ConcreteZoneId>()
  for (const cell of cells) {
    const zone = zoneOfCell(zones, cell)
    if (zone) found.add(zone)
  }
  return ZONE_IDS.filter(zone => found.has(zone))
}

export function normalizeDisplayState(value: unknown): DisplayState {
  return (DISPLAY_STATES as readonly unknown[]).includes(value)
    ? (value as DisplayState)
    : 'UNCONFIRMED'
}

export function bindSnapshot(
  templates: ReadonlyArray<LayoutTemplate>,
  roomId: string,
  layoutVersion: number,
  seats: ReadonlyArray<
    | SnapshotSeat
    | { seatKey: string; x: number; y: number; displayState: string; restricted?: boolean }
  >,
): PlanBoard {
  const template = templates.find(
    item => item.roomId === roomId && item.layoutVersion === layoutVersion,
  )
  if (!template) {
    throw new LayoutMappingError(
      'UNKNOWN_LAYOUT',
      `当前布局版本（v${layoutVersion}）尚未校准连座关系，无法确认相邻座位`,
    )
  }
  if (!Array.isArray(seats)) {
    throw new LayoutMappingError('COUNT_MISMATCH', '座位快照格式异常，无法确认连座关系')
  }
  if (seats.length !== template.cells.length) {
    throw new LayoutMappingError(
      'COUNT_MISMATCH',
      `快照包含 ${seats.length} 个座位，与已校准布局（${template.cells.length} 座）不一致`,
    )
  }
  const byCoord = new Map<string, TemplateCell>()
  for (const cell of template.cells) byCoord.set(coordinateKey(cell.x, cell.y), cell)
  const seenCoords = new Set<string>()
  const seenKeys = new Set<string>()
  const bound: BoundCell[] = []
  for (const seat of seats) {
    if (!seat || typeof seat.seatKey !== 'string' || !seat.seatKey.trim()) {
      throw new LayoutMappingError('INVALID_SEAT', '座位快照存在无效临时键')
    }
    if (seenKeys.has(seat.seatKey)) {
      throw new LayoutMappingError('DUPLICATE_SEAT_KEY', '座位快照存在重复临时键')
    }
    seenKeys.add(seat.seatKey)
    const key = coordinateKey(seat.x, seat.y)
    if (seenCoords.has(key)) {
      throw new LayoutMappingError('DUPLICATE_COORDINATE', '座位快照存在重复坐标，无法一对一映射')
    }
    seenCoords.add(key)
    const cell = byCoord.get(key)
    if (!cell) {
      throw new LayoutMappingError(
        'COORDINATE_MISMATCH',
        '座位坐标集合与已校准布局不一致，无法确认邻接关系',
      )
    }
    bound.push({
      cell,
      seatKey: seat.seatKey,
      displayState: normalizeDisplayState(seat.displayState),
      restricted: typeof seat.restricted === 'boolean' ? seat.restricted : undefined,
    })
  }
  if (bound.length !== template.cells.length || seenCoords.size !== byCoord.size) {
    throw new LayoutMappingError(
      'COORDINATE_MISMATCH',
      '座位坐标集合与已校准布局不一致，无法确认邻接关系',
    )
  }
  bound.sort((a, b) => compareCellsRowMajor(a.cell, b.cell))
  return {
    template,
    cells: bound,
    byId: new Map(bound.map(item => [item.cell.id, item])),
    adjacency: buildAdjacency(template),
    zones: computeZoneModel(template),
  }
}

export function isEligibleCell(bound: Pick<BoundCell, 'displayState' | 'restricted'>): boolean {
  return bound.displayState === 'FREE' && bound.restricted === false
}

export function eligibleSetOf(board: PlanBoard): Set<string> {
  const set = new Set<string>()
  for (const cell of board.cells) {
    if (isEligibleCell(cell)) set.add(cell.cell.id)
  }
  return set
}

export function pendingSeatCountOf(board: PlanBoard): number {
  let count = 0
  for (const bound of board.cells) {
    if (
      bound.displayState === 'UNCONFIRMED' ||
      (bound.displayState === 'FREE' && typeof bound.restricted !== 'boolean')
    ) {
      count += 1
    }
  }
  return count
}

export function mappingErrorText(error: unknown): string {
  if (error instanceof LayoutMappingError) return error.message
  return '座位数据校验异常，无法确认连座关系'
}

export function parseTimestamp(value: string | null | undefined): number | null {
  if (!value) return null
  const parsed = Date.parse(value)
  return Number.isFinite(parsed) ? parsed : null
}

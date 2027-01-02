import type {
  FacilityConfig,
  GuideBoard,
  GuideSeat,
  PowerCorrectionKind,
  PowerPointStatus,
  PowerPointView,
  PowerRelationKind,
  PowerSeatRelation,
  PowerSide,
} from './types'

const b204RearWall: FacilityConfig = {
  roomId: 'B2-B204',
  layoutVersion: 1,
  templateSource: 'VERIFIED_FIXTURE',
  orientation: 'FRONT_TOP',
  status: 'COMMON_UNVERIFIED',
  sourceNote: '演示配置：按学生描述的教室常见布置录入，插座实际位置、空闲与通电状态均待现场确认。',
  wall: 'BACK',
  rowZone: 'BACK',
  colZone: 'CENTER',
  points: [
    { id: 'b204-v1-back-center-left', side: 'LEFT', label: '中间座区后墙左端', shortLabel: '左端' },
    { id: 'b204-v1-back-center-right', side: 'RIGHT', label: '中间座区后墙右端', shortLabel: '右端' },
  ],
}

export const FACILITY_CONFIGS: ReadonlyArray<FacilityConfig> = [
  b204RearWall,
  { ...b204RearWall, templateSource: 'B_L08_SHOWCASE' },
]

export function powerStatusLabel(status: PowerPointStatus): string {
  switch (status) {
    case 'VERIFIED': return '已核对位置'
    case 'COMMON_UNVERIFIED': return '常见位置，待现场确认'
    default: return '未提供'
  }
}

export function powerCorrectionLabel(kind: PowerCorrectionKind | null): string | null {
  switch (kind) {
    case 'IN_USE': return '现场有人在用，本轮避开此点'
    case 'CABLE_SHORT': return '线够不到，本轮避开此座与该点配对'
    case 'NO_POWER': return '现场没有可用电源，本轮暂停此点'
    case 'MISSING': return '实际这里没有插座，本轮暂停此点'
    default: return null
  }
}

export interface ResolvedPowerMap {
  available: boolean
  reason: string
  status: PowerPointStatus
  sourceNote: string
  config: FacilityConfig | null
  points: Array<{
    id: string
    side: Exclude<PowerSide, 'ANY'>
    label: string
    shortLabel: string
    row: number
    col: number
    frontCellId: string
    frontSeatKey: string
    nearCellIds: string[]
    nearSeatKeys: string[]
    x: number
    y: number
  }>
  relations: Map<string, PowerSeatRelation>
}

const NO_POWER_NOTE = '该教室暂无插座位置资料；保留普通选座，不按全图边缘、普通图三等分、教室名或总座数猜测。'

function emptyMap(reason: string, sourceNote = ''): ResolvedPowerMap {
  return {
    available: false,
    reason,
    status: 'NOT_PROVIDED',
    sourceNote,
    config: null,
    points: [],
    relations: new Map(),
  }
}

/**
 * 插座参考点解析：仅对已配置、布局版本匹配且模板完整坐标匹配的地图生效。
 * 位置固定在后墙参考座位（中间座区最末一排的左右端），不随空位或四态移动。
 */
export function resolvePowerMap(board: GuideBoard | null, configs: ReadonlyArray<FacilityConfig> = FACILITY_CONFIGS): ResolvedPowerMap {
  if (!board) return emptyMap('等待有效座位数据后再解析插座位置')
  if (!board.trustedAdjacency) {
    return emptyMap(NO_POWER_NOTE)
  }
  const config = configs.find((item) =>
    item.roomId === board.roomId && item.layoutVersion === board.layoutVersion &&
    item.templateSource === board.templateSource,
  )
  if (!config) {
    return emptyMap(NO_POWER_NOTE)
  }
  if (config.orientation !== 'FRONT_TOP') {
    return emptyMap('插座配置朝向未核对，无法确定后墙方向')
  }
  const centerBlocks = board.zones.colBlocks.filter((block) => block.zone === config.colZone)
  if (centerBlocks.length !== 1) {
    return emptyMap(centerBlocks.length === 0 ? '当前地图未识别中间座区' : '当前地图存在多个中间座区，无法唯一确定插座位置')
  }
  const block = centerBlocks[0]!
  const inBlock = board.cells.filter((cell) => cell.col >= block.minCol && cell.col <= block.maxCol)
  if (inBlock.length === 0) return emptyMap('中间座区没有可用座位数据，无法解析插座位置')
  const lastRow = Math.max(...inBlock.map((cell) => cell.row))
  const endRow = inBlock.filter((cell) => cell.row === lastRow).sort((a, b) => a.col - b.col || a.row - b.row)
  const leftSeat = endRow[0]
  const rightSeat = endRow[endRow.length - 1]
  if (!leftSeat || !rightSeat) return emptyMap('中间座区最末一排缺少参考座位')
  const points: ResolvedPowerMap['points'] = []
  const byId = new Map<string, GuideSeat>()
  for (const cell of board.cells) byId.set(cell.id, cell)
  const cellIdSet = new Set(board.cells.map((cell) => cell.id))

  for (const point of config.points) {
    const front = point.side === 'LEFT' ? leftSeat : rightSeat
    const inwardCol = point.side === 'LEFT' ? front.col + 1 : front.col - 1
    const inward = inwardCol >= block.minCol && inwardCol <= block.maxCol
      ? endRow.find((cell) => cell.col === inwardCol)
      : undefined
    const nearCellIds = inward ? [inward.id] : []
    if (points.some((item) => item.id === point.id)) continue
    // 单列只产生同一端点时按座位去重：同一端席不会生成两个不同点位。
    if (points.some((item) => item.frontCellId === front.id)) continue
    points.push({
      id: point.id,
      side: point.side,
      label: point.label,
      shortLabel: point.shortLabel,
      row: front.row,
      col: front.col,
      frontCellId: front.id,
      frontSeatKey: front.seatKey,
      nearCellIds: nearCellIds.filter((id) => cellIdSet.has(id)),
      nearSeatKeys: nearCellIds.filter((id) => cellIdSet.has(id)).map((id) => board.byId.get(id)!.seatKey),
      x: front.x,
      y: front.y,
    })
  }
  if (points.length === 0) return emptyMap(NO_POWER_NOTE)

  const relations = new Map<string, PowerSeatRelation>()
  const makeRelation = (relation: PowerRelationKind, point: ResolvedPowerMap['points'][number] | null): PowerSeatRelation => {
    if (!point) return { relation: 'none', pointId: null, pointSide: null, label: '不在插座参考位置', sourceNote: config.sourceNote }
    if (relation === 'tight') {
      return {
        relation: 'tight', pointId: point.id, pointSide: point.side,
        label: `紧靠${point.label}（参考位置正前方）`,
        sourceNote: config.sourceNote,
      }
    }
    if (relation === 'near') {
      return {
        relation: 'near', pointId: point.id, pointSide: point.side,
        label: `附近·${point.label}向里相邻一席（不保证距离或线长）`,
        sourceNote: config.sourceNote,
      }
    }
    return { relation: 'none', pointId: null, pointSide: null, label: '不在插座参考位置', sourceNote: config.sourceNote }
  }
  for (const cell of board.cells) {
    const tight = points.find((point) => point.frontCellId === cell.id) ?? null
    if (tight) {
      relations.set(cell.id, makeRelation('tight', tight))
      continue
    }
    const near = points.find((point) => point.nearCellIds.includes(cell.id)) ?? null
    relations.set(cell.id, makeRelation(near ? 'near' : 'none', near))
  }
  void byId
  return {
    available: true,
    reason: '',
    status: config.status,
    sourceNote: config.sourceNote,
    config,
    points,
    relations,
  }
}

export function powerPointViews(
  map: ResolvedPowerMap,
  board: GuideBoard | null,
  corrections: ReadonlyMap<string, { kind: PowerCorrectionKind; cellId?: string }>,
  sideFilter: PowerSide = 'ANY',
): PowerPointView[] {
  if (!map.available || !board) return []
  const stateText = (cell: GuideSeat | undefined): string => {
    if (!cell) return '参考座位不在当前页面'
    if (cell.displayState === 'OCCUPIED') return '参考座位当前有人'
    if (cell.displayState === 'RESERVED_BY_ITEM') return '参考座位当前有物品'
    if (cell.displayState === 'UNCONFIRMED') return '参考座位状态待确认'
    if (cell.displayState === 'FREE' && cell.restricted === true) return '参考座位被暂停推荐'
    if (cell.displayState === 'FREE' && cell.restricted === undefined) return '参考座位限制待确认'
    return '参考座位当前空置（不代表插孔空闲或有电）'
  }
  return map.points.map((point) => {
    const correction = corrections.get(point.id)
    const active = (sideFilter === 'ANY' || sideFilter === point.side) && !correction
    const front = board.byId.get(point.frontCellId)
    return {
      id: point.id,
      side: point.side,
      label: point.label,
      shortLabel: point.shortLabel,
      row: point.row,
      col: point.col,
      frontCellId: point.frontCellId,
      frontSeatKey: point.frontSeatKey,
      nearCellIds: point.nearCellIds,
      nearSeatKeys: point.nearSeatKeys,
      x: point.x,
      y: point.y,
      status: map.status,
      statusLabel: powerStatusLabel(map.status),
      sourceNote: map.sourceNote,
      fieldPending: map.status !== 'VERIFIED',
      active,
      correction: correction?.kind ?? null,
      correctionLabel: correction ? powerCorrectionLabel(correction.kind) : null,
      frontStateLabel: stateText(front),
    }
  })
}

export function powerSeatRelationText(map: ResolvedPowerMap, cellId: string | null): string {
  if (!map.available) return '该教室暂无插座位置资料'
  if (!cellId) return '未选中座位'
  return map.relations.get(cellId)?.label ?? '不在插座参考位置'
}

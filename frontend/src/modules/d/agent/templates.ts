import v1Raw from './templates/b204-v1.template.json'
import v2Raw from './templates/b204-v2.template.json'
import replayRaw from './templates/b204-replay110.template.json'
import { normalizeTemplate } from './layouts'
import type { LayoutTemplate } from './types'

export const TEMPLATE_V1: LayoutTemplate = normalizeTemplate(v1Raw)
export const TEMPLATE_V2: LayoutTemplate = normalizeTemplate(v2Raw)

// 仅用于离线反例测试与实验台对照，绝不注册到可规划模板列表。
export const TEMPLATE_REPLAY_FIXTURE: LayoutTemplate = normalizeTemplate(replayRaw)

export const PLANNER_TEMPLATES: ReadonlyArray<LayoutTemplate> = [TEMPLATE_V1, TEMPLATE_V2]

export function findPlannerTemplate(roomId: string, layoutVersion: number): LayoutTemplate | null {
  return (
    PLANNER_TEMPLATES.find(
      item => item.roomId === roomId && item.layoutVersion === layoutVersion,
    ) ?? null
  )
}

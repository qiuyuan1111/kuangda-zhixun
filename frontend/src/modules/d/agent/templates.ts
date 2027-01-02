import l08Raw from './templates/b204-l08-v1.template.json'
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

// 学生助手使用团队展示布局。旧版离线实验仍沿用原模板，回放样本不参与注册。
// L08 的坐标来自 deploy/local/layouts.json，位置集合与 B 的 remote/bindings.json 逐一核对。
export const GUIDE_TEMPLATES: ReadonlyArray<LayoutTemplate> = [
  normalizeTemplate(l08Raw),
  ...PLANNER_TEMPLATES,
]

export function findPlannerTemplate(roomId: string, layoutVersion: number): LayoutTemplate | null {
  return (
    PLANNER_TEMPLATES.find(
      item => item.roomId === roomId && item.layoutVersion === layoutVersion,
    ) ?? null
  )
}

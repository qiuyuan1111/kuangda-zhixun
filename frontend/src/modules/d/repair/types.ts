/**
 * 智能报修与动态换座（AG-04～AG-06）共享类型与领域常量。
 * 问题分类与工单状态严格对齐 IF-E-01 / IF-E-02 契约，不在前端创造额外字段。
 */

export const PROBLEM_TYPES = ['DAMAGED', 'FACILITY', 'STATE_MISMATCH'] as const
export type RepairProblemType = (typeof PROBLEM_TYPES)[number]

export const PROBLEM_TYPE_META: Record<
  RepairProblemType,
  { label: string; hint: string; placeholder: string }
> = {
  DAMAGED: {
    label: '座位损坏',
    hint: '椅背、椅面、桌板等损坏',
    placeholder: '例如：椅背断裂、椅面破损、桌板松动',
  },
  FACILITY: {
    label: '周边设施',
    hint: '插座、照明等设施异常',
    placeholder: '例如：插座不通电、照明灯不亮',
  },
  STATE_MISMATCH: {
    label: '图上与现场不符',
    hint: '图显空闲，但现场有人或物品',
    placeholder: '例如：座位图显示空闲，现场有人就座或放着书包',
  },
}

export function problemTypeLabel(type: RepairProblemType | null | undefined): string {
  return type ? PROBLEM_TYPE_META[type].label : '未分类'
}

export const TICKET_STATUSES = [
  'PENDING',
  'PROCESSING',
  'MANUAL_REVIEW',
  'REPAIRED',
  'CLOSED',
] as const
export type TicketStatus = (typeof TICKET_STATUSES)[number]

export const TICKET_STATUS_LABELS: Record<TicketStatus, string> = {
  PENDING: '待处理',
  PROCESSING: '处理中',
  MANUAL_REVIEW: '人工复核',
  REPAIRED: '已修复',
  CLOSED: '已关闭',
}

export function ticketStatusLabel(status: string | null | undefined): string {
  if (status && (TICKET_STATUSES as readonly string[]).includes(status)) {
    return TICKET_STATUS_LABELS[status as TicketStatus]
  }
  return '待核实'
}

export const MAX_REPAIR_DESCRIPTION_CHARS = 500
export const MAX_REPAIR_INPUT_CHARS = 500

export type RepairIntent =
  | 'EMPTY'
  | 'CREATE_DRAFT'
  | 'CLARIFY'
  | 'PREFERENCE_ONLY'
  | 'NO_REPAIR'

/** AG-04 语义解析统一输出；允许分类为空，不允许无事实补写描述。 */
export interface IssueUnderstanding {
  intent: RepairIntent
  type: RepairProblemType | null
  description: string
  keepPeers: boolean
  clarification: string | null
  suggestedTypes: RepairProblemType[]
}

export type AnalysisSource = 'RULE' | 'ADAPTER' | 'FALLBACK_RULE'

export interface AnalysisOutcome {
  understanding: IssueUnderstanding
  usedFallback: boolean
  notice: string | null
  source: AnalysisSource
}

export interface IssueParserAdapter {
  readonly name: string
  parse(sanitizedText: string): Promise<unknown>
}

/** IF-E-02 契约列表项，字段严格对齐 additionalProperties=false。 */
export interface MyFeedbackItem {
  ticketNo: string
  status: TicketStatus
  type: RepairProblemType
  description: string
  createdAt: string
  updatedAt: string
}

export interface MyFeedbackPage {
  items: MyFeedbackItem[]
  page: number
  pageSize: number
  total: number
}

export type SubmissionStatus = 'EDITING' | 'SIGNING' | 'SENDING' | 'ACCEPTED' | 'UNKNOWN' | 'FAILED'

export interface RepairBindingSnapshot {
  originalSeatKey: string
  originalCellId: string
  pageId: string
  layoutVersion: number
  roomId: string
  date: string
  slot: string
  requiresRebind: boolean
}

export interface BindingValidation {
  pageValid: boolean
  pageInvalidReason?: string
  eligible: boolean
  eligibilityReason?: string
}

export type BindingValidator = (binding: RepairBindingSnapshot) => BindingValidation

export interface IssueContextRequest {
  pageId: string
  roomId: string
  date: string
  slot: string
  layoutVersion: number
  seatKey: string
  idempotencyKey: string
}

export interface CreateFeedbackRequest {
  ctx: string
  type: RepairProblemType
  description: string
  idempotencyKey: string
}

export interface PendingTicketReceipt {
  ticketNo: string
  status: 'PENDING'
  createdAt: string
}

export interface MineQuery {
  page: number
  pageSize: number
  status?: TicketStatus
}

/** 报修流程仅依赖这三个契约调用；模型/网络细节封装在适配器内，便于替换与单测。 */
export interface RepairApiAdapter {
  issueContext(input: IssueContextRequest): Promise<{ ctx: string; expiresAt: string }>
  createFeedback(input: CreateFeedbackRequest): Promise<PendingTicketReceipt>
  fetchMine(query: MineQuery): Promise<MyFeedbackPage>
}

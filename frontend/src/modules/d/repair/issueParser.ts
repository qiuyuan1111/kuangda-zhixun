/**
 * AG-04 现场问题理解与草稿建议：可替换的纯函数/适配器。
 * 离线规则覆盖损坏、设施、状态不符、含糊追问、否定、仅换座/不上报与多故障冲突；
 * 模型适配器只接收脱敏文本并输出结构化结果，失败、超时或结构非法时回退本地规则。
 */

import { limitDescription, sanitizeIssueDescription } from './sanitize'
import {
  MAX_REPAIR_DESCRIPTION_CHARS,
  MAX_REPAIR_INPUT_CHARS,
  PROBLEM_TYPES,
  problemTypeLabel,
  type AnalysisOutcome,
  type IssueParserAdapter,
  type IssueUnderstanding,
  type RepairIntent,
  type RepairProblemType,
} from './types'

export const DEFAULT_ANALYZE_TIMEOUT_MS = 3000
export const RULE_ADAPTER_NAME = 'offline-rule-v1'

const INTENTS: ReadonlyArray<RepairIntent> = [
  'EMPTY',
  'CREATE_DRAFT',
  'CLARIFY',
  'PREFERENCE_ONLY',
  'NO_REPAIR',
]

const PEER_PATTERN =
  /(另外|其他|其余|同伴|朋友|同学|他们|两个人|两人|两位|二位).{0,10}(别动|不动|尽量别动|尽量不动|别挪|不要挪|保留|少挪)|尽量(?:保留|不动).{0,8}(同伴|朋友|同学|他们|位置|座位)|别让.{0,6}(另外|同伴|他们|朋友|同学).{0,6}挪|保留(?:同伴|朋友|同学|他们).{0,4}(位置|座位)?的角度?/
const PREFERENCE_PATTERN =
  /换一个|换座|换个位置|太靠前|太靠后|太偏|位置不好|位置不合适|不太合适|不喜欢|想坐得?靠前|想坐得?靠后|靠前一点|靠后一点/
const NO_REPORT_PATTERN =
  /别上报|不要上报|不用上报|暂不上报|先不上报|别报修|不要报修|不用报修|别反馈|不用反馈|不要反馈|不报修|不反馈/
const NEGATION_PATTERN =
  /没坏|没有坏|没破|没有破|没问题|没毛病|好好的|是好的|正常|能用|可以用|不用修|不需要修|没故障|没有故障/
const VAGUE_PATTERN = /用不了|不能用|没法用|有问题|不行|不好用|坏了|有故障|不太行/
const MAP_EMPTY_PATTERN =
  /(图上|座位图|地图|图片|显示|标着|标注|标的).{0,12}(空|空闲|没人|可用|绿色|没占)|(^|[，,\s])(空的|空着)/
const MAP_NOT_EMPTY_PATTERN =
  /(图上|座位图|地图|显示|标着|标注|标的).{0,8}(不是|并非|没有显示|不显示).{0,6}空/
const SCENE_PERSON_PATTERN =
  /(现场|实际|其实|到了|过去|进来|结果).{0,12}(有人|坐了人|坐人|坐着人|占着|被占)|有人坐|坐了人|坐了一个人|有人占/
const SCENE_ITEM_PATTERN =
  /(现场|实际|其实|上面|座位上|椅子上).{0,12}(放着|放了|有|摆着).{0,8}(书包|包|书|物品|东西|水杯|外套)|(放着|放了).{0,6}(书包|包|书|物品|东西|水杯|外套)|(有|放着|放了)(书包|物品|东西)/
const DAMAGE_PATTERN =
  /(椅背|靠背|椅面|座面|椅子|座椅|桌椅|桌板|桌面|凳子|凳面|扶手|螺丝).{0,8}(断|坏|破|裂|松|塌|掉|缺|摇晃|不平|不能坐|坐不了|没法坐|无法坐|损坏|故障)|(断|坏|破|裂|松|塌|损坏).{0,4}(椅|桌|凳)/
const FACILITY_PATTERN =
  /(插座|插口|电源|充电口|电灯|照明|灯管|灯|空调|风扇|窗户|窗帘|暖气|网口|网络|开关|门锁|投影|设备).{0,10}(坏|不通|没电|不亮|无反应|没反应|无法|不能|松|脱落|异常|故障|不好使|没风|不冷|不热|漏水|断电|不转|关不上|拉不动)|插座不通电|插座没电|插口松了|灯不亮|空调不制冷|空调不制热/
const ITEM_SUBJECT_PATTERN = /(书包|水杯|外套|书本|书|包|物品|东西)/

function emptyUnderstanding(intent: RepairIntent = 'CLARIFY'): IssueUnderstanding {
  return {
    intent,
    type: null,
    description: '',
    keepPeers: false,
    clarification: null,
    suggestedTypes: [],
  }
}

function cleanClause(clause: string): string {
  return clause
    .replace(
      /^(这里的|这个|这张|我们这的|我这边|这里|那边|旁边|现场|发现|刚刚|刚才|这处|此处)+/,
      '',
    )
    .replace(/(?:帮我|请|麻烦)?(?:报修|上报|反馈|维修|检修|修一下|处理一下).*$/, '')
    .replace(/[了的啊呀吧呢]+$/g, '')
    .trim()
}

function normalizeDamageClause(clause: string): string {
  const cleaned = cleanClause(clause)
  if (/椅背|靠背/.test(cleaned) && /断|裂/.test(cleaned)) return '椅背断裂'
  if (/椅背|靠背/.test(cleaned) && /坏|破|损/.test(cleaned)) return '椅背损坏'
  if (/椅面|座面/.test(cleaned) && /破|裂|断/.test(cleaned)) return '椅面破损'
  if (/椅面|座面/.test(cleaned) && /坏|损/.test(cleaned)) return '椅面损坏'
  if (/桌板|桌面/.test(cleaned) && /坏|破|裂|断/.test(cleaned)) return '桌板损坏'
  if (/扶手/.test(cleaned) && /松|坏|断/.test(cleaned)) return '扶手松动'
  if (/螺丝/.test(cleaned) && /松|掉|缺/.test(cleaned)) return '螺丝松动'
  if (/椅子|座椅/.test(cleaned)) return '座椅损坏'
  if (/桌椅|凳子/.test(cleaned)) return '桌椅损坏'
  return cleaned
}

function normalizeFacilityClause(clause: string): string {
  const cleaned = cleanClause(clause)
  if (/插座|插口|电源/.test(cleaned) && /不通电|没电|不通|无电/.test(cleaned)) return '插座不通电'
  if (/插座|插口|电源/.test(cleaned) && /松|脱落/.test(cleaned)) return '插座松动'
  if (/(灯管|电灯|照明|灯)/.test(cleaned) && /不亮|坏|闪|暗/.test(cleaned)) return '照明灯不亮'
  if (/空调/.test(cleaned) && /不冷|不制冷/.test(cleaned)) return '空调不制冷'
  if (/空调/.test(cleaned) && /不热|不制热/.test(cleaned)) return '空调不制热'
  if (/空调/.test(cleaned) && /坏|故障/.test(cleaned)) return '空调故障'
  if (/风扇/.test(cleaned) && /坏|不转|故障/.test(cleaned)) return '风扇故障'
  if (/(窗户|窗帘)/.test(cleaned)) return '窗户或窗帘异常'
  return cleaned
}

function joinFaultDescriptions(clauses: string[], suffix: string): string {
  const unique = [...new Set(clauses.filter(Boolean))]
  if (unique.length === 0) return ''
  return `${unique.join('；')}${suffix}`
}

/**
 * 纯规则解析（同步、确定性、不访问网络）。输出所有字段显式构造，
 * 描述仅取用户已表达的事实并做脱敏，不根据类别补写故障细节。
 */
export function parseIssueText(rawText: string): IssueUnderstanding {
  const safeText = typeof rawText === 'string' ? rawText : ''
  const text = safeText
    .replace(/\s+/g, ' ')
    .replace(/／/g, '/')
    .trim()
    .slice(0, MAX_REPAIR_INPUT_CHARS)
  if (!text) return emptyUnderstanding('EMPTY')

  const clauses = text
    .split(/[，,。；;！!？?\n\r/]+/)
    .map(item => item.trim())
    .filter(Boolean)

  let keepPeers = false
  let noReport = false
  let preferenceOnly = false
  let negatedFurniture = false
  let negatedFacility = false
  const damageClauses: string[] = []
  const facilityClauses: string[] = []
  const preferenceClauses: string[] = []

  for (const clause of clauses) {
    let faultClause = clause
    if (PEER_PATTERN.test(clause)) {
      keepPeers = true
      faultClause = faultClause.replace(PEER_PATTERN, ' ')
    }
    if (NO_REPORT_PATTERN.test(clause)) noReport = true
    if (PREFERENCE_PATTERN.test(clause)) {
      preferenceOnly = true
      preferenceClauses.push(clause)
      faultClause = faultClause.replace(PREFERENCE_PATTERN, ' ')
    }
    faultClause = faultClause.trim()
    if (!faultClause) continue

    const negated = NEGATION_PATTERN.test(faultClause)
    if (negated) {
      if (/椅|桌|凳|座/.test(faultClause)) negatedFurniture = true
      if (/插座|灯|空调|风扇|设施|电|窗|门/.test(faultClause)) negatedFacility = true
      continue
    }
    if (DAMAGE_PATTERN.test(faultClause)) damageClauses.push(normalizeDamageClause(faultClause))
    if (FACILITY_PATTERN.test(faultClause))
      facilityClauses.push(normalizeFacilityClause(faultClause))
  }

  const mapEmpty =
    (MAP_EMPTY_PATTERN.test(text) && !MAP_NOT_EMPTY_PATTERN.test(text)) ||
    /(^|[，,\s])空的([，,\s]|$)/.test(text) ||
    /图上是空的/.test(text)
  const scenePerson = SCENE_PERSON_PATTERN.test(text)
  const sceneItem = SCENE_ITEM_PATTERN.test(text)
  const stateMismatch = mapEmpty && (scenePerson || sceneItem)

  let stateDescription = ''
  if (stateMismatch) {
    const parts: string[] = ['座位图显示空闲']
    const item = ITEM_SUBJECT_PATTERN.exec(text)?.[1]
    const itemText = item && !['包', '书', '物品', '东西'].includes(item) ? `（${item}）` : ''
    if (scenePerson && sceneItem) {
      parts.push('现场有人就座', `放置了物品${itemText}`)
    } else if (scenePerson) {
      parts.push('现场有人就座')
    } else {
      parts.push(`现场放置了物品${itemText}`)
    }
    stateDescription = parts.join('，')
  }

  const hasDamage = damageClauses.length > 0
  const hasFacility = facilityClauses.length > 0
  const categories: RepairProblemType[] = []
  if (hasDamage) categories.push('DAMAGED')
  if (hasFacility) categories.push('FACILITY')
  if (stateMismatch) categories.push('STATE_MISMATCH')

  const contradiction = (negatedFurniture && hasDamage) || (negatedFacility && hasFacility)
  if (contradiction) {
    return {
      intent: 'CLARIFY',
      type: null,
      description: '',
      keepPeers,
      clarification:
        '描述中同时出现“没坏/正常”和故障描述，请核对事实后选择当前要上报的一件事，或只换座。',
      suggestedTypes: categories,
    }
  }

  if (categories.length > 1) {
    return {
      intent: 'CLARIFY',
      type: null,
      description: '',
      keepPeers,
      clarification: `你同时提到了${categories.map(item => `“${problemTypeLabel(item)}”`).join('和')}，请选择当前要上报的一件事。`,
      suggestedTypes: categories,
    }
  }

  if (noReport) {
    return { ...emptyUnderstanding('NO_REPAIR'), keepPeers }
  }

  if (categories.length === 1) {
    const type = categories[0]!
    let description = ''
    if (type === 'DAMAGED') description = joinFaultDescriptions(damageClauses, '，请检修')
    else if (type === 'FACILITY') description = joinFaultDescriptions(facilityClauses, '，请检修')
    else description = stateDescription
    description = limitDescription(
      sanitizeIssueDescription(description),
      MAX_REPAIR_DESCRIPTION_CHARS,
    )
    if (!description) {
      return {
        intent: 'CLARIFY',
        type: null,
        description: '',
        keepPeers,
        clarification: '描述里没有可上报的具体事实，请补充现场情况或手动选择分类。',
        suggestedTypes: [type],
      }
    }
    return {
      intent: 'CREATE_DRAFT',
      type,
      description,
      keepPeers,
      clarification: null,
      suggestedTypes: [type],
    }
  }

  if (preferenceOnly || preferenceClauses.length > 0) {
    return { ...emptyUnderstanding('PREFERENCE_ONLY'), keepPeers }
  }

  if (negatedFurniture || negatedFacility) {
    return { ...emptyUnderstanding('NO_REPAIR'), keepPeers }
  }

  if (VAGUE_PATTERN.test(text)) {
    return {
      intent: 'CLARIFY',
      type: null,
      description: '',
      keepPeers,
      clarification: '是桌椅坏了、周边设施有问题，还是图上与现场不符？',
      suggestedTypes: [...PROBLEM_TYPES],
    }
  }

  return {
    intent: 'CLARIFY',
    type: null,
    description: '',
    keepPeers,
    clarification: '请补充具体是桌椅损坏、周边设施异常，还是图上与现场不符。',
    suggestedTypes: [...PROBLEM_TYPES],
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function isProblemType(value: unknown): value is RepairProblemType {
  return typeof value === 'string' && (PROBLEM_TYPES as readonly string[]).includes(value)
}

function isIntent(value: unknown): value is RepairIntent {
  return typeof value === 'string' && (INTENTS as readonly string[]).includes(value)
}

/** 对适配器/模型输出做白名单结构校验与业务一致性校验；非法返回 null。 */
export function validateIssueUnderstanding(raw: unknown): IssueUnderstanding | null {
  if (!isRecord(raw)) return null
  const allowedKeys = new Set([
    'intent',
    'type',
    'description',
    'keepPeers',
    'clarification',
    'suggestedTypes',
  ])
  if (Object.keys(raw).some(key => !allowedKeys.has(key))) return null
  const { intent, type, description, keepPeers, clarification } = raw
  if (!isIntent(intent)) return null
  if (type !== null && !isProblemType(type)) return null
  if (typeof description !== 'string') return null
  if (typeof keepPeers !== 'boolean') return null
  if (clarification !== null && typeof clarification !== 'string') return null
  let suggestedTypes: RepairProblemType[] = []
  if (raw.suggestedTypes !== undefined) {
    if (!Array.isArray(raw.suggestedTypes) || !raw.suggestedTypes.every(isProblemType)) return null
    suggestedTypes = [...new Set(raw.suggestedTypes as RepairProblemType[])]
  }
  const cleanDescription = limitDescription(
    sanitizeIssueDescription(description),
    MAX_REPAIR_DESCRIPTION_CHARS,
  )
  const cleanClarification =
    typeof clarification === 'string' ? clarification.trim().slice(0, 200) : null

  if (intent === 'CREATE_DRAFT') {
    if (!type || cleanDescription.length === 0) return null
    if (cleanClarification) return null
    return {
      intent,
      type,
      description: cleanDescription,
      keepPeers,
      clarification: null,
      suggestedTypes: suggestedTypes.length > 0 ? suggestedTypes : [type],
    }
  }
  if (type !== null) return null
  if (intent === 'CLARIFY' && !cleanClarification) return null
  return {
    intent,
    type: null,
    description: '',
    keepPeers,
    clarification: cleanClarification || null,
    suggestedTypes,
  }
}

function withTimeout<T>(promise: Promise<T>, timeoutMs: number): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('语义解析超时')), timeoutMs)
    promise.then(
      value => {
        clearTimeout(timer)
        resolve(value)
      },
      (error: unknown) => {
        clearTimeout(timer)
        reject(error)
      },
    )
  })
}

export const ruleIssueAdapter: IssueParserAdapter = {
  name: RULE_ADAPTER_NAME,
  async parse(sanitizedText: string): Promise<IssueUnderstanding> {
    return parseIssueText(sanitizedText)
  },
}

export interface AnalyzeOptions {
  adapter?: IssueParserAdapter
  timeoutMs?: number
}

/**
 * 可替换语义整理入口：规则适配器直接返回本地结果；外部适配器仅接收脱敏文本，
 * 硬超时 3 秒，异常/超时/非法输出自动回退本地规则，不阻断手动填写。
 */
export async function analyzeIssueText(
  rawText: string,
  options: AnalyzeOptions = {},
): Promise<AnalysisOutcome> {
  const text = typeof rawText === 'string' ? rawText.trim() : ''
  if (!text) {
    return {
      understanding: parseIssueText(''),
      usedFallback: false,
      notice: null,
      source: 'RULE',
    }
  }
  const adapter = options.adapter ?? ruleIssueAdapter
  const timeoutMs =
    typeof options.timeoutMs === 'number' &&
    Number.isFinite(options.timeoutMs) &&
    options.timeoutMs > 0
      ? options.timeoutMs
      : DEFAULT_ANALYZE_TIMEOUT_MS
  if (adapter.name === RULE_ADAPTER_NAME && adapter === ruleIssueAdapter) {
    return {
      understanding: parseIssueText(text),
      usedFallback: false,
      notice: null,
      source: 'RULE',
    }
  }
  try {
    const sanitized = sanitizeIssueDescription(text)
    const raw = await withTimeout(
      Promise.resolve().then(() => adapter.parse(sanitized)),
      timeoutMs,
    )
    const validated = validateIssueUnderstanding(raw)
    if (!validated) throw new Error('语义解析输出不符合结构约束')
    return {
      understanding: validated,
      usedFallback: false,
      notice: null,
      source: 'ADAPTER',
    }
  } catch {
    return {
      understanding: parseIssueText(text),
      usedFallback: true,
      notice: '智能整理暂不可用，已回退到本地规则；请核对分类与描述，也可直接手动修改。',
      source: 'FALLBACK_RULE',
    }
  }
}

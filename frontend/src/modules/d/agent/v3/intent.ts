import type { ParsedPreferenceText, PowerAssignment, PowerCorrectionKind, PowerMode, PowerSide, RegionPreference } from './types'

const HARD_PATTERN = /只能|必须|一定要|只在|只要|务必|仅在|绝不能|不能拆|不能分/
const NEGATE_PATTERN = /不要|不想|别|不去|不坐|避开|不选|不靠|别靠/
const REGION_PATTERNS: Array<{ region: RegionPreference; pattern: RegExp }> = [
  { region: 'RIGHT', pattern: /右边|右侧|靠右|右面|右方|右侧区域|教室右/ },
  { region: 'LEFT', pattern: /左边|左侧|靠左|左面|左方|左侧区域|教室左/ },
  { region: 'CENTER', pattern: /中间列|中间那列|中列|中间位/ },
  { region: 'FRONT', pattern: /前排|前面|靠前|前区|前几排/ },
  { region: 'BACK', pattern: /后排|后面|靠后|后区|后几排/ },
  { region: 'MIDDLE', pattern: /中间排|中间那排|中排/ },
]
const NEIGHBOR_PATTERN =
  /旁边没人|旁边无人|旁边都空|旁边别有人|两边没人|两边无人|两侧没人|两侧无人|两边都空|两侧都空|两边空|两边空着|左右没人|左右无人|左右都空|左右空着|邻座没人|邻座空|邻座都空|周围没人|别挨着人|不要挨着人|不挨着人|别靠着人|安静|独自|一个人坐|不想旁边有人/
const KEEP_PATTERN = /优先保留|保留原|尽量保留|少挪|尽量不动|别动|不要动|不想动|少换|保留旧|保留原来/
const CONNECT_PATTERN = /优先连座|优先同排|尽量连座|尽量同排|同排优先|最好同排|连在一起|挨着坐|连续坐|坐在一起|坐一块|坐一起|尽量坐一起|连坐|坐同一排/
const ANY_PATTERN = /不限区域|哪里都行|随便|都可以|无所谓区域/
const CNY_DIGITS: Record<string, number> = {
  '零': 0, '一': 1, '二': 2, '两': 2, '俩': 2, '三': 3, '四': 4, '五': 5, '六': 6, '七': 7, '八': 8, '九': 9,
}
const NUMBER_TOKEN = '(?:[0-9]+|[零一二两俩三四五六七八九十百]+)'
const GROUP_NUMBER_PATTERN = new RegExp(`(${NUMBER_TOKEN})\\s*(?:个|名)?\\s*(?:人|位)(?!置|子)`)
const SEATED_PATTERN = new RegExp(
  `(?:已经?\\s*)?(?:坐下|坐好|就坐|落座|到了?|到齐)\\s*(?:了)?\\s*(${NUMBER_TOKEN})\\s*(?:个|名|人|位)?`,
)
const GAP_PATTERN = new RegExp(
  `(?:只|还|剩|仅)?\\s*(?:差|缺|少|需要|剩下?|剩余)\\s*(?:了)?\\s*(${NUMBER_TOKEN})\\s*(?:个|名|席|座|人)?\\s*(?:位置|座位|座|席|空位|人)?`,
)
const RESEAT_PATTERN = new RegExp(
  `(?:只有|仅|只|就|有)?\\s*(${NUMBER_TOKEN})\\s*(?:个|名|位)?\\s*人?\\s*(?:需要|要|想)?\\s*换座`,
)
const NEIGHBOR_CANCEL_PATTERN =
  /不需要?\s*(?:旁边|两边|两侧|左右)\s*(?:没人|无人|空)|不用\s*(?:旁边|两边|两侧|左右)\s*(?:没人|无人|空)|不需要?\s*(?:安静|独自)|不用\s*(?:安静|独自)|旁边可以有人|旁边有人也?可以|不在乎旁边/

const SIDE_LEFT = /左边|左侧|左端|靠左|左面|左方/
const SIDE_RIGHT = /右边|右侧|右端|靠右|右面|右方/
const POWER_FAULT = /(?:插座|插口|电源).{0,10}(?:坏|不通电|不通|没电|没反应|无反应|松|脱落|故障|不能用|断电|损坏)|(?:插座|插口|电源).{0,4}(?:松了|坏了|没电了)/
const DEVICE_LOW = /(?:电脑|手机|平板|设备).{0,4}(?:快)?没电|电量(?:快)?(?:没了|不足|低)|快没电了|没电了/
const POWER_CONSENT_QUERY = /(?:一定要?|必须|保证|确保).{0,6}(?:能充上?电|充上?电|有电|有空插[孔座])|必须能充|(?:还有|有没有)空的?插[孔座]|(?<!没)有空的?插[孔座]吗|(?:能不能|可不可以)充上?电|(?:可以|还能|能)充上?电吗|插座.{0,4}(?:通电吗|有电吗|空着吗)/
const POSITION_REPLY = /^(?:(?:可以|同意|好的?)[，,]?)?(?:先)?按(?:图上|地图上)(?:靠近?)?(?:插座|电源)?(?:的)?位置(?:找座?|选座?)?(?:[，,]?到场再确认)?[。！!]*$/
const POSITION_REFUSAL = /^(?:我)?(?:暂不|不同意|不要|不想|不可以|先不|不)(?:先)?按(?:图上|地图上)?(?:插座|电源)?的?位置(?:找座?|选座?)?[。！!]*$/
const NO_POWER_REQUEST = /取消(?:靠近?)?(?:充电|插座|电源)|(?:这次|本次|现在)?(?:不用|不需要|不想|别|不再)(?:再)?(?:靠近?|考虑|找|用)?(?:插座|电源|充电)|不考虑(?:充电|插座|电源)|不用充电了/
const NO_REPAIR_PATTERN = /不用报修|别报修|不要报修|不用上报|别上报|不要上报|暂不上报|先不上报|不报修|不反馈|不用反馈|插座没问题|插座没坏|没有坏|不用修|不需要修/
const REPAIR_WORD = /报修|上报|检修|维修|工单/
const RESEAT_WORD = /换座|换一个位置|换个位置|只换位置|换到另一|换去另一|给我换|帮我换|只给我换|换一个|只换我|别帮我换|别给我换|不用帮我换|整组重新安排|找个?近的|找附近|就近|找个?附近的/
const RESEAT_NEGATED = /(?:别|不要|不用|无需|不)(?:帮我|给我|代为)?换(?:座|位置|一个)?/
const PEER_KEEP_PATTERN =
  /(?:(?:其他|另外|其余)(?:的)?(?:[0-9零一二两三四五六七八九十]+)?(?:个|名|位)?(?:人|同学|同伴|朋友)?(?:都)?(?:尽量)?(?:别动|不动|别挪|不要动|不要挪|保留|别换))|(?:保留|别动|不动)(?:其他|另外|其余)(?:人|同伴|同学|朋友)|(?:其他|另外|其余)(?:人|同伴|同学|朋友)(?:都)?(?:别动|不动|保留)/
const POWER_USER_NUMBER = new RegExp(
  `(?:有|其中|另外)?\\s*(${NUMBER_TOKEN})\\s*(?:个|名|位)?\\s*人\\s*(?:都|也)?\\s*(?:想|要|需要|得)?\\s*(?:靠|靠近|挨着|紧靠)?\\s*(?:电源|插座|充电)`,
)
const POWER_USER_ALL = /(?:所有人|全员|全部人?|大家|我们几个都|每个人都).{0,8}(?:都|也)?\s*(?:想|要|需要)?\s*(?:靠|靠近|挨着|紧靠)?\s*(?:电源|插座|充电)|全部都要(?:靠|靠近)?(?:电源|插座)|全员(?:需要)?(?:靠|靠近)?(?:电源|插座|充电)/
const POWER_USER_ME =
  /只有?我(?:一个人|自己)?(?:的)?(?:电脑|手机|平板)?(?:快|已经)?(?:没电|需要|要|想)?(?:充电|靠电源|靠近?插座|用电源)?|就我(?:一个人)?(?:想|要|需要)(?:充电|靠|靠近?电源|靠近?插座)|我(?:的)?(?:电脑|手机|平板)?(?:快)?没电|电脑快没电|手机快没电|我需要充电|我想充电|给我.{0,4}(?:找|安排)?(?:个)?(?:能)?充电|想找个能给电脑充电的地方|想坐(?:在)?插座旁边|想靠(?:近)?(?:电源|插座)|靠近?(?:电源|插座)|挨着?插座/
const POWER_ME_SOFT = /想找个能给电脑充电的地方|想坐在?插座旁边|靠近?(?:电源|插座)|挨着?插座|想靠(?:近)?电源|电脑快没电|手机快没电|快没电了|电量快没了|充电/
const FAULT_SIDE_TEXT = /(?:后墙|中间区?|最后排|最后一排|最末排).{0,8}?(左边|左端|左侧|右边|右端|右侧)/

function parseNumberToken(raw: string): number | undefined {
  if (/^\d+$/.test(raw)) {
    const value = Number(raw)
    return Number.isSafeInteger(value) ? value : undefined
  }
  if (!raw) return undefined
  let total = 0
  let current = 0
  for (const char of raw) {
    const digit = CNY_DIGITS[char]
    if (digit !== undefined) {
      current = digit
      continue
    }
    if (char === '十') {
      total += (current === 0 ? 1 : current) * 10
      current = 0
      continue
    }
    if (char === '百') {
      total += (current === 0 ? 1 : current) * 100
      current = 0
      continue
    }
    return undefined
  }
  return total + current
}

function matchNumber(pattern: RegExp, text: string): { value: number; raw: string } | undefined {
  const match = pattern.exec(text)
  if (!match) return undefined
  const value = parseNumberToken(match[1] ?? '')
  if (value === undefined) return undefined
  return { value, raw: match[0] }
}

function removeSpan(text: string, raw: string): string {
  return raw ? text.replace(raw, ' ') : text
}

function findGroupSize(text: string): { value: number; raw: string; index: number } | undefined {
  const match = GROUP_NUMBER_PATTERN.exec(text)
  if (match) {
    const value = parseNumberToken(match[1] ?? '')
    if (value !== undefined) return { value, raw: match[0], index: match.index }
  }
  if (/我俩|咱俩|和.{0,6}俩/.test(text)) return { value: 2, raw: '', index: 0 }
  return undefined
}

function sideOf(text: string): PowerSide | undefined {
  if (SIDE_LEFT.test(text)) return 'LEFT'
  if (SIDE_RIGHT.test(text)) return 'RIGHT'
  return undefined
}

function matchCorrection(text: string): PowerCorrectionKind | undefined {
  if (/(?:插座|插口|电源).{0,6}(?:有人|被占|别人在用|占着|在用)|有人.{0,4}(?:在用|占着).{0,4}(?:插座|插口|电源)/.test(text)) return 'IN_USE'
  if (/线(?:够不到|不够长|太短|拉不到|够不着)|够不到(?:插座|电源)/.test(text)) return 'CABLE_SHORT'
  if (/(?:实际|其实|现场|这里|这儿).{0,4}(?:没有|没装|找不到)(?:插座|电源)|(?:没有|没装)插座/.test(text)) return 'MISSING'
  return undefined
}

export function parsePreferenceText(rawText: string): ParsedPreferenceText {
  const text = typeof rawText === 'string' ? rawText.trim() : ''
  if (!text) return { patch: {}, matched: false, rest: '' }

  const extras: ParsedPreferenceText = { patch: {}, matched: false, rest: text }
  const mark = <K extends keyof ParsedPreferenceText>(key: K, value: ParsedPreferenceText[K]) => {
    ;(extras as unknown as Record<string, unknown>)[key as string] = value
  }

  const revertPreview = /回到刚才的方案|回到原来的方案|先不改|不改了|取消试算|取消预览|关闭预览|还是原来的方案/.test(text)
  if (revertPreview) {
    mark('revertPreview', true)
    return { ...extras, matched: true, rest: text, patch: {} }
  }
  const justLikeThat = /^(?:就这样|就这样吧|就这些|不用改了|确认就这样)[。.!！?？\s]*$/.test(text)
  if (justLikeThat) {
    return { patch: {}, matched: true, rest: text, justLikeThat: true }
  }
  const undoPreference = /撤回(?:刚才|最近|上一次|上次)?的?(?:偏好|修改|条件|本轮修改)|撤销(?:刚才|最近|上一次|上次)?的?(?:偏好|修改|条件|本轮修改)/.test(text)
  if (undoPreference) {
    mark('undoPreference', true)
    return { ...extras, matched: true, rest: text, patch: {} }
  }

  // 只识别完整答复，避免把否定或疑问句中的“同意”当作授权。
  const reply = text.replace(/\s+/g, '')
  if (POSITION_REFUSAL.test(reply)) return { patch: {}, matched: true, rest: text, powerConsent: false }
  if (POSITION_REPLY.test(reply) || /^(?:同意按位置找?|到场再确认)[。！!]*$/.test(reply)) {
    return { patch: {}, matched: true, rest: text, powerConsent: true }
  }
  const anotherSide = /另一头|另一端|另一边|换到另一|换去另一|去另一|换个方向|换一边/.test(text) && !/吗[？?]?$/.test(text)
  if (anotherSide) mark('anotherSide', true)
  const noRepair = NO_REPAIR_PATTERN.test(text)
  if (noRepair) mark('noRepair', true)
  const reseatNegated = RESEAT_NEGATED.test(text)
  const reseatRequest = RESEAT_WORD.test(text) && !reseatNegated
  if (reseatRequest) mark('reseatRequest', true)
  const repairRequest = !noRepair && (REPAIR_WORD.test(text) || /(?:先|让|给)我(?:看|看看)|看看草稿/.test(text))
  if (repairRequest) mark('repairRequest', true)
  const keepPeers = PEER_KEEP_PATTERN.test(text)
  if (keepPeers) mark('keepPeers', true)
  const onlyMe = /只换我|只给我换|仅换我|就我(?:一个人)?换|只调整我|只换我这一?个|只换我的位置/.test(text)
  if (onlyMe) mark('onlyMe', true)
  if (/整组重新安排|全组重新安排|整组重排/.test(text)) mark('reseatScope', 'GROUP')
  else if (onlyMe || /只换我|只换你的位置|只换我自己的位置/.test(text)) mark('reseatScope', 'ONE')
  if (/(?:只换位置|只换座|只给我换|只要换座)/.test(text) && !noRepair) mark('repairRequest', false)

  const ordinalMatch = /(?:采用|选|选择|要|用)?\s*第\s*([一二两三1-3])\s*(?:个|张|套|案|方案)?/.exec(text)
  if (ordinalMatch && /第\s*[一二两三1-3]/.test(text)) {
    const map: Record<string, number> = { 一: 1, 二: 2, 两: 2, 三: 3, '1': 1, '2': 2, '3': 3 }
    const value = map[ordinalMatch[1] ?? ''] ?? 2
    mark('ordinal', value)
  }
  const useLast = /(?:还是|用|就|按)刚才那(?:个|套|张|方案)|刚才那(?:个|套)/.test(text)
  if (useLast) mark('useLast', true)
  const referSide: 'LEFT' | 'RIGHT' | undefined = /^(?:左边那个|左侧那个|右边那个|右侧那个)(?:吧|就行)?[。.!！?？\s]*$/.test(text)
    ? (/左/.test(text) ? 'LEFT' : 'RIGHT')
    : undefined
  if (referSide) mark('referSide', referSide)

  const whatIf =
    /^(?:那)?(?:如果|要是|假如|若是)/.test(text) ||
    /试算|假设/.test(text) ||
    /(?:换到|改到|只剩|只有|不考虑).{0,16}(?:吗|呢|能|可以|会|行不行|[？?])/.test(text)
  if (whatIf) mark('whatIf', true)
  const rememberRequest = /以后(?:先|都|通常|优先|默认|记得|就)|下次(?:先|都|通常|优先|默认|记得)|记住(?:我)?(?:通常|一般)?|保存(?:为)?(?:长期|默认)?偏好/.test(text) && !whatIf
  if (rememberRequest) mark('rememberRequest', true)
  const explicitEdit = !whatIf && !rememberRequest && /(?:改成|改为|换成|换到|改到|就按)/.test(text)
  if (explicitEdit) mark('explicitEdit', true)

  // 先剥离“用电人数”和“同行人数”互相干扰的片段，再识别同行、已坐与换座人数。
  let remainder = text
  const powerUserAll = POWER_USER_ALL.test(remainder)
  const powerUserNumberMatch = POWER_USER_NUMBER.exec(remainder)
  let powerSpecified: number | undefined
  if (powerUserAll) {
    remainder = remainder.replace(POWER_USER_ALL, ' ')
  } else if (powerUserNumberMatch) {
    const value = parseNumberToken(powerUserNumberMatch[1] ?? '')
    if (value !== undefined) {
      powerSpecified = value
      remainder = remainder.replace(powerUserNumberMatch[0], ' ')
    }
  }
  if (keepPeers) remainder = remainder.replace(PEER_KEEP_PATTERN, ' ')
  if (anotherSide) remainder = remainder.replace(/另一头|另一端|另一边|换到另一|换去另一|去另一|换个方向|换一边/g, ' ')
  if (ordinalMatch) remainder = remainder.replace(ordinalMatch[0], ' ')

  const reseatMatch = matchNumber(RESEAT_PATTERN, remainder)
  if (reseatMatch) remainder = removeSpan(remainder, reseatMatch.raw)
  const seatedMatch = matchNumber(SEATED_PATTERN, remainder)
  if (seatedMatch) remainder = removeSpan(remainder, seatedMatch.raw)
  let forcedGroupSize: number | undefined
  if (whatIf) {
    const trialGroup = new RegExp(`(?:只剩|就剩|只有)\\s*(${NUMBER_TOKEN})\\s*(?:个|名)?\\s*人`).exec(remainder)
    if (trialGroup) {
      const value = parseNumberToken(trialGroup[1] ?? '')
      if (value !== undefined) {
        forcedGroupSize = value
        remainder = removeSpan(remainder, trialGroup[0])
      }
    }
  }
  const gapMatch = forcedGroupSize === undefined ? matchNumber(GAP_PATTERN, remainder) : undefined
  if (gapMatch) remainder = removeSpan(remainder, gapMatch.raw)

  const groupText = remainder.replace(/一个人坐/g, '')
  const groupMatch = forcedGroupSize !== undefined ? undefined : findGroupSize(groupText)
  const groupSize = forcedGroupSize ?? groupMatch?.value
  const reseatCount = reseatMatch?.value
  const explicitSeated = seatedMatch?.value
  const gap = gapMatch?.value
  let seatedCount = explicitSeated
  let clarification: string | undefined

  if (groupSize !== undefined && explicitSeated !== undefined && gap !== undefined) {
    if (explicitSeated + gap !== groupSize) {
      clarification = `已坐好 ${explicitSeated} 人加剩余 ${gap} 席不等于同行 ${groupSize} 人，请核对后再更新。`
    }
  } else if (groupSize !== undefined && explicitSeated === undefined && gap !== undefined) {
    if (gap > groupSize) {
      clarification = `剩余缺口 ${gap} 席大于同行总人数 ${groupSize} 人，请核对后再更新。`
    } else {
      seatedCount = groupSize - gap
    }
  } else if (groupSize !== undefined && explicitSeated !== undefined && gap === undefined) {
    // 总人数与已坐好人数均由用户明确表达，保持原值由 agent 校验范围。
  }
  if (reseatCount !== undefined && groupSize !== undefined && seatedCount === undefined && gap === undefined) {
    if (reseatCount > groupSize) {
      clarification = `换座人数 ${reseatCount} 人大于同行总人数 ${groupSize} 人，请核对后再更新。`
    } else if (!reseatRequest) {
      seatedCount = groupSize - reseatCount
    }
  }

  const clauseResult = parseClauses(text, { powerUserAll, powerSpecified, whatIf, noRepair, repairRequest })
  const patch = clauseResult.patch
  const power = clauseResult.power
  const powerConsentNeeded = clauseResult.powerConsentNeeded
  const powerFault = clauseResult.powerFault
  const faultSide = clauseResult.faultSide
  const correction = clauseResult.correction
  const correctionSide = clauseResult.correctionSide

  const hasNumbers = groupSize !== undefined || seatedCount !== undefined || reseatCount !== undefined || gap !== undefined
  const hasExtras = Boolean(
    power || powerConsentNeeded || powerFault || correction || revertPreview || undoPreference || reseatRequest || repairRequest ||
    noRepair || keepPeers || onlyMe || ordinalMatch || anotherSide || useLast || justLikeThat || referSide ||
    powerUserAll || powerSpecified !== undefined || explicitEdit || rememberRequest || reseatNegated,
  )
  const matched = hasNumbers || Object.keys(patch).length > 0 || clauseResult.matched || hasExtras
  if (!matched) return { patch: {}, matched: false, rest: text }

  return {
    patch,
    ...(groupSize !== undefined ? { groupSize } : {}),
    ...(seatedCount !== undefined ? { seatedCount } : {}),
    ...(gap !== undefined ? { gap } : {}),
    ...(reseatCount !== undefined ? { reseatCount } : {}),
    ...(clarification ? { clarification } : {}),
    ...(power ? { power } : {}),
    ...(powerConsentNeeded ? { powerConsentNeeded: true } : {}),
    ...(powerFault ? { powerFault: true } : {}),
    ...(faultSide ? { faultSide } : {}),
    ...(correction ? { correction } : {}),
    ...(correctionSide ? { correctionSide } : {}),
    ...(revertPreview ? { revertPreview: true } : {}),
    ...(undoPreference ? { undoPreference: true } : {}),
    ...(reseatRequest ? { reseatRequest: true } : {}),
    ...(repairRequest ? { repairRequest: true } : {}),
    ...(noRepair ? { noRepair: true } : {}),
    ...(keepPeers ? { keepPeers: true } : {}),
    ...(onlyMe ? { onlyMe: true } : {}),
    ...(ordinalMatch ? { ordinal: extras.ordinal ?? 2 } : {}),
    ...(referSide ? { referSide } : {}),
    ...(useLast ? { useLast: true } : {}),
    ...(anotherSide ? { anotherSide: true } : {}),
    ...(justLikeThat ? { justLikeThat: true } : {}),
    ...(explicitEdit ? { explicitEdit: true } : {}),
    ...(rememberRequest ? { rememberRequest: true } : {}),
    ...(whatIf ? { whatIf: true } : {}),
    ...(extras.reseatScope ? { reseatScope: extras.reseatScope } : {}),
    matched: true,
    rest: text,
  }
}

interface ClauseContext {
  powerUserAll: boolean
  powerSpecified: number | undefined
  whatIf: boolean
  noRepair: boolean
  repairRequest: boolean
}

function parseClauses(text: string, ctx: ClauseContext): {
  patch: ParsedPreferenceText['patch']
  power?: ParsedPreferenceText['power']
  powerConsentNeeded?: boolean
  powerFault?: boolean
  faultSide?: PowerSide
  correction?: PowerCorrectionKind
  correctionSide?: PowerSide
  matched: boolean
} {
  const patch: ParsedPreferenceText['patch'] = {}
  const clauses = text.split(/[，,。；;！!？?\n]+/).map((item) => item.trim()).filter(Boolean)
  let matched = false
  let powerFault = false
  let powerConsentNeeded = false
  let faultSide: PowerSide | undefined
  let correction: PowerCorrectionKind | undefined
  let correctionSide: PowerSide | undefined
  let powerMode: PowerMode | undefined
  let powerSide: PowerSide | undefined
  let powerCount: number | undefined
  let powerAssignment: PowerAssignment | undefined = undefined

  const noPower = NO_POWER_REQUEST.test(text)
  const whatIfNoPower = ctx.whatIf && /(?:不考虑|不用|不想)(?:充电|插座|电源)|如果没有?充电/.test(text)

  for (const rawClause of clauses) {
    const clause = rawClause
    const clauseHasPowerWord = /插座|插孔|插口|电源|充电/.test(clause) || DEVICE_LOW.test(clause)
    const hasAnother = /另一头|另一端|另一边/.test(clause)
    const side = hasAnother ? undefined : sideOf(clause)
    const correctionHere = matchCorrection(clause)
    const faultHere = POWER_FAULT.test(clause)
    const isFaultStatement = /插座|插口|电源/.test(clause) && /(?:坏|不通电|不通|没电|没反应|松|脱落|故障|不能用|断电|损坏|没问题|没坏|正常|好的)/.test(clause)

    if (correctionHere) {
      correction = correctionHere
      if (side) correctionSide = side
      matched = true
      continue
    }
    if (faultHere) {
      powerFault = true
      if (side) faultSide = side
      else {
        const locationSide = FAULT_SIDE_TEXT.exec(clause)
        if (locationSide) faultSide = /左/.test(locationSide[1] ?? '') ? 'LEFT' : 'RIGHT'
      }
      matched = true
      continue
    }
    if (isFaultStatement && !/(?:有人|占用)/.test(clause)) {
      if (/没问题|没坏|正常|好的/.test(clause)) {
        matched = true
        continue
      }
    }

    const powerQuery = !noPower && POWER_CONSENT_QUERY.test(clause)
    if (powerQuery) {
      powerConsentNeeded = true
      powerMode = /必须|一定|确保|保证/.test(clause) ? 'hard' : 'soft'
      if (!powerAssignment) powerAssignment = 'ME'
      if (!powerCount) powerCount = 1
      if (side && clauseHasPowerWord) powerSide = side
      matched = true
      continue
    }

    if (noPower || whatIfNoPower || (clauseHasPowerWord && /不用(?:考虑)?充电|不用靠近?插座|不考虑充电|不用电源/.test(clause))) {
      powerMode = 'off'
      powerCount = 0
      matched = true
      // 不跳过区域内其他偏好，但电源关键词所在片段不再触发区域。
      if (clauseHasPowerWord || noPower) continue
    }

    const hard = HARD_PATTERN.test(clause)
    let regionFound = false
    let negatedRegion = false
    if (!clauseHasPowerWord || (!side && !/插座|插孔|插口|电源/.test(clause))) {
      if (ANY_PATTERN.test(clause)) {
        patch.region = 'ANY'
        patch.regionLevel = 'soft'
        matched = true
        regionFound = true
      }
      if (!regionFound) {
        for (const item of REGION_PATTERNS) {
          if (item.pattern.test(clause)) {
            if (NEGATE_PATTERN.test(clause)) {
              negatedRegion = true
              continue
            }
            patch.region = item.region
            patch.regionLevel = hard ? 'hard' : 'soft'
            matched = true
            regionFound = true
            break
          }
        }
      }
      if (!regionFound && negatedRegion && patch.region === undefined) {
        patch.region = 'ANY'
        patch.regionLevel = 'soft'
        matched = true
      }
      if (!regionFound && /不用换区|不要换区|不换区|绝不能分|不能拆|绝不能拆/.test(clause)) {
        patch.regionLevel = 'hard'
        matched = true
      }
    }
    if (clauseHasPowerWord && side && (/插座|插孔|插口|电源/.test(clause))) {
      powerSide = side
      matched = true
    }
    if (clauseHasPowerWord && /旁边|附近|靠近|挨着|能充|充电|靠电源|靠插座/.test(clause)) {
      if (!noPower && !(correction || powerFault)) matched = true
    }
    if (NEIGHBOR_CANCEL_PATTERN.test(clause)) {
      patch.neighborBothEmpty = false
      patch.neighborLevel = 'soft'
      matched = true
    } else if (NEIGHBOR_PATTERN.test(clause)) {
      patch.neighborBothEmpty = true
      patch.neighborLevel = hard ? 'hard' : 'soft'
      matched = true
    }
    if (KEEP_PATTERN.test(clause) && !/其他人|其他三|其他几|同伴/.test(clause)) {
      patch.goalPriority = 'keep'
      matched = true
    } else if (CONNECT_PATTERN.test(clause)) {
      patch.goalPriority = 'connect'
      matched = true
    }
    if (/必须(?:坐)?同(?:一)?排|必须连座|不能拆|绝不能拆|不能分|绝不能分|不要拆|别拆|不要分排|不允许分排|不可以分排|别分排/.test(clause)) {
      patch.allowSplit = false
      patch.splitForbidden = true
      matched = true
    } else if (/允许分排|可以分排|能分排/.test(clause)) {
      patch.allowSplit = true
      patch.splitForbidden = false
      matched = true
    }
    if (/不换区|不要换区/.test(clause)) {
      patch.allowCrossRegion = false
      matched = true
    }
    if (/可以跨区|同意跨区|能换区|可以换区/.test(clause)) {
      patch.allowCrossRegion = true
      matched = true
    }
  }

  const socketReferencePreference = /插座|插孔|插口|电源/.test(text) && powerSide !== undefined && !powerFault && !correction
  const deviceDemand = DEVICE_LOW.test(text) || POWER_ME_SOFT.test(text) || socketReferencePreference
  if (!noPower && !whatIfNoPower && !powerFault && !correction) {
    const explicitHard = /必须|一定/.test(text) && /(?:紧靠|靠|插座|电源|充电)/.test(text)
    const assignment: PowerAssignment | undefined = ctx.powerUserAll
      ? 'ALL'
      : ctx.powerSpecified !== undefined
        ? 'SPECIFIED'
        : (deviceDemand || POWER_USER_ME.test(text) || powerMode || powerConsentNeeded)
          ? 'ME'
          : undefined
    if (assignment) {
      powerAssignment = assignment
      if (powerMode === undefined) powerMode = explicitHard ? 'hard' : 'soft'
      if (assignment === 'SPECIFIED') {
        powerCount = ctx.powerSpecified
      } else if (assignment === 'ALL') {
        powerCount = undefined
      } else if (!powerCount || powerMode === 'off') {
        powerCount = 1
      }
      if (POWER_CONSENT_QUERY.test(text)) powerConsentNeeded = true
      matched = true
    }
  }

  let power: ParsedPreferenceText['power']
  if (powerMode !== undefined) {
    power = {
      mode: powerMode,
      ...(powerSide !== undefined ? { side: powerSide } : {}),
      ...(powerCount !== undefined ? { count: powerCount } : {}),
      ...(powerAssignment !== undefined ? { assignment: powerAssignment } : {}),
    }
  }
  return {
    patch,
    ...(power ? { power } : {}),
    ...(powerConsentNeeded ? { powerConsentNeeded: true } : {}),
    ...(powerFault ? { powerFault: true } : {}),
    ...(faultSide ? { faultSide } : {}),
    ...(correction ? { correction } : {}),
    ...(correctionSide ? { correctionSide } : {}),
    matched,
  }
}

export function parseAssistantCommand(rawText: string): ParsedPreferenceText {
  return parsePreferenceText(rawText)
}

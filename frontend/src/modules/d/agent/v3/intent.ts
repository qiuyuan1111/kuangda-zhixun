import type { ParsedPreferenceText, RegionPreference } from './types'

const HARD_PATTERN = /只能|必须|一定要|只在|只要|务必|仅在/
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
const CONNECT_PATTERN = /优先连座|优先同排|尽量连座|尽量同排|同排优先|最好同排|连在一起|挨着坐|连续坐|坐在一起|坐一块|坐一起|尽量坐一起/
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

export function parsePreferenceText(rawText: string): ParsedPreferenceText {
  const text = typeof rawText === 'string' ? rawText.trim() : ''
  if (!text) return { patch: {}, matched: false, rest: '' }

  // 先按语义剥离“换座人数 / 已坐好人数 / 缺口”片段，避免其中的人数被误当成同行总人数。
  let remainder = text
  const reseatMatch = matchNumber(RESEAT_PATTERN, remainder)
  if (reseatMatch) remainder = removeSpan(remainder, reseatMatch.raw)
  const seatedMatch = matchNumber(SEATED_PATTERN, remainder)
  if (seatedMatch) remainder = removeSpan(remainder, seatedMatch.raw)
  const gapMatch = matchNumber(GAP_PATTERN, remainder)
  if (gapMatch) remainder = removeSpan(remainder, gapMatch.raw)

  // “一个人坐”是邻座偏好而不是人数短语，先排除再识别人数。
  const groupText = remainder.replace(/一个人坐/g, '')
  const groupMatch = findGroupSize(groupText)
  const groupSize = groupMatch?.value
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
  } else if (explicitSeated === undefined && gap !== undefined && groupSize === undefined) {
    // 仅表达缺口时由 agent 按当前总人数换算已坐好人数，不改变总人数。
  }
  if (reseatCount !== undefined && groupSize !== undefined && seatedCount === undefined && gap === undefined) {
    if (reseatCount > groupSize) {
      clarification = `换座人数 ${reseatCount} 人大于同行总人数 ${groupSize} 人，请核对后再更新。`
    } else {
      seatedCount = groupSize - reseatCount
    }
  }

  const patchResult = parsePreferenceClauses(text)
  const hasNumbers = groupSize !== undefined || seatedCount !== undefined || reseatCount !== undefined || gap !== undefined
  const matched = hasNumbers || patchResult.matched
  if (!matched) return { patch: {}, matched: false, rest: text }
  return {
    patch: patchResult.patch,
    ...(groupSize !== undefined ? { groupSize } : {}),
    ...(seatedCount !== undefined ? { seatedCount } : {}),
    ...(gap !== undefined ? { gap } : {}),
    ...(reseatCount !== undefined ? { reseatCount } : {}),
    ...(clarification ? { clarification } : {}),
    matched: true,
    rest: text,
  }
}

function parsePreferenceClauses(text: string): ParsedPreferenceText {
  const patch: ParsedPreferenceText['patch'] = {}
  const clauses = text.split(/[，,。；;！!？?\n]+/).map((item) => item.trim()).filter(Boolean)
  let matched = false
  for (const clause of clauses) {
    const hard = HARD_PATTERN.test(clause)
    if (ANY_PATTERN.test(clause)) {
      patch.region = 'ANY'
      patch.regionLevel = 'soft'
      matched = true
      continue
    }
    let regionFound = false
    let negatedRegion = false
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
    if (!regionFound && negatedRegion && patch.region === undefined) {
      patch.region = 'ANY'
      patch.regionLevel = 'soft'
      matched = true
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
    if (KEEP_PATTERN.test(clause)) {
      patch.goalPriority = 'keep'
      matched = true
    } else if (CONNECT_PATTERN.test(clause)) {
      patch.goalPriority = 'connect'
      matched = true
    }
    if (!regionFound && /不用换区|不要换区|不换区/.test(clause)) {
      patch.regionLevel = 'hard'
      matched = true
    }
  }
  return { patch, matched, rest: text }
}

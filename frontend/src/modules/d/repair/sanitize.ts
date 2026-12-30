import { MAX_REPAIR_DESCRIPTION_CHARS } from './types'

/**
 * 现场报修文本脱敏：只保留设施故障事实，去除手机号、证件号、学号等无关个人信息。
 * 该函数只做本地确定性替换，不调用外部模型，也不上传原文。
 */

const PHONE_PATTERN = /(?<!\d)1[3-9]\d{9}(?!\d)/g
const ID_CARD_PATTERN = /(?<![0-9A-Za-z])\d{17}[\dXx](?![0-9A-Za-z])/g
const STUDENT_NO_PATTERN = /((?:学号|工号|证件号|身份证号)\s*[:：]?\s*)[A-Za-z0-9-]{4,}/g
const CONTACT_PATTERN = /((?:手机号|电话|联系方式|姓名)\s*[:：]?\s*)[^\s，,。；;]{2,}/g
const LONG_DIGITS_PATTERN = /(?<!\d)\d{8,}(?!\d)/g

export function sanitizeIssueDescription(raw: string): string {
  if (typeof raw !== 'string') return ''
  return raw
    .replace(ID_CARD_PATTERN, '[已隐藏证件号]')
    .replace(PHONE_PATTERN, '[已隐藏联系方式]')
    .replace(STUDENT_NO_PATTERN, '$1[已隐藏]')
    .replace(CONTACT_PATTERN, '$1[已隐藏]')
    .replace(LONG_DIGITS_PATTERN, '[已隐藏编号]')
    .replace(/[ \t]+/g, ' ')
    .trim()
}

/** 草稿描述统一限制在 1～500 字符（按 Unicode 字符计数，界面同口径）。 */
export function limitDescription(raw: string, maxChars: number): string {
  const chars = [...raw]
  return chars.length <= maxChars ? raw : chars.slice(0, maxChars).join('')
}

export function descriptionLength(raw: string): number {
  return [...raw].length
}

/** 提交前校验：1～500 字符且不能为纯空白；返回错误文案或 null。 */
export function validateDraftDescription(raw: string): string | null {
  const trimmed = raw.trim()
  if (trimmed.length === 0) return '请填写问题描述'
  if (descriptionLength(trimmed) > MAX_REPAIR_DESCRIPTION_CHARS) {
    return `问题描述不能超过 ${MAX_REPAIR_DESCRIPTION_CHARS} 字`
  }
  return null
}

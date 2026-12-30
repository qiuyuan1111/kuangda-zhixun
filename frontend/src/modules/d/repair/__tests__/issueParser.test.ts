import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  DEFAULT_ANALYZE_TIMEOUT_MS,
  RULE_ADAPTER_NAME,
  analyzeIssueText,
  parseIssueText,
  ruleIssueAdapter,
  validateIssueUnderstanding,
} from '../issueParser'
import {
  descriptionLength,
  limitDescription,
  sanitizeIssueDescription,
  validateDraftDescription,
} from '../sanitize'
import {
  MAX_REPAIR_DESCRIPTION_CHARS,
  PROBLEM_TYPES,
  problemTypeLabel,
  ticketStatusLabel,
  type IssueUnderstanding,
} from '../types'

describe('R-T01 / AG-04 离线规则解析', () => {
  it('识别损坏并保留同伴诉求：同伴要求不写入故障描述', () => {
    const result = parseIssueText('椅背断了，另外两个人尽量别动')
    expect(result).toEqual({
      intent: 'CREATE_DRAFT',
      type: 'DAMAGED',
      description: '椅背断裂，请检修',
      keepPeers: true,
      clarification: null,
      suggestedTypes: ['DAMAGED'],
    })
    expect(result.description).not.toContain('同伴')
    expect(result.description).not.toContain('另外')
  })

  it('识别设施异常并处理否定表达，不推断整排断电', () => {
    const result = parseIssueText('这里的插座不通电，椅子没坏')
    expect(result).toMatchObject({
      intent: 'CREATE_DRAFT',
      type: 'FACILITY',
      description: '插座不通电，请检修',
      keepPeers: false,
      clarification: null,
    })
    expect(result.description).not.toContain('椅子')
    expect(result.description).not.toContain('整排')
    expect(parseIssueText('空调不制冷').description).toBe('空调不制冷，请检修')
    expect(parseIssueText('插座松了').description).toBe('插座松动，请检修')
    expect(parseIssueText('灯不亮').description).toBe('照明灯不亮，请检修')
  })

  it('识别图上与现场不符：只描述差异，不把方位词当作座位位置', () => {
    const both = parseIssueText('图上是空的，现场坐了人／放着书包')
    expect(both).toMatchObject({
      intent: 'CREATE_DRAFT',
      type: 'STATE_MISMATCH',
      description: '座位图显示空闲，现场有人就座，放置了物品（书包）',
      clarification: null,
    })
    expect(parseIssueText('图上是空的，现场坐了人')).toMatchObject({
      intent: 'CREATE_DRAFT',
      type: 'STATE_MISMATCH',
      description: '座位图显示空闲，现场有人就座',
    })
    expect(parseIssueText('图上显示空闲，现场放着书包')).toMatchObject({
      intent: 'CREATE_DRAFT',
      type: 'STATE_MISMATCH',
      description: '座位图显示空闲，现场放置了物品（书包）',
    })
    const direction = parseIssueText('右边那个用不了')
    expect(direction.intent).toBe('CLARIFY')
    expect(direction.type).toBeNull()
    expect(direction.description).toBe('')
  })

  it('含糊描述只追问一次的三选一，不补写任何事实', () => {
    const vague = parseIssueText('这个位置用不了')
    expect(vague).toEqual({
      intent: 'CLARIFY',
      type: null,
      description: '',
      keepPeers: false,
      clarification: '是桌椅坏了、周边设施有问题，还是图上与现场不符？',
      suggestedTypes: [...PROBLEM_TYPES],
    })
    expect(parseIssueText('这个位置有问题').clarification).toBe(
      '是桌椅坏了、周边设施有问题，还是图上与现场不符？',
    )
    expect(parseIssueText('地面有水')).toMatchObject({
      intent: 'CLARIFY',
      type: null,
      description: '',
      clarification: '请补充具体是桌椅损坏、周边设施异常，还是图上与现场不符。',
      suggestedTypes: [...PROBLEM_TYPES],
    })
    expect(parseIssueText('')).toEqual({
      intent: 'EMPTY',
      type: null,
      description: '',
      keepPeers: false,
      clarification: null,
      suggestedTypes: [],
    })
  })

  it('仅换座、否定、别上报走不建单路径；偏好与保留同伴可共存', () => {
    expect(parseIssueText('太靠前了，换一个就好')).toMatchObject({
      intent: 'PREFERENCE_ONLY',
      type: null,
      description: '',
      keepPeers: false,
    })
    expect(parseIssueText('椅子没坏，别上报')).toMatchObject({
      intent: 'NO_REPAIR',
      type: null,
      description: '',
      keepPeers: false,
    })
    expect(parseIssueText('椅子没坏')).toMatchObject({
      intent: 'NO_REPAIR',
      type: null,
      description: '',
    })
    expect(parseIssueText('插座没问题')).toMatchObject({
      intent: 'NO_REPAIR',
      type: null,
      description: '',
    })
    expect(parseIssueText('椅子坏了，但别上报')).toMatchObject({
      intent: 'NO_REPAIR',
      type: null,
      description: '',
    })
    expect(parseIssueText('太靠前了，换一个，另外两个人尽量别动')).toMatchObject({
      intent: 'PREFERENCE_ONLY',
      type: null,
      keepPeers: true,
    })
    expect(parseIssueText('椅子没坏，太靠前了换一个')).toMatchObject({
      intent: 'PREFERENCE_ONLY',
      type: null,
      keepPeers: false,
    })
  })

  it('多故障与矛盾事实要求选择当前要报的一件事', () => {
    const multi = parseIssueText('椅背断了，插座也没电')
    expect(multi).toMatchObject({
      intent: 'CLARIFY',
      type: null,
      description: '',
      clarification: '你同时提到了“座位损坏”和“周边设施”，请选择当前要上报的一件事。',
      suggestedTypes: ['DAMAGED', 'FACILITY'],
    })
    const contradiction = parseIssueText('椅子没坏，但椅背断了')
    expect(contradiction).toMatchObject({
      intent: 'CLARIFY',
      type: null,
      description: '',
      suggestedTypes: ['DAMAGED'],
    })
    expect(contradiction.clarification).toContain('没坏')
    const facilityContradiction = parseIssueText('插座正常，但插座不通电')
    expect(facilityContradiction.intent).toBe('CLARIFY')
    expect(facilityContradiction.suggestedTypes).toEqual(['FACILITY'])
    expect(parseIssueText('椅背断了，最好别让另外两个人挪')).toMatchObject({
      intent: 'CREATE_DRAFT',
      type: 'DAMAGED',
      description: '椅背断裂，请检修',
      keepPeers: true,
    })
  })

  it('归一化损坏描述并脱敏个人信息，超长输入截断', () => {
    expect(parseIssueText('椅面破了，桌板裂了，螺丝松了')).toMatchObject({
      intent: 'CREATE_DRAFT',
      type: 'DAMAGED',
      description: '椅面破损；桌板损坏；螺丝松动，请检修',
    })
    expect(parseIssueText('靠背坏了，椅子坏了')).toMatchObject({
      description: '椅背损坏；座椅损坏，请检修',
    })
    const long = `椅背断了，${'a'.repeat(600)}`
    const truncated = parseIssueText(long)
    expect(truncated.intent).toBe('CREATE_DRAFT')
    expect(descriptionLength(truncated.description)).toBeLessThanOrEqual(
      MAX_REPAIR_DESCRIPTION_CHARS,
    )
    expect(parseIssueText(123 as unknown as string).intent).toBe('EMPTY')
  })
})

describe('R-T01 / AG-04 文本脱敏与草稿校验', () => {
  it('隐藏手机号、证件号、学号、联系方式与长编号，只保留现场事实', () => {
    const dirty =
      '椅背断裂 电话13800138000 学号20231234 身份证110101199003071234 姓名：张三 手机号：13912345678 12345678'
    const clean = sanitizeIssueDescription(dirty)
    expect(clean).toContain('椅背断裂')
    expect(clean).not.toContain('13800138000')
    expect(clean).not.toContain('20231234')
    expect(clean).not.toContain('110101199003071234')
    expect(clean).not.toContain('张三')
    expect(clean).not.toContain('13912345678')
    expect(clean).not.toContain('12345678')
    expect(clean).toContain('[已隐藏')
    expect(sanitizeIssueDescription(null as unknown as string)).toBe('')
    expect(limitDescription('😀😀😀', 2)).toBe('😀😀')
    expect(limitDescription('abc', 5)).toBe('abc')
    expect(descriptionLength('😀a')).toBe(2)
  })

  it('草稿描述 1～500 字校验与错误文案', () => {
    expect(validateDraftDescription('')).toBe('请填写问题描述')
    expect(validateDraftDescription('   ')).toBe('请填写问题描述')
    expect(validateDraftDescription('椅背断裂')).toBeNull()
    expect(validateDraftDescription('字'.repeat(500))).toBeNull()
    expect(validateDraftDescription('字'.repeat(501))).toBe('问题描述不能超过 500 字')
    expect(problemTypeLabel('DAMAGED')).toBe('座位损坏')
    expect(problemTypeLabel(null)).toBe('未分类')
    expect(ticketStatusLabel('MANUAL_REVIEW')).toBe('人工复核')
    expect(ticketStatusLabel('UNKNOWN')).toBe('待核实')
  })
})

describe('R-T01 / AG-04 适配器输出校验与回退', () => {
  const validDraft: IssueUnderstanding = {
    intent: 'CREATE_DRAFT',
    type: 'DAMAGED',
    description: '椅背断裂，请检修',
    keepPeers: true,
    clarification: null,
    suggestedTypes: ['DAMAGED'],
  }

  it('白名单校验结构、枚举和业务一致性，描述经过脱敏与限长', () => {
    expect(validateIssueUnderstanding(validDraft)).toEqual(validDraft)
    const sanitized = validateIssueUnderstanding({
      ...validDraft,
      description: `椅背断裂 电话13800138000 ${'长'.repeat(600)}`,
      suggestedTypes: ['DAMAGED', 'DAMAGED'],
      clarification: null,
    })
    expect(sanitized).not.toBeNull()
    expect(sanitized!.description).not.toContain('13800138000')
    expect(descriptionLength(sanitized!.description)).toBe(MAX_REPAIR_DESCRIPTION_CHARS)

    const clarify: IssueUnderstanding = {
      intent: 'CLARIFY',
      type: null,
      description: '',
      keepPeers: false,
      clarification: '请补充事实',
      suggestedTypes: ['DAMAGED', 'FACILITY'],
    }
    expect(validateIssueUnderstanding(clarify)).toEqual(clarify)
    expect(validateIssueUnderstanding({ ...clarify, suggestedTypes: undefined })).toMatchObject({
      suggestedTypes: [],
    })
    expect(
      validateIssueUnderstanding({
        intent: 'NO_REPAIR',
        type: null,
        description: '不应保留',
        keepPeers: true,
        clarification: null,
      }),
    ).toEqual({
      intent: 'NO_REPAIR',
      type: null,
      description: '',
      keepPeers: true,
      clarification: null,
      suggestedTypes: [],
    })
    expect(
      validateIssueUnderstanding({ ...clarify, clarification: ' x '.repeat(500) })?.clarification
        ?.length,
    ).toBe(200)
    expect(validateIssueUnderstanding({ ...clarify, description: 123 })).toBeNull()

    expect(validateIssueUnderstanding(null)).toBeNull()
    expect(validateIssueUnderstanding([])).toBeNull()
    expect(validateIssueUnderstanding('x')).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, extra: 1 })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, intent: 'NOPE' })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, type: 'OTHER' })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, keepPeers: 'yes' })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, clarification: 1 })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, suggestedTypes: ['OTHER'] })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, suggestedTypes: 'DAMAGED' })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, type: null })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, description: '   ' })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, clarification: '再选' })).toBeNull()
    expect(validateIssueUnderstanding({ ...clarify, clarification: '   ' })).toBeNull()
    expect(validateIssueUnderstanding({ ...clarify, type: 'DAMAGED' })).toBeNull()
    expect(validateIssueUnderstanding({ ...validDraft, suggestedTypes: [] })).toMatchObject({
      suggestedTypes: ['DAMAGED'],
    })
  })

  it('规则适配器直接返回离线结果，声明默认适配器名称', async () => {
    expect(ruleIssueAdapter.name).toBe(RULE_ADAPTER_NAME)
    expect(DEFAULT_ANALYZE_TIMEOUT_MS).toBe(3000)
    expect(await ruleIssueAdapter.parse('椅背断了')).toMatchObject({ type: 'DAMAGED' })
    const outcome = await analyzeIssueText('椅背断了，另外两个人尽量别动')
    expect(outcome).toMatchObject({ usedFallback: false, notice: null, source: 'RULE' })
    expect(outcome.understanding.keepPeers).toBe(true)
    const empty = await analyzeIssueText('   ')
    expect(empty).toMatchObject({ usedFallback: false, notice: null, source: 'RULE' })
    expect(empty.understanding.intent).toBe('EMPTY')
    const nonString = await analyzeIssueText(null as unknown as string)
    expect(nonString.understanding.intent).toBe('EMPTY')
  })

  it('外部适配器只收到脱敏文本，合法结构输出被采用', async () => {
    const parse = vi.fn(async (sanitized: string) => {
      expect(sanitized).not.toContain('13800138000')
      expect(sanitized).not.toContain('20231234')
      expect(sanitized).toContain('椅背断裂')
      return validDraft
    })
    const outcome = await analyzeIssueText('椅背断裂 电话13800138000 学号20231234', {
      adapter: { name: 'test-model', parse },
      timeoutMs: 50,
    })
    expect(parse).toHaveBeenCalledTimes(1)
    expect(outcome).toMatchObject({ usedFallback: false, notice: null, source: 'ADAPTER' })
    expect(outcome.understanding).toEqual(validDraft)
  })

  it('适配器异常、非法输出、超时均回退本地规则并提示核对', async () => {
    const expectedFallback = {
      usedFallback: true,
      notice: '智能整理暂不可用，已回退到本地规则；请核对分类与描述，也可直接手动修改。',
      source: 'FALLBACK_RULE',
    }
    const failed = await analyzeIssueText('椅背断了', {
      adapter: {
        name: 'broken',
        parse: async () => {
          throw new Error('模型不可用')
        },
      },
    })
    expect(failed).toMatchObject(expectedFallback)
    expect(failed.understanding).toMatchObject({ intent: 'CREATE_DRAFT', type: 'DAMAGED' })

    const invalid = await analyzeIssueText('椅背断了', {
      adapter: { name: 'invalid', parse: async () => ({ ...validDraft, extra: true }) },
    })
    expect(invalid).toMatchObject(expectedFallback)
    expect(invalid.understanding.type).toBe('DAMAGED')

    const synchronousThrow = await analyzeIssueText('插座不通电', {
      adapter: {
        name: 'throws-sync',
        parse: (() => {
          throw new Error('sync')
        }) as () => Promise<never>,
      },
    })
    expect(synchronousThrow).toMatchObject(expectedFallback)
    expect(synchronousThrow.understanding.type).toBe('FACILITY')
  })

  it('适配器超时使用硬超时回退，不使用固定等待', async () => {
    vi.useFakeTimers()
    try {
      const parse = vi.fn(() => new Promise<IssueUnderstanding>(() => {}))
      const pending = analyzeIssueText('这个位置用不了', {
        adapter: { name: 'slow', parse },
        timeoutMs: 30,
      })
      await vi.advanceTimersByTimeAsync(31)
      const outcome = await pending
      expect(parse).toHaveBeenCalledTimes(1)
      expect(outcome).toMatchObject({
        usedFallback: true,
        source: 'FALLBACK_RULE',
        notice: '智能整理暂不可用，已回退到本地规则；请核对分类与描述，也可直接手动修改。',
      })
      expect(outcome.understanding.clarification).toBe(
        '是桌椅坏了、周边设施有问题，还是图上与现场不符？',
      )
    } finally {
      vi.useRealTimers()
    }
  })

  it('非法 timeoutMs 回退默认 3000ms，迟到的模型结果不会改变已回退结果', async () => {
    vi.useFakeTimers()
    try {
      let resolveLate: (value: IssueUnderstanding) => void = () => {}
      const parse = vi.fn(
        () =>
          new Promise<IssueUnderstanding>(resolve => {
            resolveLate = resolve
          }),
      )
      const pending = analyzeIssueText('椅背断了', {
        adapter: { name: 'late', parse },
        timeoutMs: -1,
      })
      await vi.advanceTimersByTimeAsync(DEFAULT_ANALYZE_TIMEOUT_MS + 1)
      const outcome = await pending
      expect(outcome.source).toBe('FALLBACK_RULE')
      resolveLate({ ...validDraft, description: '迟到内容' })
      await vi.advanceTimersByTimeAsync(0)
      expect(outcome.understanding.description).toBe('椅背断裂，请检修')
    } finally {
      vi.useRealTimers()
    }
  })
})

afterEach(() => {
  vi.restoreAllMocks()
})

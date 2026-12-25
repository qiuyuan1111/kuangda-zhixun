import { describe, expect, it } from 'vitest'
import type { NoticeDetailResult } from './noticeApi'
import {
  buildScopePeriods,
  canConfirmNotice,
  formatDiffSummary,
  isoWeekdayFromDate,
  noticeStatusLabel,
  nowOffsetIsoInCampus,
  parseNoticeFilenameMetadata,
  rowStatusLabel,
  sourceTypeLabel,
  validatePatchNoticeRowForm,
  validateUploadNoticeForm,
} from './noticeRules'

function sampleDetail(overrides: Partial<NoticeDetailResult> = {}): NoticeDetailResult {
  return {
    notice: {
      noticeId: 'NTC-1',
      noticeVersion: null,
      taskId: 'TASK-1',
      roundId: 'R1',
      sourceType: 'ACADEMIC_EXCEL',
      date: '2026-12-24',
      buildingId: 'B2',
      venueCategory: '公用多媒体',
      periodPair: '3-4',
      status: 'PENDING_REVIEW',
      reviewVersion: 1,
      comparedNoticeVersion: null,
      isZeroEmptyList: false,
      unresolvedErrorCount: 0,
      capacityDiffCount: 0,
      diffSummary: { added: 1, removed: 0, seatCountChanged: 0, becameZero: false },
      capturedAt: '2026-12-24T10:00:00+08:00',
      reviewDueAt: '2026-12-24T11:00:00+08:00',
    },
    scope: {
      term: '2026-2027-1',
      campus: '南湖校区',
      week: 16,
      weekday: 4,
      buildingId: 'B2',
      venueCategory: '公用多媒体',
      periods: [3, 4],
    },
    expectedRowCount: 1,
    files: [],
    rows: [
      {
        rowId: 'ROW-1',
        rowNo: 1,
        rawVenueName: '博2-B204',
        rawSeatCountText: '110',
        draftVenueName: '博2-B204',
        matchedRoomId: 'B2-B204',
        academicSeatCount: 110,
        layoutCapacitySnapshot: 110,
        hasCapacityDiff: false,
        rowStatus: 'VALID',
        errorField: null,
        errorReason: null,
      },
    ],
    ...overrides,
  }
}

describe('noticeRules', () => {
  it('映射状态与来源文案', () => {
    expect(noticeStatusLabel('PENDING_REVIEW')).toBe('待审核')
    expect(noticeStatusLabel('PUBLISHED')).toBe('已发布')
    expect(rowStatusLabel('CORRECTED')).toBe('已修正')
    expect(sourceTypeLabel('WECHAT_IMAGE')).toBe('公众号备用图')
  })

  it('格式化差异摘要', () => {
    expect(formatDiffSummary(null, true)).toBe('合法空表（0 间）')
    expect(formatDiffSummary(null)).toBe('首次/无对比')
    expect(
      formatDiffSummary({ added: 2, removed: 1, seatCountChanged: 3, becameZero: false }),
    ).toBe('+2 / -1 / 容量变 3')
    expect(
      formatDiffSummary({ added: 0, removed: 0, seatCountChanged: 0, becameZero: false }),
    ).toBe('无变化')
  })

  it('校验 CONFIRM 发布门槛', () => {
    expect(canConfirmNotice(sampleDetail()).allowed).toBe(true)

    const withErr = sampleDetail()
    withErr.notice.unresolvedErrorCount = 1
    expect(canConfirmNotice(withErr).allowed).toBe(false)

    const published = sampleDetail()
    published.notice.status = 'PUBLISHED'
    expect(canConfirmNotice(published).allowed).toBe(false)

    const emptyWechat = sampleDetail({ rows: [] })
    emptyWechat.notice.sourceType = 'WECHAT_IMAGE'
    expect(canConfirmNotice(emptyWechat).allowed).toBe(false)

    const zeroExcel = sampleDetail({ rows: [] })
    zeroExcel.notice.isZeroEmptyList = true
    expect(canConfirmNotice(zeroExcel).allowed).toBe(true)
  })

  it('解析双节段并校验上传与修正表单', () => {
    expect(buildScopePeriods('3-4')).toEqual([3, 4])
    expect(buildScopePeriods('11-12')).toEqual([11, 12])
    expect(() => buildScopePeriods('3-5')).toThrow()

    const fakeFile = new File(['abc'], 'raw.xlsx')
    expect(
      validateUploadNoticeForm({
        file: fakeFile,
        sourceType: 'ACADEMIC_EXCEL',
        date: '2026-12-24',
        term: '2026-2027-1',
        campus: '南湖校区',
        week: 16,
        weekday: 4,
        buildingId: 'B2',
        venueCategory: '公用多媒体',
        periodPair: '3-4',
      }),
    ).toBeNull()
    expect(
      validateUploadNoticeForm({
        file: null,
        sourceType: 'ACADEMIC_EXCEL',
        date: '2026-12-24',
        term: '2026-2027-1',
        campus: '南湖校区',
        week: 16,
        weekday: 4,
        buildingId: 'B2',
        venueCategory: '公用多媒体',
        periodPair: '3-4',
      }),
    ).toContain('文件')

    expect(
      validatePatchNoticeRowForm({
        correctionReason: '',
        draftVenueName: '博2-B204',
        matchedRoomId: 'B2-B204',
        academicSeatCount: '110',
      }),
    ).toContain('修正原因')
    expect(
      validatePatchNoticeRowForm({
        correctionReason: '修正OCR错误',
        draftVenueName: '博2-B204',
        matchedRoomId: 'B2-B204',
        academicSeatCount: '110',
      }),
    ).toBeNull()
    expect(
      validatePatchNoticeRowForm({
        correctionReason: '修正座位数',
        draftVenueName: '',
        matchedRoomId: '',
        academicSeatCount: '-1',
      }),
    ).toContain('非负整数')
  })

  it('生成带秒偏移时间戳与星期', () => {
    const iso = nowOffsetIsoInCampus(new Date('2026-12-24T02:03:04Z'))
    expect(iso).toBe('2026-12-24T10:03:04+08:00')
    expect(isoWeekdayFromDate('2026-12-24')).toBe(4)
  })

  it('从文件名解析教务公告范围元数据并过滤不存在楼栋', () => {
    const buildings = [
      { buildingId: 'B1', buildingName: '博学楼1号楼' },
      { buildingId: 'B2', buildingName: '博学楼2号楼' },
      { buildingId: 'B4', buildingName: '博学楼4号楼' },
    ]

    expect(parseNoticeFilenameMetadata('2026-12-24_博1_1-2_公用多媒体.xlsx', buildings)).toEqual({
      sourceType: 'ACADEMIC_EXCEL',
      date: '2026-12-24',
      weekday: 4,
      buildingId: 'B1',
      periodPair: '1-2',
      venueCategory: '公用多媒体',
    })

    expect(
      parseNoticeFilenameMetadata(
        '2026-12-16_博4_5-6_公用多媒体_LIVE-VERIFY-1797388005473.xlsx',
        buildings,
      ),
    ).toEqual({
      sourceType: 'ACADEMIC_EXCEL',
      date: '2026-12-16',
      weekday: 3,
      buildingId: 'B4',
      periodPair: '5-6',
      venueCategory: '公用多媒体',
    })

    expect(parseNoticeFilenameMetadata('2026-12-24_B2_9-10.png', buildings)).toEqual({
      sourceType: 'WECHAT_IMAGE',
      date: '2026-12-24',
      weekday: 4,
      buildingId: 'B2',
      periodPair: '9-10',
    })

    expect(parseNoticeFilenameMetadata('raw.xlsx', buildings)).toEqual({
      sourceType: 'ACADEMIC_EXCEL',
    })

    expect(parseNoticeFilenameMetadata('2026-12-24_博9_3-4_公用多媒体.xlsx', buildings)).toEqual({
      sourceType: 'ACADEMIC_EXCEL',
      date: '2026-12-24',
      weekday: 4,
      periodPair: '3-4',
      venueCategory: '公用多媒体',
    })

    expect(parseNoticeFilenameMetadata('2026-02-30_博1_1-2_公用多媒体.xlsx', buildings)).toEqual({
      sourceType: 'ACADEMIC_EXCEL',
      buildingId: 'B1',
      periodPair: '1-2',
      venueCategory: '公用多媒体',
    })
  })
})

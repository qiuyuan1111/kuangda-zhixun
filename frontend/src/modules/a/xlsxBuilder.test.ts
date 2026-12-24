import { describe, expect, it } from 'vitest'
import {
  buildAcademicNoticeXlsx,
  deriveAcademicBuildingCode,
  deriveAcademicVenueName,
} from './xlsxBuilder'

describe('xlsxBuilder', () => {
  it('正确转换楼栋编码与教务场地名', () => {
    expect(deriveAcademicBuildingCode('B2')).toBe('博2')
    expect(deriveAcademicBuildingCode('b10')).toBe('博10')
    expect(deriveAcademicBuildingCode('CUSTOM')).toBe('CUSTOM')
    expect(deriveAcademicVenueName('B2', 'B204')).toBe('博2-B204')
    expect(deriveAcademicVenueName('B4', 'C104')).toBe('博4-C104')
  })

  it('生成含标准表头、数据与 XML 转义的合法 ZIP/XLSX 字节', () => {
    const bytes = buildAcademicNoticeXlsx([
      {
        venueCode: '博2-B204',
        venueName: '博2-B204',
        campus: '南湖校区',
        venueCategory: '公用多媒体',
        seatCount: 110,
        buildingCode: '博2',
        floor: 2,
      },
      {
        venueCode: '博2-A<1>&"',
        venueName: "博2-A'1",
        campus: '南湖校区',
        venueCategory: '公用多媒体',
        seatCount: 80,
        buildingCode: '博2',
        floor: 1,
      },
    ])

    // ZIP local file header: PK\x03\x04
    expect(Array.from(bytes.slice(0, 4))).toEqual([0x50, 0x4b, 0x03, 0x04])
    // ZIP end of central directory signature: PK\x05\x06
    const eocdSlice = bytes.slice(bytes.length - 22, bytes.length - 18)
    expect(Array.from(eocdSlice)).toEqual([0x50, 0x4b, 0x05, 0x06])

    const decoded = new TextDecoder().decode(bytes)
    expect(decoded).toContain('[Content_Types].xml')
    expect(decoded).toContain('xl/worksheets/sheet1.xml')
    expect(decoded).toContain('场地名称')
    expect(decoded).toContain('座位数')
    expect(decoded).toContain('博2-B204')
    expect(decoded).toContain('<v>110</v>')
    expect(decoded).toContain('博2-A&lt;1&gt;&amp;&quot;')
    expect(decoded).toContain('博2-A&apos;1')
  })

  it('空行数组仍能生成包含表头的合法空表', () => {
    const bytes = buildAcademicNoticeXlsx([])
    expect(Array.from(bytes.slice(0, 4))).toEqual([0x50, 0x4b, 0x03, 0x04])
    const decoded = new TextDecoder().decode(bytes)
    expect(decoded).toContain('场地名称')
    expect(decoded).toContain('座位数')
    expect(decoded).not.toContain('<row r="2">')
  })
})

/**
 * 零依赖最小合法 OOXML (.xlsx) 生成器（纯前端将人工核对清单封装为教务标准格式）。
 * 采用 ZIP STORE（无压缩）+ IEEE CRC-32 + UTF-8 标志位（0x0800）+ inlineStr 单元格，
 * 兼容 Apache POI 5.x、openpyxl 与 Excel/WPS。
 */

export interface AcademicNoticeRowInput {
  venueCode: string
  venueName: string
  campus: string
  venueCategory: string
  seatCount: number
  buildingCode: string
  floor: number
}

const HEADERS = ['场地编号', '场地名称', '校区', '场地类别', '座位数', '楼号', '楼层号'] as const

const CRC32_TABLE = buildCrc32Table()

function buildCrc32Table(): Uint32Array {
  const table = new Uint32Array(256)
  for (let i = 0; i < 256; i++) {
    let value = i
    for (let bit = 0; bit < 8; bit++) {
      value = (value & 1) !== 0 ? 0xedb88320 ^ (value >>> 1) : value >>> 1
    }
    table[i] = value >>> 0
  }
  return table
}

function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff
  for (let i = 0; i < bytes.length; i++) {
    crc = CRC32_TABLE[(crc ^ bytes[i]!) & 0xff]! ^ (crc >>> 8)
  }
  return (crc ^ 0xffffffff) >>> 0
}

function escapeXml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;')
}

function columnLetter(index: number): string {
  let current = index + 1
  let result = ''
  while (current > 0) {
    const remainder = (current - 1) % 26
    result = String.fromCharCode(65 + remainder) + result
    current = Math.floor((current - 1) / 26)
  }
  return result
}

function inlineStrCell(ref: string, text: string): string {
  return `<c r="${ref}" t="inlineStr"><is><t xml:space="preserve">${escapeXml(text)}</t></is></c>`
}

function numberCell(ref: string, value: number): string {
  const normalized = Number.isFinite(value) ? Math.max(0, Math.trunc(value)) : 0
  return `<c r="${ref}"><v>${normalized}</v></c>`
}

function buildSheetXml(rows: AcademicNoticeRowInput[]): string {
  const headerCells = HEADERS.map((label, colIdx) =>
    inlineStrCell(`${columnLetter(colIdx)}1`, label),
  ).join('')
  const xmlRows = [`<row r="1">${headerCells}</row>`]

  for (let i = 0; i < rows.length; i++) {
    const row = rows[i]!
    const rowNo = i + 2
    const cells = [
      inlineStrCell(`A${rowNo}`, row.venueCode),
      inlineStrCell(`B${rowNo}`, row.venueName),
      inlineStrCell(`C${rowNo}`, row.campus),
      inlineStrCell(`D${rowNo}`, row.venueCategory),
      numberCell(`E${rowNo}`, row.seatCount),
      inlineStrCell(`F${rowNo}`, row.buildingCode),
      numberCell(`G${rowNo}`, row.floor),
    ].join('')
    xmlRows.push(`<row r="${rowNo}">${cells}</row>`)
  }

  return (
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
    `<sheetData>${xmlRows.join('')}</sheetData>` +
    '</worksheet>'
  )
}

interface ZipEntry {
  name: string
  data: Uint8Array
}

function writeUint16LE(view: DataView, offset: number, value: number): void {
  view.setUint16(offset, value & 0xffff, true)
}

function writeUint32LE(view: DataView, offset: number, value: number): void {
  view.setUint32(offset, value >>> 0, true)
}

function createZipArchive(entries: ZipEntry[]): Uint8Array {
  const encoder = new TextEncoder()
  const localChunks: Uint8Array[] = []
  const centralChunks: Uint8Array[] = []
  let localOffset = 0
  let centralSize = 0

  for (const entry of entries) {
    const nameBytes = encoder.encode(entry.name)
    const data = entry.data
    const checksum = crc32(data)

    const localHeader = new Uint8Array(30 + nameBytes.length)
    const localView = new DataView(localHeader.buffer)
    writeUint32LE(localView, 0, 0x04034b50) // local file header signature
    writeUint16LE(localView, 4, 20) // version needed: 2.0
    writeUint16LE(localView, 6, 0x0800) // UTF-8 filename flag
    writeUint16LE(localView, 8, 0) // compression method: STORE
    writeUint16LE(localView, 10, 0) // mod time
    writeUint16LE(localView, 12, 0x5421) // mod date (2022-01-01)
    writeUint32LE(localView, 14, checksum)
    writeUint32LE(localView, 18, data.length)
    writeUint32LE(localView, 22, data.length)
    writeUint16LE(localView, 26, nameBytes.length)
    writeUint16LE(localView, 28, 0)
    localHeader.set(nameBytes, 30)

    localChunks.push(localHeader, data)

    const centralHeader = new Uint8Array(46 + nameBytes.length)
    const centralView = new DataView(centralHeader.buffer)
    writeUint32LE(centralView, 0, 0x02014b50) // central directory signature
    writeUint16LE(centralView, 4, 20) // version made by
    writeUint16LE(centralView, 6, 20) // version needed
    writeUint16LE(centralView, 8, 0x0800) // UTF-8 filename flag
    writeUint16LE(centralView, 10, 0) // STORE
    writeUint16LE(centralView, 12, 0)
    writeUint16LE(centralView, 14, 0x5421)
    writeUint32LE(centralView, 16, checksum)
    writeUint32LE(centralView, 20, data.length)
    writeUint32LE(centralView, 24, data.length)
    writeUint16LE(centralView, 28, nameBytes.length)
    writeUint16LE(centralView, 30, 0)
    writeUint16LE(centralView, 32, 0)
    writeUint16LE(centralView, 34, 0)
    writeUint16LE(centralView, 36, 0)
    writeUint32LE(centralView, 38, 0)
    writeUint32LE(centralView, 42, localOffset)
    centralHeader.set(nameBytes, 46)

    centralChunks.push(centralHeader)
    localOffset += localHeader.length + data.length
    centralSize += centralHeader.length
  }

  const eocd = new Uint8Array(22)
  const eocdView = new DataView(eocd.buffer)
  writeUint32LE(eocdView, 0, 0x06054b50) // end of central directory signature
  writeUint16LE(eocdView, 4, 0)
  writeUint16LE(eocdView, 6, 0)
  writeUint16LE(eocdView, 8, entries.length)
  writeUint16LE(eocdView, 10, entries.length)
  writeUint32LE(eocdView, 12, centralSize)
  writeUint32LE(eocdView, 16, localOffset)
  writeUint16LE(eocdView, 20, 0)

  const totalSize = localOffset + centralSize + eocd.length
  const output = new Uint8Array(totalSize)
  let cursor = 0
  for (const chunk of localChunks) {
    output.set(chunk, cursor)
    cursor += chunk.length
  }
  for (const chunk of centralChunks) {
    output.set(chunk, cursor)
    cursor += chunk.length
  }
  output.set(eocd, cursor)
  return output
}

/** 将系统楼栋编码（如 B2）转换为教务楼号（如 博2）；未知格式原样返回。 */
export function deriveAcademicBuildingCode(buildingId: string): string {
  const trimmed = buildingId.trim()
  const match = /^B(\d{1,2})$/i.exec(trimmed)
  return match ? `博${Number(match[1])}` : trimmed
}

/** 将系统楼栋编码与教室号拼装为矿大教务场地名（如 B2 + B204 -> 博2-B204）。 */
export function deriveAcademicVenueName(buildingId: string, roomNo: string): string {
  const buildingCode = deriveAcademicBuildingCode(buildingId)
  return `${buildingCode}-${roomNo.trim()}`
}

/** 生成可被 Apache POI / openpyxl / Excel 正常读取的标准教务空教室 .xlsx 字节数组。 */
export function buildAcademicNoticeXlsx(rows: AcademicNoticeRowInput[]): Uint8Array {
  const encoder = new TextEncoder()

  const contentTypesXml =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">' +
    '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>' +
    '<Default Extension="xml" ContentType="application/xml"/>' +
    '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>' +
    '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>' +
    '<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>' +
    '</Types>'

  const rootRelsXml =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
    '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>' +
    '</Relationships>'

  const workbookXml =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" ' +
    'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">' +
    '<sheets><sheet name="sheet1" sheetId="1" r:id="rId1"/></sheets>' +
    '</workbook>'

  const workbookRelsXml =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
    '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>' +
    '<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>' +
    '</Relationships>'

  const stylesXml =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
    '<fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>' +
    '<fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>' +
    '<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>' +
    '<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>' +
    '<cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs>' +
    '<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>' +
    '</styleSheet>'

  const sheetXml = buildSheetXml(rows)

  return createZipArchive([
    { name: '[Content_Types].xml', data: encoder.encode(contentTypesXml) },
    { name: '_rels/.rels', data: encoder.encode(rootRelsXml) },
    { name: 'xl/workbook.xml', data: encoder.encode(workbookXml) },
    { name: 'xl/_rels/workbook.xml.rels', data: encoder.encode(workbookRelsXml) },
    { name: 'xl/styles.xml', data: encoder.encode(stylesXml) },
    { name: 'xl/worksheets/sheet1.xml', data: encoder.encode(sheetXml) },
  ])
}

package cn.edu.cumt.campus.resource.infrastructure.excel;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 教务 Excel (.xlsx) 校验、解析与带“查询信息”工作表副本生成器。
 * 严格对齐 BR-A-008 / BR-A-013 / BR-A-018 / BR-A-019 与 TC-A-005 / TC-A-017 / TC-A-022 / TC-A-023。
 */
@Component
public class AcademicExcelProcessor {

    public static final String COL_VENUE_NAME = "场地名称";
    public static final String COL_SEAT_COUNT = "座位数";
    public static final String QUERY_INFO_SHEET = "查询信息";

    private static final List<String> STANDARD_18_HEADERS = List.of(
            "场地编号", "场地名称", "校区", "场地类别", "座位数", "考试座位数",
            "楼号", "楼层号", "场地借用类型", "场地备注信息", "场地管理员", "使用部门",
            "使用班级", "场地二级类别", "建筑面积", "托管部门", "是否可借用", "是否可排课"
    );

    public record ParsedRow(int rowNo, String rawVenueName, String rawSeatCountText) {
    }

    public record ParsedWorkbook(List<String> headers, List<ParsedRow> rows) {
        public boolean isZeroEmptyList() {
            return rows.isEmpty();
        }
    }

    public record QueryInfoMeta(
            String taskId,
            String targetDate,
            String term,
            int week,
            int weekday,
            String campus,
            String buildingId,
            String buildingCode,
            String venueCategory,
            String periodPair,
            String capturedAt,
            Integer expectedRowCount
    ) {
        public String buildAnnotatedFilename() {
            String buildingLabel = (buildingCode != null && !buildingCode.isBlank()) ? buildingCode : buildingId;
            return String.format("%s_%s_%s_%s_%s.xlsx",
                    targetDate, buildingLabel, periodPair, venueCategory, taskId);
        }
    }

    /**
     * 读取教务原件明细表：
     * - 忽略“查询信息”工作表；
     * - 通过迭代真实单元格规避空表声明 dimension=A1 导致的漏读（TC-A-017）；
     * - 按列名定位“场地名称”与“座位数”（不依赖列序，TC-A-005）。
     */
    public ParsedWorkbook parseOriginal(byte[] excelBytes) {
        if (excelBytes == null || excelBytes.length == 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "教务 Excel 文件为空");
        }
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(excelBytes))) {
            Sheet dataSheet = findDetailSheet(wb);
            if (dataSheet == null) {
                throw new BizException(ErrorCode.BAD_REQUEST, "Excel 中未找到有效明细工作表");
            }

            DataFormatter formatter = new DataFormatter();
            Iterator<Row> rowIterator = dataSheet.rowIterator();
            if (!rowIterator.hasNext()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "教务 Excel 缺少表头行");
            }

            Row headerRow = rowIterator.next();
            Map<String, Integer> headerIndex = new LinkedHashMap<>();
            List<String> headers = new ArrayList<>();
            for (Cell cell : headerRow) {
                String text = formatter.formatCellValue(cell).trim();
                if (!text.isEmpty()) {
                    headerIndex.putIfAbsent(text, cell.getColumnIndex());
                    headers.add(text);
                }
            }

            Integer venueCol = headerIndex.get(COL_VENUE_NAME);
            Integer seatCol = headerIndex.get(COL_SEAT_COUNT);
            if (venueCol == null || seatCol == null) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "教务 Excel 缺少必需列（需同时包含“场地名称”与“座位数”），实际表头: " + headers);
            }

            List<ParsedRow> rows = new ArrayList<>();
            int seq = 0;
            while (rowIterator.hasNext()) {
                Row row = rowIterator.next();
                if (isRowBlank(row, formatter)) {
                    continue;
                }
                seq++;
                String venue = readCellText(row, venueCol, formatter);
                String seat = readCellText(row, seatCol, formatter);
                rows.add(new ParsedRow(seq, venue, seat));
            }
            return new ParsedWorkbook(headers, rows);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "教务 Excel 文件不可读或格式非法: " + ex.getMessage());
        }
    }

    /**
     * 校验页面结果总条数与明细行数是否一致（BR-A-019 / TC-A-023 / TC-A-017）。
     */
    public void verifyExpectedRowCount(ParsedWorkbook parsed, Integer expectedRowCount) {
        if (expectedRowCount == null) {
            return;
        }
        int actual = parsed.rows().size();
        if (actual != expectedRowCount) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    String.format("教务明细行数与页面结果总数不符（页面=%d，Excel=%d），疑似缺页或截断", expectedRowCount, actual));
        }
    }

    /**
     * 复制原件（原样保留原表和单元格）并新增可见“查询信息”工作表（BR-A-018）。
     */
    public byte[] buildAnnotatedCopy(byte[] originalBytes, QueryInfoMeta meta) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(originalBytes));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            int existingIdx = wb.getSheetIndex(QUERY_INFO_SHEET);
            if (existingIdx >= 0) {
                wb.removeSheetAt(existingIdx);
            }
            Sheet infoSheet = wb.createSheet(QUERY_INFO_SHEET);
            wb.setSheetHidden(wb.getSheetIndex(infoSheet), false);

            List<String[]> kv = List.of(
                    new String[]{"字段", "值"},
                    new String[]{"taskId", safe(meta.taskId())},
                    new String[]{"targetDate", safe(meta.targetDate())},
                    new String[]{"term", safe(meta.term())},
                    new String[]{"week", String.valueOf(meta.week())},
                    new String[]{"weekday", String.valueOf(meta.weekday())},
                    new String[]{"campus", safe(meta.campus())},
                    new String[]{"buildingId", safe(meta.buildingId())},
                    new String[]{"buildingCode", safe(meta.buildingCode())},
                    new String[]{"venueCategory", safe(meta.venueCategory())},
                    new String[]{"periodPair", safe(meta.periodPair())},
                    new String[]{"capturedAt", safe(meta.capturedAt())},
                    new String[]{
                            "expectedRowCount",
                            meta.expectedRowCount() == null ? "" : String.valueOf(meta.expectedRowCount())
                    }
            );
            for (int i = 0; i < kv.size(); i++) {
                Row row = infoSheet.createRow(i);
                row.createCell(0).setCellValue(kv.get(i)[0]);
                row.createCell(1).setCellValue(kv.get(i)[1]);
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("生成带查询信息的 Excel 副本失败", e);
        }
    }

    /**
     * 读取上传副本中的“查询信息”工作表键值，用于 IF-A-07 核对文件归属（TC-A-022）。
     */
    public Map<String, String> parseQueryInfoSheet(byte[] annotatedBytes) {
        if (annotatedBytes == null || annotatedBytes.length == 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "上传副本 annotatedFile 为空");
        }
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(annotatedBytes))) {
            Sheet infoSheet = wb.getSheet(QUERY_INFO_SHEET);
            if (infoSheet == null) {
                throw new BizException(ErrorCode.BAD_REQUEST, "Excel 副本缺少“查询信息”工作表");
            }
            DataFormatter formatter = new DataFormatter();
            Map<String, String> result = new LinkedHashMap<>();
            for (Row row : infoSheet) {
                if (row.getRowNum() == 0) {
                    continue;
                }
                String k = readCellText(row, 0, formatter);
                String v = readCellText(row, 1, formatter);
                if (!k.isEmpty()) {
                    result.put(k, v);
                }
            }
            return result;
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "Excel 副本不可读: " + ex.getMessage());
        }
    }

    /**
     * 工具方法：构造与正方教务 18 列导出格式一致的 .xlsx 样表（供 Mock 采集器与测试使用）。
     */
    public byte[] buildStandardSampleWorkbook(String campus, String buildingCode, String venueCategory,
                                              List<SampleRoomRow> rows) {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Sheet1");
            Row header = sheet.createRow(0);
            for (int c = 0; c < STANDARD_18_HEADERS.size(); c++) {
                header.createCell(c).setCellValue(STANDARD_18_HEADERS.get(c));
            }
            for (int i = 0; i < rows.size(); i++) {
                SampleRoomRow r = rows.get(i);
                Row row = sheet.createRow(i + 1);
                row.createCell(0).setCellValue(r.venueName());
                row.createCell(1).setCellValue(r.venueName());
                row.createCell(2).setCellValue(campus);
                row.createCell(3).setCellValue(venueCategory);
                row.createCell(4).setCellValue(r.seatCountText());
                row.createCell(5).setCellValue(r.examSeatCountText() == null ? "" : r.examSeatCountText());
                row.createCell(6).setCellValue(buildingCode);
                row.createCell(7).setCellValue(String.valueOf(r.floorNo()));
                row.createCell(16).setCellValue("是");
                row.createCell(17).setCellValue("是");
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("构造样表失败", e);
        }
    }

    public record SampleRoomRow(String venueName, String seatCountText, String examSeatCountText, int floorNo) {
    }

    private Sheet findDetailSheet(Workbook wb) {
        for (int i = 0; i < wb.getNumberOfSheets(); i++) {
            Sheet s = wb.getSheetAt(i);
            if (!QUERY_INFO_SHEET.equals(s.getSheetName())) {
                return s;
            }
        }
        return null;
    }

    private boolean isRowBlank(Row row, DataFormatter formatter) {
        for (Cell cell : row) {
            if (!formatter.formatCellValue(cell).trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private String readCellText(Row row, int colIdx, DataFormatter formatter) {
        Cell cell = row.getCell(colIdx, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        return cell == null ? "" : formatter.formatCellValue(cell).trim();
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }
}

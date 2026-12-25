package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 覆盖 TC-A-005 / TC-A-017 / TC-A-022 / TC-A-023 以及正方教务位掩码映射。
 */
class AcademicExcelProcessorTest {

    private final AcademicExcelProcessor processor = new AcademicExcelProcessor();

    @Test
    void shouldEncodeZfWeekAndPeriodBitmasksAccurately() {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 14, 3, "B1", "公用多媒体", List.of(5, 6));
        assertThat(scope.toZfYearCode()).isEqualTo("2026");
        assertThat(scope.toZfTermCode()).isEqualTo("3");
        assertThat(scope.toZfWeekBitmask()).isEqualTo(8192);
        assertThat(scope.toZfPeriodBitmask()).isEqualTo(48);
        assertThat(scope.toPeriodPair()).isEqualTo("5-6");
    }

    @Test
    void shouldAcceptZeroRowEmptyTableWithValidHeaders_TC_A_017() {
        byte[] emptyTable = processor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体", List.of());
        AcademicExcelProcessor.ParsedWorkbook parsed = processor.parseOriginal(emptyTable);

        assertThat(parsed.isZeroEmptyList()).isTrue();
        assertThat(parsed.headers()).contains("场地名称", "座位数");
        assertThatCode(() -> processor.verifyExpectedRowCount(parsed, 0)).doesNotThrowAnyException();

        // 若页面已知总数 > 0 而 Excel 为空，应判定为不完整导出（BR-A-013 / BR-A-019）
        assertThatThrownBy(() -> processor.verifyExpectedRowCount(parsed, 8))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void shouldBuildAndParseAnnotatedCopyWithQueryInfoSheet_TC_A_022() {
        byte[] raw = processor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体", List.of(
                new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3),
                new AcademicExcelProcessor.SampleRoomRow("博2-C102", "333", "", 1)
        ));
        AcademicExcelProcessor.QueryInfoMeta meta = new AcademicExcelProcessor.QueryInfoMeta(
                "TASK-20261205-2100-B2-34", "2026-12-06", "2026-2027-1",
                14, 7, "南湖校区", "B2", "博2", "公用多媒体",
                "3-4", "2026-12-05T21:00:10+08:00", 2
        );
        assertThat(meta.buildAnnotatedFilename())
                .isEqualTo("2026-12-06_博2_3-4_公用多媒体_TASK-20261205-2100-B2-34.xlsx");

        byte[] copy = processor.buildAnnotatedCopy(raw, meta);

        // “查询信息”工作表不参与明细行数计数（TC-A-005）
        AcademicExcelProcessor.ParsedWorkbook parsedFromCopy = processor.parseOriginal(copy);
        assertThat(parsedFromCopy.rows()).hasSize(2);
        assertThat(parsedFromCopy.rows().get(0).rawVenueName()).isEqualTo("博2-A302");
        assertThat(parsedFromCopy.rows().get(0).rawSeatCountText()).isEqualTo("110");

        Map<String, String> queryInfo = processor.parseQueryInfoSheet(copy);
        assertThat(queryInfo)
                .containsEntry("taskId", "TASK-20261205-2100-B2-34")
                .containsEntry("targetDate", "2026-12-06")
                .containsEntry("buildingId", "B2")
                .containsEntry("periodPair", "3-4");
    }
}

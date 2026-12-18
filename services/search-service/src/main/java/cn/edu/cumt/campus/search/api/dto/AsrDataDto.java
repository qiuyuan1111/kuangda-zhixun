package cn.edu.cumt.campus.search.api.dto;

/**
 * IF-C-03 转写成功数据（contracts/openapi/module-c.yaml AsrData，additionalProperties=false）。
 * 仅回显供学生确认或修改，不自动提交寻座。
 */
public record AsrDataDto(String text, double confidence, int durationMs) {
}
package cn.edu.cumt.campus.search.domain.model;

/**
 * ASR 统一转写结果（与具体语音服务解耦，NFR-C-012）。
 */
public record AsrTranscript(String text, double confidence, int durationMs) {
}
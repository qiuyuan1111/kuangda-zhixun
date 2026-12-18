package cn.edu.cumt.campus.search.domain.exception;

/**
 * 音频可解码但未识别出文本，由应用层映射为 40001。
 */
public class AsrEmptyTranscriptException extends RuntimeException {

    public AsrEmptyTranscriptException(String message) {
        super(message);
    }
}
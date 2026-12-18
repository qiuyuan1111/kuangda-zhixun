package cn.edu.cumt.campus.search.domain.exception;

/**
 * 音频不可解码/格式不支持等无效音频，由应用层映射为 40001。
 */
public class AsrInvalidAudioException extends RuntimeException {

    public AsrInvalidAudioException(String message) {
        super(message);
    }

    public AsrInvalidAudioException(String message, Throwable cause) {
        super(message, cause);
    }
}
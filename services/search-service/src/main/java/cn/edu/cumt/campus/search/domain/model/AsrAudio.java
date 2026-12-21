package cn.edu.cumt.campus.search.domain.model;

/**
 * 已通过基础校验的语音输入（IF-C-03）：音频字节 + 解码后时长 + 原始元数据。
 * 仅用于单次请求内存处理，不落盘、不入库。
 */
public record AsrAudio(byte[] audio, String contentType, String fileName, int durationMs) {

    public AsrAudio {
        audio = audio == null ? null : audio.clone();
    }

    @Override
    public byte[] audio() {
        return audio == null ? null : audio.clone();
    }
}
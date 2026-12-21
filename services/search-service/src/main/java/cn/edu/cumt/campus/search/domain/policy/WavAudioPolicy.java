package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;

import java.nio.charset.StandardCharsets;

/**
 * IF-C-03 音频基础校验：只接受 16 kHz、单声道、PCM WAV（推荐容器），解码后时长 ≤10 秒。
 * 格式/空文件/不可解码/超时长统一按契约返回 40001，由应用层转译，不依赖具体 ASR 厂商。
 */
public final class WavAudioPolicy {

    private static final int RIFF_HEADER_MIN = 12;
    private static final int REQUIRED_SAMPLE_RATE = 16_000;
    private static final int REQUIRED_CHANNELS = 1;
    private static final int MAX_DURATION_MS = 10_000;

    private WavAudioPolicy() {
    }

    /**
     * 解析并校验 WAV/PCM 音频，返回解码后的时长（毫秒，1~10000）。
     */
    public static int parseDurationMs(byte[] bytes) {
        if (bytes == null || bytes.length < RIFF_HEADER_MIN) {
            throw badRequest("音频为空或不是可解码的 WAV/PCM 文件");
        }
        if (!"RIFF".equals(ascii(bytes, 0, 4)) || !"WAVE".equals(ascii(bytes, 8, 4))) {
            throw badRequest("音频格式不支持，请上传 16 kHz 单声道 WAV/PCM");
        }

        boolean fmtFound = false;
        boolean dataFound = false;
        int formatTag = -1;
        int channels = -1;
        int sampleRate = -1;
        long byteRate = -1;
        int blockAlign = -1;
        int bitsPerSample = -1;
        long dataSize = -1;

        int offset = RIFF_HEADER_MIN;
        while (offset + 8 <= bytes.length) {
            String chunkId = ascii(bytes, offset, 4);
            long chunkSize = readLe32(bytes, offset + 4);
            long bodyStart = offset + 8L;
            if (chunkSize < 0 || bodyStart + chunkSize > bytes.length) {
                throw badRequest("音频文件损坏或不完整");
            }
            if ("fmt ".equals(chunkId)) {
                if (chunkSize < 16) {
                    throw badRequest("音频格式信息不完整");
                }
                formatTag = readLe16(bytes, (int) bodyStart);
                channels = readLe16(bytes, (int) bodyStart + 2);
                sampleRate = (int) readLe32(bytes, (int) bodyStart + 4);
                byteRate = readLe32(bytes, (int) bodyStart + 8);
                blockAlign = readLe16(bytes, (int) bodyStart + 12);
                bitsPerSample = readLe16(bytes, (int) bodyStart + 14);
                fmtFound = true;
            } else if ("data".equals(chunkId)) {
                dataSize = chunkSize;
                dataFound = true;
                break;
            }
            long next = bodyStart + chunkSize + (chunkSize & 1L);
            if (next <= offset) {
                throw badRequest("音频文件损坏或不完整");
            }
            offset = (int) next;
        }

        if (!fmtFound || !dataFound) {
            throw badRequest("音频文件缺少格式或数据块");
        }
        if (formatTag != 1) {
            throw badRequest("音频编码不支持，请上传 PCM WAV");
        }
        if (channels != REQUIRED_CHANNELS) {
            throw badRequest("音频必须为单声道（16 kHz）");
        }
        if (sampleRate != REQUIRED_SAMPLE_RATE) {
            throw badRequest("音频采样率必须为 16 kHz");
        }
        if (bitsPerSample != 8 && bitsPerSample != 16 && bitsPerSample != 24 && bitsPerSample != 32) {
            throw badRequest("音频位深不支持（支持 8/16/24/32 bit PCM）");
        }
        if (dataSize <= 0) {
            throw badRequest("音频为空或不可解码");
        }
        int bytesPerSample = bitsPerSample / 8;
        long frameBytes = (long) channels * bytesPerSample;
        if (blockAlign != frameBytes) {
            throw badRequest("音频块对齐非法或不可解码");
        }
        if (byteRate != (long) sampleRate * frameBytes) {
            throw badRequest("音频字节率非法或不可解码");
        }
        if (dataSize % frameBytes != 0) {
            throw badRequest("音频数据长度不足一个完整 PCM 采样帧，无法解码");
        }
        long durationMs = (long) Math.ceil(dataSize * 1000.0 / byteRate);
        if (durationMs <= 0) {
            throw badRequest("音频为空或不可解码");
        }
        if (durationMs > MAX_DURATION_MS) {
            throw badRequest("音频时长超过 10 秒，请重录或改用文字输入");
        }
        return (int) durationMs;
    }

    private static BizException badRequest(String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message);
    }

    private static String ascii(byte[] bytes, int offset, int length) {
        return new String(bytes, offset, length, StandardCharsets.US_ASCII);
    }

    private static int readLe16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8);
    }

    private static long readLe32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFFL)
                | ((bytes[offset + 1] & 0xFFL) << 8)
                | ((bytes[offset + 2] & 0xFFL) << 16)
                | ((bytes[offset + 3] & 0xFFL) << 24);
    }
}
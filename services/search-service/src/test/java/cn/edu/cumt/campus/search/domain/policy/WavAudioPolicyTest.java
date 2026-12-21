package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * IF-C-03 音频边界（API-C-T030/T033/T034）：16 kHz、单声道、PCM WAV，解码后 1~10000 ms。
 */
class WavAudioPolicyTest {

    static byte[] wav(int sampleRate, int channels, int bits, int dataBytes) {
        int bytesPerSample = bits / 8;
        int blockAlign = channels * bytesPerSample;
        int byteRate = sampleRate * blockAlign;
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(36 + dataBytes);
        buffer.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buffer.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(16);
        buffer.putShort((short) 1);
        buffer.putShort((short) channels);
        buffer.putInt(sampleRate);
        buffer.putInt(byteRate);
        buffer.putShort((short) blockAlign);
        buffer.putShort((short) bits);
        buffer.put("data".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(dataBytes);
        return buffer.array();
    }

    private static byte[] wav16kMono16Bit(int dataBytes) {
        return wav(16000, 1, 16, dataBytes);
    }

    @Test
    void validWavDurationIsDecodedFromPcmBytes() {
        assertEquals(3200, WavAudioPolicy.parseDurationMs(wav16kMono16Bit(102_400)));
        assertEquals(1, WavAudioPolicy.parseDurationMs(wav16kMono16Bit(2)));
        assertEquals(10000, WavAudioPolicy.parseDurationMs(wav16kMono16Bit(320_000)));
        assertEquals(2000, WavAudioPolicy.parseDurationMs(wav(16000, 1, 8, 32_000)));
    }

    @Test
    void incompleteOrTruncatedPcmFramesAndInvalidHeaderAre40001() {
        // 16-bit 单声道：1 字节不足一个采样；3 字节 = 1 个完整采样 + 末帧截断 1 字节。
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(wav16kMono16Bit(1)));
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(wav16kMono16Bit(3)));
        // 24-bit 单声道：dataSize=5 不是 3 字节帧的整数倍（末帧截断）。
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(wav(16000, 1, 24, 5)));

        // 恰好 10 秒（16 kHz 单声道 16-bit = 320000 字节）为合法边界，超过 1 个采样即拒绝。
        assertEquals(10000, WavAudioPolicy.parseDurationMs(wav16kMono16Bit(320_000)));

        byte[] badBlockAlign = wav16kMono16Bit(4);
        badBlockAlign[32] = 1;
        badBlockAlign[33] = 0;
        BizException align = assertThrows(BizException.class,
                () -> WavAudioPolicy.parseDurationMs(badBlockAlign));
        assertEquals(40001, align.getErrorCode().getCode());

        byte[] badByteRate = wav16kMono16Bit(4);
        badByteRate[28] = 0;
        badByteRate[29] = 0;
        badByteRate[30] = 0;
        badByteRate[31] = 0;
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(badByteRate));
    }

    @Test
    void durationOverTenSecondsIs40001() {
        BizException ex = assertThrows(BizException.class,
                () -> WavAudioPolicy.parseDurationMs(wav16kMono16Bit(320_002)));
        assertEquals(40001, ex.getErrorCode().getCode());
    }

    @Test
    void emptyOrNonWavAudioIs40001() {
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(null));
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(new byte[0]));
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs("not-audio".getBytes()));
        byte[] truncated = new byte[20];
        System.arraycopy("RIFF".getBytes(), 0, truncated, 0, 4);
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(truncated));
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(wav16kMono16Bit(0)));
    }

    @Test
    void wrongSampleRateOrChannelsOrEncodingIs40001() {
        assertThrows(BizException.class,
                () -> WavAudioPolicy.parseDurationMs(wav(8000, 1, 16, 16_000)));
        assertThrows(BizException.class,
                () -> WavAudioPolicy.parseDurationMs(wav(16000, 2, 16, 64_000)));

        byte[] wav = wav16kMono16Bit(32_000);
        // 修改 fmt 的 audioFormat 为 3（IEEE float），应拒绝
        wav[20] = 3;
        wav[21] = 0;
        assertThrows(BizException.class, () -> WavAudioPolicy.parseDurationMs(wav));
    }
}
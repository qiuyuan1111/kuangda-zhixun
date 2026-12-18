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
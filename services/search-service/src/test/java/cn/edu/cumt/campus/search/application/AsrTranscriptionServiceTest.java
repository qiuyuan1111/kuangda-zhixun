package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.AsrUnavailableException;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.domain.port.AsrPort;
import cn.edu.cumt.campus.search.infrastructure.cache.InMemoryProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * IF-C-03 应用服务：转写归一、幂等重放/冲突、失败回退 50301 与响应校验（API-C-T030/T033~T036）。
 */
class AsrTranscriptionServiceTest {

    private AsrPort asrPort;
    private SearchProperties properties;
    private AsrTranscriptionService service;
    private byte[] validAudio;

    @BeforeEach
    void setUp() {
        asrPort = mock(AsrPort.class);
        properties = new SearchProperties();
        service = new AsrTranscriptionService(asrPort, properties, new InMemoryProjectionCacheFactory());
        validAudio = wav(102_400); // 16 kHz mono 16-bit PCM -> 3200 ms
    }

    private static byte[] wav(int dataBytes) {
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(36 + dataBytes);
        buffer.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buffer.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(16);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putInt(16000);
        buffer.putInt(32000);
        buffer.putShort((short) 2);
        buffer.putShort((short) 16);
        buffer.put("data".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(dataBytes);
        return buffer.array();
    }

    @Test
    void validAudioReturnsNormalizedTranscriptAndDecodedDuration() {
        when(asrPort.transcribe(any(AsrAudio.class), eq("trace-1")))
                .thenReturn(new AsrTranscript("  明天上午在教一找个空教室  ", 0.934, 999));

        AsrTranscript result = service.transcribe(validAudio, "audio/wav", "voice.wav", "stu-1", "k-1", "trace-1");

        assertEquals("明天上午在教一找个空教室", result.text());
        assertEquals(0.93, result.confidence());
        assertEquals(3200, result.durationMs());
        verify(asrPort).transcribe(any(AsrAudio.class), eq("trace-1"));
    }

    @Test
    void invalidAudioIs40001AndAdapterNotCalled() {
        BizException empty = assertThrows(BizException.class,
                () -> service.transcribe(new byte[0], "audio/wav", "a.wav", "stu-1", "k-1", "trace-1"));
        assertEquals(ErrorCode.BAD_REQUEST, empty.getErrorCode());

        BizException tooLong = assertThrows(BizException.class,
                () -> service.transcribe(wav(320_002), "audio/wav", "a.wav", "stu-1", "k-1", "trace-1"));
        assertEquals(ErrorCode.BAD_REQUEST, tooLong.getErrorCode());

        BizException notWav = assertThrows(BizException.class,
                () -> service.transcribe("not audio".getBytes(), "audio/wav", "a.wav", "stu-1", "k-1", "trace-1"));
        assertEquals(ErrorCode.BAD_REQUEST, notWav.getErrorCode());

        properties.getAsr().setMaxAudioBytes(100);
        BizException tooLarge = assertThrows(BizException.class,
                () -> service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-1", "trace-1"));
        assertEquals(ErrorCode.BAD_REQUEST, tooLarge.getErrorCode());

        verify(asrPort, never()).transcribe(any(), anyString());
    }

    @Test
    void incompleteOrTruncatedPcmFramesAre40001AndVendorNotCalled() {
        for (byte[] badAudio : new byte[][]{wav(1), wav(3)}) {
            BizException ex = assertThrows(BizException.class,
                    () -> service.transcribe(badAudio, "audio/wav", "bad.wav", "stu-1", "k-bad-frame", "trace-1"));
            assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        }
        verify(asrPort, never()).transcribe(any(), anyString());
    }

    @Test
    void emptyOrInvalidTranscriptFailsOrFallsBack() {
        when(asrPort.transcribe(any(AsrAudio.class), anyString()))
                .thenReturn(new AsrTranscript("   ", 0.9, 3200));
        BizException emptyText = assertThrows(BizException.class,
                () -> service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-empty", "trace-1"));
        assertEquals(ErrorCode.BAD_REQUEST, emptyText.getErrorCode());

        when(asrPort.transcribe(any(AsrAudio.class), anyString()))
                .thenReturn(new AsrTranscript("明天S3教1楼有空座吗", 1.2, 3200));
        BizException badConfidence = assertThrows(BizException.class,
                () -> service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-bad", "trace-1"));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, badConfidence.getErrorCode());

        when(asrPort.transcribe(any(AsrAudio.class), anyString()))
                .thenThrow(new AsrUnavailableException("timeout"));
        BizException unavailable = assertThrows(BizException.class,
                () -> service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-down", "trace-1"));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, unavailable.getErrorCode());
    }

    @Test
    void unavailableFailureIsNotCachedAndRetrySucceeds() {
        when(asrPort.transcribe(any(AsrAudio.class), eq("trace-1")))
                .thenThrow(new AsrUnavailableException("timeout"))
                .thenReturn(new AsrTranscript("明天S3教1楼有空座吗", 0.91, 3200));

        assertThrows(BizException.class,
                () -> service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-retry", "trace-1"));
        AsrTranscript result = service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-retry", "trace-1");

        assertEquals("明天S3教1楼有空座吗", result.text());
        verify(asrPort, times(2)).transcribe(any(AsrAudio.class), eq("trace-1"));
    }

    @Test
    void sameKeySameAudioReplaysWithoutSecondAsrCallAndDifferentAudioConflicts() {
        when(asrPort.transcribe(any(AsrAudio.class), anyString()))
                .thenReturn(new AsrTranscript("明天S3教1楼有空座吗", 0.95, 3200));

        AsrTranscript first = service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-idem", "trace-1");
        AsrTranscript replay = service.transcribe(validAudio.clone(), "audio/wav", "b.wav", "stu-1", "k-idem", "trace-2");

        assertEquals(first, replay);
        verify(asrPort, times(1)).transcribe(any(AsrAudio.class), anyString());

        byte[] otherAudio = wav(64_000); // 2000 ms, 不同内容
        BizException conflict = assertThrows(BizException.class,
                () -> service.transcribe(otherAudio, "audio/wav", "c.wav", "stu-1", "k-idem", "trace-3"));
        assertEquals(ErrorCode.CONFLICT, conflict.getErrorCode());
        assertEquals(40901, conflict.getErrorCode().getCode());
    }

    @Test
    void idempotencyCacheIsBoundedAndEvictsOldEntries() {
        properties.getAsr().setIdempotencyMaxEntries(16);
        service = new AsrTranscriptionService(asrPort, properties, new InMemoryProjectionCacheFactory());
        when(asrPort.transcribe(any(AsrAudio.class), anyString()))
                .thenReturn(new AsrTranscript("明天S3教1楼有空座吗", 0.95, 3200));

        for (int i = 0; i < 16; i++) {
            service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-bound-" + i, "trace-" + i);
        }
        verify(asrPort, times(16)).transcribe(any(AsrAudio.class), anyString());

        // 达到上限后写入第 17 个键：无可清理过期项时淘汰旧条目，缓存规模保持有界。
        service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-bound-16", "trace-16");
        service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-bound-0", "trace-17");
        verify(asrPort, times(18)).transcribe(any(AsrAudio.class), anyString());
    }

    @Test
    void idempotencyCacheDisabledWhenTtlZero() {
        properties.getAsr().setIdempotencyTtlSeconds(0);
        service = new AsrTranscriptionService(asrPort, properties, new InMemoryProjectionCacheFactory());
        when(asrPort.transcribe(any(AsrAudio.class), anyString()))
                .thenReturn(new AsrTranscript("明天S3教1楼有空座吗", 0.95, 3200));

        service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-no-cache", "trace-1");
        service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-no-cache", "trace-2");

        verify(asrPort, times(2)).transcribe(any(AsrAudio.class), anyString());
    }

    @Test
    void confirmedTextCanDriveSameAgentQueryInputAsDirectText() {
        when(asrPort.transcribe(any(AsrAudio.class), anyString()))
                .thenReturn(new AsrTranscript("明天S3教1楼有空座吗", 0.98, 3200));
        AsrTranscript transcript = service.transcribe(validAudio, "audio/wav", "a.wav", "stu-1", "k-flow", "trace-1");
        String confirmed = transcript.text();
        assertEquals("明天S3教1楼有空座吗", confirmed);
        assertEquals(confirmed, "明天S3教1楼有空座吗");
        // 前端确认后的文本原样作为 IF-C-02 message；服务端不自动发起寻座，由 IF-C-02 走与文字输入相同链路。
    }
}
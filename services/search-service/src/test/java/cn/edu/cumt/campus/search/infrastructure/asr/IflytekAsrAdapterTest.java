package cn.edu.cumt.campus.search.infrastructure.asr;

import cn.edu.cumt.campus.search.domain.exception.AsrInvalidAudioException;
import cn.edu.cumt.campus.search.domain.exception.AsrUnavailableException;
import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 讯飞语音听写适配器（NFR-C-012）：凭据缺失回退 50301 来源、WAV 格式边界与连接失败映射。
 */
class IflytekAsrAdapterTest {

    private static byte[] wav(int formatTag, int channels, int sampleRate, int bits, byte[] pcm) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] dataSize = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(pcm.length).array();
        byte[] riffSize = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(36 + pcm.length).array();
        out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(riffSize);
        out.writeBytes("WAVE".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes("fmt ".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(16).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) formatTag).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) channels).array());
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(sampleRate).array());
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(sampleRate * channels * bits / 8).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) (channels * bits / 8)).array());
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) bits).array());
        out.writeBytes("data".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(dataSize);
        out.writeBytes(pcm);
        return out.toByteArray();
    }

    private static SearchProperties iflytekProps() {
        SearchProperties properties = new SearchProperties();
        SearchProperties.Asr asr = properties.getAsr();
        asr.setProvider("iflytek");
        asr.setBaseUrl("ws://127.0.0.1:1/v2/iat");
        asr.setAppId("test-app-id");
        asr.setApiKey("test-api-key");
        asr.setApiSecret("test-api-secret");
        asr.setConnectTimeoutMs(200);
        asr.setRequestTimeoutMs(500);
        return properties;
    }

    private static AsrAudio audio(byte[] bytes) {
        return new AsrAudio(bytes, "audio/wav", "voice.wav", 320);
    }

    @Test
    void missingCredentialsMapToUnavailable() {
        SearchProperties properties = new SearchProperties();
        properties.getAsr().setProvider("iflytek");
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(properties, new ObjectMapper());
        assertThrows(AsrUnavailableException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-1"));
    }

    @Test
    void nonWavOrUnsupportedFormatMapToInvalidAudio() {
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(iflytekProps(), new ObjectMapper());
        assertThrows(AsrInvalidAudioException.class,
                () -> adapter.transcribe(audio(new byte[]{1, 2, 3}), "t-1"));
        assertThrows(AsrInvalidAudioException.class,
                () -> adapter.transcribe(audio(wav(1, 2, 16000, 16, new byte[640])), "t-1"));
        assertThrows(AsrInvalidAudioException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 8000, 16, new byte[320])), "t-1"));
    }

    @Test
    void validWavButUnreachableEndpointMapsToUnavailable() {
        IflytekAsrAdapter adapter = new IflytekAsrAdapter(iflytekProps(), new ObjectMapper());
        assertThrows(AsrUnavailableException.class,
                () -> adapter.transcribe(audio(wav(1, 1, 16000, 16, new byte[320])), "t-1"));
    }
}
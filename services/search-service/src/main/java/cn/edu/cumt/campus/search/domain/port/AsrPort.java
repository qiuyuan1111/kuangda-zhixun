package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;

/**
 * ASR 适配器统一端口（NFR-C-012）：业务层只依赖该接口，替换语音服务只需替换实现 Bean 与配置。
 */
public interface AsrPort {

    /**
     * 转写普通话音频；实现须在超时/不可用时抛出 AsrUnavailableException，
     * 上游明确返回音频不可解码/无效时抛出 AsrInvalidAudioException。
     */
    AsrTranscript transcribe(AsrAudio audio, String traceId);
}
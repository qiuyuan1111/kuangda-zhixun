package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.AsrEmptyTranscriptException;
import cn.edu.cumt.campus.search.domain.exception.AsrInvalidAudioException;
import cn.edu.cumt.campus.search.domain.exception.AsrUnavailableException;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.domain.policy.WavAudioPolicy;
import cn.edu.cumt.campus.search.domain.port.AsrPort;
import cn.edu.cumt.campus.search.domain.port.ProjectionCache;
import cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * IF-C-03 语音转写应用服务（FR-C-010）：
 * 音频格式/时长校验 → 幂等检查（同键同音频重放、同键不同音频 40901）→ 调用可替换 AsrPort → 统一结果与错误映射。
 * 只做转写与回显，不自动提交寻座查询；失败由前端回退文字输入或普通筛选。音频与转写文本不持久化、不写日志原文。
 */
@Service
public class AsrTranscriptionService {

    private static final Logger log = LoggerFactory.getLogger(AsrTranscriptionService.class);
    private static final int MAX_TEXT_LENGTH = 500;

    private final AsrPort asrPort;
    private final SearchProperties properties;
    private final ProjectionCache<String, IdempotencyEntry> idempotencyCache;
    private final ConcurrentMap<String, Object> idempotencyLocks = new ConcurrentHashMap<>();

    public AsrTranscriptionService(AsrPort asrPort,
                                   SearchProperties properties,
                                   ProjectionCacheFactory cacheFactory) {
        this.asrPort = asrPort;
        this.properties = properties;
        long ttlMillis = Math.max(0, properties.getAsr().getIdempotencyTtlSeconds()) * 1000L;
        this.idempotencyCache = cacheFactory.create(ttlMillis, properties.getAsr().getIdempotencyMaxEntries());
    }

    public AsrTranscript transcribe(byte[] audioBytes,
                                    String contentType,
                                    String fileName,
                                    String operatorId,
                                    String idempotencyKey,
                                    String traceId) {
        if (audioBytes == null || audioBytes.length == 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "audio 缺失或为空文件，请重录或改用文字输入");
        }
        if (audioBytes.length > properties.getAsr().getMaxAudioBytes()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "音频文件过大，请重录或改用文字输入");
        }
        int durationMs = WavAudioPolicy.parseDurationMs(audioBytes);
        if (durationMs > properties.getAsr().getMaxDurationMs()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "音频时长超过 10 秒，请重录或改用文字输入");
        }
        AsrAudio audio = new AsrAudio(audioBytes, contentType, fileName, durationMs);
        String digest = sha256(audioBytes);
        String key = operatorId + "|" + idempotencyKey;

        while (true) {
            Object lock = idempotencyLocks.computeIfAbsent(key, k -> new Object());
            synchronized (lock) {
                if (idempotencyLocks.get(key) != lock) {
                    continue;
                }
                try {
                    IdempotencyEntry existing = idempotencyCache.get(key).orElse(null);
                    if (existing != null) {
                        if (!existing.digest().equals(digest)) {
                            throw new BizException(ErrorCode.CONFLICT, "幂等键已用于不同音频内容");
                        }
                        return existing.transcript();
                    }
                    AsrTranscript transcript = callAdapter(audio, durationMs, traceId);
                    if (properties.getAsr().getIdempotencyTtlSeconds() > 0) {
                        idempotencyCache.put(key, new IdempotencyEntry(digest, transcript));
                    }
                    return transcript;
                } finally {
                    idempotencyLocks.remove(key, lock);
                }
            }
        }
    }

    private AsrTranscript callAdapter(AsrAudio audio, int durationMs, String traceId) {
        AsrTranscript raw;
        try {
            raw = asrPort.transcribe(audio, traceId);
        } catch (AsrInvalidAudioException ex) {
            log.info("asr_audit traceId={} outcome=INVALID_AUDIO durationMs={}", traceId, durationMs);
            throw new BizException(ErrorCode.BAD_REQUEST, "音频不可解码，请重录或改用文字输入");
        } catch (AsrEmptyTranscriptException ex) {
            log.info("asr_audit traceId={} outcome=EMPTY_TEXT durationMs={}", traceId, durationMs);
            throw new BizException(ErrorCode.BAD_REQUEST, "未识别出文本，请重录或直接输入文字");
        } catch (AsrUnavailableException ex) {
            log.warn("asr_audit traceId={} outcome=UNAVAILABLE durationMs={} reason={}",
                    traceId, durationMs, ex.getMessage());
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音转写服务暂时不可用，请改用文字输入或普通筛选");
        } catch (RuntimeException ex) {
            log.error("asr_audit traceId={} outcome=ADAPTER_ERROR durationMs={}", traceId, durationMs, ex);
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音转写服务暂时不可用，请改用文字输入或普通筛选");
        }
        return normalize(raw, durationMs, traceId);
    }

    private AsrTranscript normalize(AsrTranscript raw, int durationMs, String traceId) {
        if (raw == null) {
            log.warn("asr_audit traceId={} outcome=INVALID_RESPONSE durationMs={}", traceId, durationMs);
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音转写服务暂时不可用，请改用文字输入或普通筛选");
        }
        String text = raw.text() == null ? "" : raw.text().trim();
        if (text.isEmpty()) {
            log.info("asr_audit traceId={} outcome=EMPTY_TEXT durationMs={}", traceId, durationMs);
            throw new BizException(ErrorCode.BAD_REQUEST, "未识别出文本，请重录或直接输入文字");
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            log.info("asr_audit traceId={} outcome=TEXT_TOO_LONG durationMs={}", traceId, durationMs);
            throw new BizException(ErrorCode.BAD_REQUEST, "转写文本过长，请重录或直接输入文字");
        }
        double confidence = raw.confidence();
        if (Double.isNaN(confidence) || Double.isInfinite(confidence) || confidence < 0 || confidence > 1) {
            log.warn("asr_audit traceId={} outcome=INVALID_CONFIDENCE durationMs={}", traceId, durationMs);
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音转写服务暂时不可用，请改用文字输入或普通筛选");
        }
        double rounded = Math.round(confidence * 100.0) / 100.0;
        log.info("asr_audit traceId={} outcome=OK durationMs={} confidence={}", traceId, durationMs, rounded);
        return new AsrTranscript(text, rounded, durationMs);
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private record IdempotencyEntry(String digest, AsrTranscript transcript) {
    }
}
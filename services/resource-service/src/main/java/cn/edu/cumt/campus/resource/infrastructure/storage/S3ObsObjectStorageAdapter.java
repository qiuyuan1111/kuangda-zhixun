package cn.edu.cumt.campus.resource.infrastructure.storage;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;

/**
 * 华为云 OBS / MinIO S3 兼容私有对象存储适配器（AWS SigV4 签名，纯 JDK 21 HttpClient）。
 * 通过 campus.resource.storage.type=obs 及环境变量 OBS_ENDPOINT / OBS_BUCKET / OBS_ACCESS_KEY / OBS_SECRET_KEY 启用。
 */
@Service
@ConditionalOnProperty(prefix = "campus.resource.storage", name = "type", havingValue = "obs")
public class S3ObsObjectStorageAdapter implements ObjectStoragePort {

    private static final Logger log = LoggerFactory.getLogger(S3ObsObjectStorageAdapter.class);
    private static final DateTimeFormatter AMZ_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
    private static final DateTimeFormatter DATE_STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final int CONNECT_TIMEOUT_SECONDS = 10;
    private static final int REQUEST_TIMEOUT_SECONDS = 30;
    private static final int MAX_OBJECT_KEY_LENGTH = 512;

    private final ResourceProperties properties;
    private final HttpClient httpClient;

    public S3ObsObjectStorageAdapter(ResourceProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
                .build();
    }

    @Override
    public StoredObject putObject(String objectKey, byte[] content) {
        String safeKey = normalizeKey(objectKey);
        String payloadSha256 = LocalObjectStorageAdapter.sha256Hex(content);
        URI uri = buildObjectUri(safeKey);
        HttpRequest req = signRequest("PUT", uri, safeKey, payloadSha256,
                HttpRequest.BodyPublishers.ofByteArray(content));
        try {
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("OBS/S3 上传失败 HTTP=" + resp.statusCode() + " key=" + safeKey);
            }
            return new StoredObject(properties.getStorage().getBucket(), safeKey, content.length, payloadSha256);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception e) {
            throw new IllegalStateException("写入 OBS/S3 存储异常: " + safeKey, e);
        }
    }

    @Override
    public byte[] getObject(String objectKey) {
        String safeKey = normalizeKey(objectKey);
        String emptySha256 = LocalObjectStorageAdapter.sha256Hex(new byte[0]);
        URI uri = buildObjectUri(safeKey);
        HttpRequest req = signRequest("GET", uri, safeKey, emptySha256, HttpRequest.BodyPublishers.noBody());
        try {
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() == 404) {
                throw new BizException(ErrorCode.NOT_FOUND, "归档文件不存在");
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("OBS/S3 下载失败 HTTP=" + resp.statusCode() + " key=" + safeKey);
            }
            return resp.body();
        } catch (BizException ex) {
            throw ex;
        } catch (Exception e) {
            throw new IllegalStateException("读取 OBS/S3 存储异常: " + safeKey, e);
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        String safeKey = "<invalid-key>";
        try {
            safeKey = normalizeKey(objectKey);
            String emptySha256 = LocalObjectStorageAdapter.sha256Hex(new byte[0]);
            URI uri = buildObjectUri(safeKey);
            HttpRequest req = signRequest("DELETE", uri, safeKey, emptySha256, HttpRequest.BodyPublishers.noBody());
            HttpResponse<Void> resp = httpClient.send(req, HttpResponse.BodyHandlers.discarding());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("OBS/S3 deleteObject returned non-2xx status={} key={}", resp.statusCode(), safeKey);
            }
        } catch (Exception ex) {
            log.warn("OBS/S3 deleteObject failed errorType={} key={}", ex.getClass().getSimpleName(), safeKey);
        }
    }

    private URI buildObjectUri(String safeKey) {
        ResourceProperties.Storage cfg = properties.getStorage();
        if (cfg.getEndpoint() == null || cfg.getEndpoint().isBlank()
                || cfg.getBucket() == null || cfg.getBucket().isBlank()
                || cfg.getAccessKey() == null || cfg.getAccessKey().isBlank()
                || cfg.getSecretKey() == null || cfg.getSecretKey().isBlank()) {
            throw new IllegalStateException("已启用 obs 存储模式但缺少 OBS_ENDPOINT/OBS_BUCKET/OBS_ACCESS_KEY/OBS_SECRET_KEY");
        }
        String base = cfg.getEndpoint().endsWith("/")
                ? cfg.getEndpoint().substring(0, cfg.getEndpoint().length() - 1)
                : cfg.getEndpoint();
        return URI.create(base + "/" + cfg.getBucket() + "/" + safeKey);
    }

    private HttpRequest signRequest(String method, URI uri, String safeKey,
                                    String payloadSha256, HttpRequest.BodyPublisher bodyPublisher) {
        ResourceProperties.Storage cfg = properties.getStorage();
        ZonedDateTime nowUtc = ZonedDateTime.now(ZoneOffset.UTC);
        String amzDate = AMZ_DATE_FMT.format(nowUtc);
        String dateStamp = DATE_STAMP_FMT.format(nowUtc);
        String host = uri.getPort() > 0 ? (uri.getHost() + ":" + uri.getPort()) : uri.getHost();
        String canonicalUri = "/" + cfg.getBucket() + "/" + safeKey;
        String region = (cfg.getRegion() != null && !cfg.getRegion().isBlank()) ? cfg.getRegion() : "cn-east-3";

        String canonicalHeaders = "host:" + host + "\n"
                + "x-amz-content-sha256:" + payloadSha256 + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
        String canonicalRequest = method + "\n"
                + canonicalUri + "\n"
                + "\n"
                + canonicalHeaders + "\n"
                + signedHeaders + "\n"
                + payloadSha256;

        String credentialScope = dateStamp + "/" + region + "/s3/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n"
                + amzDate + "\n"
                + credentialScope + "\n"
                + LocalObjectStorageAdapter.sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));

        byte[] signingKey = getSignatureKey(cfg.getSecretKey(), dateStamp, region, "s3");
        String signature = HexFormat.of().formatHex(hmacSha256(signingKey, stringToSign));
        String authHeader = "AWS4-HMAC-SHA256 Credential=" + cfg.getAccessKey() + "/" + credentialScope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;

        return HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .header("x-amz-date", amzDate)
                .header("x-amz-content-sha256", payloadSha256)
                .header("Authorization", authHeader)
                .method(method, bodyPublisher)
                .build();
    }

    private static String normalizeKey(String key) {
        if (key == null || key.isBlank() || key.length() > MAX_OBJECT_KEY_LENGTH
                || key.contains("..") || key.contains("//")) {
            throw new BizException(ErrorCode.BAD_REQUEST, "非法对象存储路径");
        }
        String normalized = key.startsWith("/") ? key.substring(1) : key;
        if (normalized.isBlank() || normalized.endsWith("/") || !normalized.matches("^[A-Za-z0-9._/-]+$")) {
            throw new BizException(ErrorCode.BAD_REQUEST, "非法对象存储路径");
        }
        return normalized;
    }

    private static byte[] getSignatureKey(String secretKey, String dateStamp, String region, String service) {
        byte[] kSecret = ("AWS4" + (secretKey != null ? secretKey : "")).getBytes(StandardCharsets.UTF_8);
        byte[] kDate = hmacSha256(kSecret, dateStamp);
        byte[] kRegion = hmacSha256(kDate, region);
        byte[] kService = hmacSha256(kRegion, service);
        return hmacSha256(kService, "aws4_request");
    }

    private static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 计算失败", e);
        }
    }
}

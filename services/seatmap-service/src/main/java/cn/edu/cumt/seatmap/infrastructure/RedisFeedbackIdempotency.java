package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.FeedbackContextService;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Acquired;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Conflict;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Idempotency;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Replay;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Reservation;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Stored;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** 反馈上下文幂等缓存：短 TTL 预留令牌，完成后原子替换为结果；键不保存原始幂等键。 */
public final class RedisFeedbackIdempotency implements Idempotency {
    private static final String PREFIX = "seatmap:feedback:idem:";
    private static final Duration PENDING_TTL = Duration.ofSeconds(30);
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final DefaultRedisScript<Long> COMPLETE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              redis.call('PSETEX', KEYS[1], ARGV[2], ARGV[3])
              return 1
            end
            return 0
            """, Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private record Pending(String state, String token, String requestHash) {}

    private record Completed(String state, String requestHash, String ctx, String expiresAt, long layoutVersion) {}

    @FunctionalInterface
    private interface ScriptRunner {
        Long execute(DefaultRedisScript<Long> script, List<String> keys, Object... args);
    }

    private final ScriptRunner scripts;
    private final ValueOperations<String, String> values;
    private final Duration completedTtl;
    private final Duration pendingTtl;

    public RedisFeedbackIdempotency(RedisOperations<String, String> redis, Duration completedTtl) {
        if (completedTtl == null || completedTtl.toMillis() <= 0) {
            throw new IllegalArgumentException("幂等结果有效期必须大于零");
        }
        this.scripts = (script, keys, args) -> redis.execute(script, keys, args);
        this.values = redis.opsForValue();
        this.completedTtl = completedTtl;
        this.pendingTtl = completedTtl.compareTo(PENDING_TTL) < 0 ? completedTtl : PENDING_TTL;
    }

    @Override
    public Reservation reserve(String userId, String key, String requestHash) {
        String redisKey = redisKey(userId, key);
        String token = UUID.randomUUID().toString();
        String pending = pendingValue(token, requestHash);
        if (Boolean.TRUE.equals(values.setIfAbsent(redisKey, pending, pendingTtl))) {
            return new Acquired(token);
        }
        String current = values.get(redisKey);
        if (current == null) {
            return new Conflict();
        }
        try {
            JsonNode node = JSON.readTree(current);
            if (node == null || !node.isObject() || !node.path("state").isTextual()
                    || !"COMPLETED".equals(node.path("state").textValue())) {
                return new Conflict();
            }
            JsonNode hash = node.get("requestHash");
            JsonNode ctx = node.get("ctx");
            JsonNode expires = node.get("expiresAt");
            JsonNode layoutVersion = node.get("layoutVersion");
            if (hash == null || !hash.isTextual() || ctx == null || !ctx.isTextual()
                    || expires == null || !expires.isTextual()
                    || layoutVersion == null || !layoutVersion.isIntegralNumber()
                    || !layoutVersion.canConvertToLong()) {
                return new Conflict();
            }
            String storedHash = hash.textValue();
            if (!requestHash.equals(storedHash)) {
                return new Conflict();
            }
            return new Replay(new Stored(storedHash, ctx.textValue(), Instant.parse(expires.textValue()),
                    layoutVersion.longValue()));
        } catch (JsonProcessingException | DateTimeParseException | IllegalArgumentException invalid) {
            return new Conflict();
        }
    }

    @Override
    public boolean complete(String userId, String key, String requestHash, String token, Stored stored) {
        String redisKey = redisKey(userId, key);
        String pending = pendingValue(token, requestHash);
        String completed = completedValue(stored);
        Long result = scripts.execute(COMPLETE, List.of(redisKey), pending,
                String.valueOf(completedTtl.toMillis()), completed);
        return result != null && result == 1L;
    }

    @Override
    public void release(String userId, String key, String requestHash, String token) {
        String redisKey = redisKey(userId, key);
        String pending = pendingValue(token, requestHash);
        scripts.execute(RELEASE, List.of(redisKey), pending);
    }

    private static String pendingValue(String token, String requestHash) {
        try {
            return JSON.writeValueAsString(new Pending("PENDING", token, requestHash));
        } catch (JsonProcessingException unavailable) {
            throw new DataRetrievalFailureException("幂等预留记录编码失败");
        }
    }

    private static String completedValue(Stored stored) {
        if (stored == null) {
            throw new IllegalArgumentException("幂等结果无效");
        }
        try {
            return JSON.writeValueAsString(new Completed("COMPLETED", stored.requestHash(), stored.ctx(),
                    stored.expiresAt().toString(), stored.layoutVersion()));
        } catch (JsonProcessingException unavailable) {
            throw new DataRetrievalFailureException("幂等结果编码失败");
        }
    }

    private static String redisKey(String userId, String key) {
        if (userId == null || userId.isBlank() || key == null || key.isBlank()) {
            throw new IllegalArgumentException("幂等键无效");
        }
        StringBuilder canonical = new StringBuilder();
        field(canonical, userId);
        field(canonical, FeedbackContextService.OPERATION);
        field(canonical, key);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 不可用");
        }
    }

    private static void field(StringBuilder out, String value) {
        out.append(value.length()).append(':').append(value).append('\n');
    }
}

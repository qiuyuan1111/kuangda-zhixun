package cn.edu.cumt.campus.governance.infrastructure.context;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.FeedbackSource;
import cn.edu.cumt.campus.governance.domain.port.FeedbackContextDecoder;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.regex.Pattern;

@Component
public class AesGcmFeedbackContextDecoder implements FeedbackContextDecoder {

    private static final byte[] AAD = "campus-feedback-ctx/v1".getBytes(StandardCharsets.UTF_8);
    private static final String TOKEN_PREFIX = "v1";
    private static final int KEY_LENGTH_BYTES = 32;
    private static final int NONCE_LENGTH_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int MAX_PLAINTEXT_BYTES = 16_384;
    private static final long MAX_LAYOUT_VERSION = 4_294_967_295L;
    private static final long MAX_CLOCK_SKEW_SECONDS = 60;
    private static final Duration MAX_CONTEXT_TTL = Duration.ofMinutes(10);
    private static final Pattern SLOT_PATTERN = Pattern.compile(
            "^(?:S(?:[1-9]|1[0-2])|(?:[1-9]|10)-(?:[1-9]|10))$");

    private final SecretKeySpec key;
    private final Clock clock;
    private final ObjectMapper strictMapper;

    public AesGcmFeedbackContextDecoder(GovernanceProperties properties, Clock clock) {
        this.key = new SecretKeySpec(decodeKey(properties.getContextKey()), "AES");
        this.clock = clock;
        this.strictMapper = strictMapper();
    }

    @Override
    public FeedbackContext decode(String ctx) {
        if (ctx == null || ctx.isEmpty()) {
            throw invalid();
        }
        try {
            String[] parts = ctx.split("\\.", -1);
            if (parts.length != 3 || !TOKEN_PREFIX.equals(parts[0])) {
                throw invalid();
            }
            Base64.Decoder urlDecoder = Base64.getUrlDecoder();
            byte[] nonce = urlDecoder.decode(parts[1]);
            byte[] cipherBytes = urlDecoder.decode(parts[2]);
            if (nonce.length != NONCE_LENGTH_BYTES || cipherBytes.length <= GCM_TAG_BITS / 8) {
                throw invalid();
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(AAD);
            byte[] plaintext = cipher.doFinal(cipherBytes);
            if (plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES) {
                throw invalid();
            }
            return parseClaims(strictMapper.readTree(plaintext));
        } catch (ApiException e) {
            throw e;
        } catch (GeneralSecurityException | IllegalArgumentException | java.io.IOException e) {
            throw invalid();
        }
    }

    private FeedbackContext parseClaims(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw invalid();
        }
        String jti = requireText(root, "jti", 1, 128);
        String userId = requireText(root, "userId", 1, 64);
        String roomId = requireText(root, "roomId", 1, 64);
        String posId = requireText(root, "posId", 1, 64);
        long layoutVersion = requireLayoutVersion(root, "layoutVersion");
        String aud = requireText(root, "aud", 1, 16);
        if (!"E".equals(aud)) {
            throw invalid();
        }
        Instant issuedAt = requireInstant(root, "iat");
        Instant expiresAt = requireInstant(root, "exp");
        Instant observedAt = optionalInstant(root, "observedAt");
        FeedbackSource source = optionalSource(root, "source");
        LocalDate date = requireDate(root, "date");
        String slot = requireText(root, "slot", 1, 16);
        validateSlot(slot);

        Instant now = clock.instant();
        if (!now.isBefore(expiresAt)) {
            throw invalid();
        }
        if (issuedAt.isAfter(now.plusSeconds(MAX_CLOCK_SKEW_SECONDS))) {
            throw invalid();
        }
        if (!expiresAt.isAfter(issuedAt) || Duration.between(issuedAt, expiresAt).compareTo(MAX_CONTEXT_TTL) > 0) {
            throw invalid();
        }
        if (observedAt != null && observedAt.isAfter(now.plusSeconds(MAX_CLOCK_SKEW_SECONDS))) {
            throw invalid();
        }
        return new FeedbackContext(
                jti, userId, roomId, layoutVersion, posId, observedAt, source, date, slot, issuedAt, expiresAt);
    }

    private static byte[] decodeKey(String configuredKey) {
        if (configuredKey == null || configuredKey.isBlank()) {
            throw new IllegalStateException("campus.governance.context-key is required");
        }
        String trimmed = configuredKey.trim();
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(trimmed);
        } catch (IllegalArgumentException standardFailure) {
            try {
                decoded = Base64.getUrlDecoder().decode(trimmed);
            } catch (IllegalArgumentException urlFailure) {
                throw new IllegalStateException("campus.governance.context-key must be Base64 encoded");
            }
        }
        if (decoded.length != KEY_LENGTH_BYTES) {
            throw new IllegalStateException("campus.governance.context-key must decode to 32 bytes");
        }
        return decoded;
    }

    private static String requireText(JsonNode root, String field, int minLength, int maxLength) {
        JsonNode node = requireField(root, field);
        if (!node.isTextual()) {
            throw invalid();
        }
        String value = node.asText();
        if (value.length() < minLength || value.length() > maxLength) {
            throw invalid();
        }
        return value;
    }

    private static long requireLayoutVersion(JsonNode root, String field) {
        JsonNode node = requireField(root, field);
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw invalid();
        }
        long value = node.longValue();
        if (value < 1 || value > MAX_LAYOUT_VERSION) {
            throw invalid();
        }
        return value;
    }

    private static Instant requireInstant(JsonNode root, String field) {
        return parseInstantNode(requireField(root, field));
    }

    private static Instant optionalInstant(JsonNode root, String field) {
        JsonNode node = requireField(root, field);
        if (node.isNull()) {
            return null;
        }
        return parseInstantNode(node);
    }

    private static Instant parseInstantNode(JsonNode node) {
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            try {
                return Instant.ofEpochSecond(node.longValue());
            } catch (RuntimeException e) {
                throw invalid();
            }
        }
        if (node.isTextual()) {
            try {
                return OffsetDateTime.parse(node.asText()).toInstant();
            } catch (DateTimeParseException e) {
                try {
                    return Instant.parse(node.asText());
                } catch (DateTimeParseException ignored) {
                    throw invalid();
                }
            }
        }
        throw invalid();
    }

    private static FeedbackSource optionalSource(JsonNode root, String field) {
        JsonNode node = requireField(root, field);
        if (node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw invalid();
        }
        try {
            return FeedbackSource.valueOf(node.asText());
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static LocalDate requireDate(JsonNode root, String field) {
        String value = requireText(root, field, 10, 10);
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw invalid();
        }
    }

    private static void validateSlot(String slot) {
        if (!SLOT_PATTERN.matcher(slot).matches()) {
            throw invalid();
        }
        int dash = slot.indexOf('-');
        if (dash > 0) {
            int start = Integer.parseInt(slot.substring(0, dash));
            int end = Integer.parseInt(slot.substring(dash + 1));
            if (start >= end) {
                throw invalid();
            }
        }
    }

    private static JsonNode requireField(JsonNode root, String field) {
        if (!root.has(field)) {
            throw invalid();
        }
        return root.get(field);
    }

    private static ObjectMapper strictMapper() {
        ObjectMapper mapper = JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .build();
        mapper.getFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        return mapper;
    }

    private static ApiException invalid() {
        return new ApiException(ErrorCode.BAD_REQUEST);
    }
}

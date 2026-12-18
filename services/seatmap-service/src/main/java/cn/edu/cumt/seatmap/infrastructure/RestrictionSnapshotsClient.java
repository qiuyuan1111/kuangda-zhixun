package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.ProjectionSyncService.RestrictionSource;
import cn.edu.cumt.seatmap.domain.RestrictionSnapshot;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;

/** IF-E-03。仅使用 SERVICE_D 的服务身份；非 200、不完整或不可信快照一律失败。 */
public final class RestrictionSnapshotsClient implements RestrictionSource {
    private static final String TRACE = "X-Trace-Id";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Set<String> ENVELOPE = Set.of("code", "message", "traceId", "data");
    private static final Set<String> DATA = Set.of("items", "roomId", "layoutVersion", "snapshotVersion", "asOf");
    private static final Set<String> ITEM = Set.of("roomId", "posId", "layoutVersion", "restricted", "reason",
            "version", "updatedAt");

    private final RestClient client;
    private final Supplier<String> serviceToken;

    public RestrictionSnapshotsClient(URI governanceBase, Duration budget, Supplier<String> serviceToken) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(budget);
        this.client = RestClient.builder().baseUrl(governanceBase).requestFactory(factory).build();
        this.serviceToken = serviceToken;
    }

    @Override
    public RestrictionSnapshot fetch(String roomId, long layoutVersion, UUID traceId) {
        final String token;
        try {
            token = serviceToken.get();
        } catch (RuntimeException unavailable) {
            throw new DataRetrievalFailureException("E 服务身份不可用");
        }
        if (token == null || token.isBlank()) {
            throw new DataRetrievalFailureException("E 服务身份不可用");
        }
        try {
            var response = client.get()
                    .uri("/api/v1/governance/restrictions?roomId={roomId}&layoutVersion={layoutVersion}",
                            roomId, layoutVersion)
                    .headers(headers -> headers.setBearerAuth(token))
                    .header(TRACE, traceId.toString()).accept(MediaType.APPLICATION_JSON)
                    .retrieve().toEntity(byte[].class);
            var type = response.getHeaders().getContentType();
            var echoed = response.getHeaders().get(TRACE);
            if (response.getStatusCode().value() != 200 || response.getBody() == null || type == null
                    || !MediaType.APPLICATION_JSON.isCompatibleWith(type) || echoed == null
                    || echoed.size() != 1 || !traceId.toString().equalsIgnoreCase(echoed.getFirst())) {
                throw new DataRetrievalFailureException("E 响应头无效");
            }
            JsonNode body = JSON.readTree(response.getBody());
            if (body == null || !body.isObject() || !ENVELOPE.equals(fieldNames(body))
                    || !body.path("code").isIntegralNumber() || !body.path("code").canConvertToLong()
                    || body.path("code").longValue() != 0 || !body.path("message").isTextual()
                    || !traceId.toString().equalsIgnoreCase(body.path("traceId").textValue())) {
                throw new DataRetrievalFailureException("E 响应信封无效");
            }
            return parse(body.get("data"), roomId, layoutVersion);
        } catch (RestClientException | IOException | DateTimeParseException | IllegalArgumentException failure) {
            throw new DataRetrievalFailureException("E 限制快照查询失败");
        }
    }

    private static RestrictionSnapshot parse(JsonNode data, String roomId, long layoutVersion) {
        if (data == null || !data.isObject() || !DATA.equals(fieldNames(data))
                || !roomId.equals(data.path("roomId").textValue())) {
            throw new IllegalArgumentException();
        }
        if (textLength(data.path("roomId")) > 64 || !sameVersion(data.path("layoutVersion"), layoutVersion)) {
            throw new IllegalArgumentException();
        }
        JsonNode versionNode = data.path("snapshotVersion");
        if (versionNode.isMissingNode() || !versionNode.isIntegralNumber() || !versionNode.canConvertToLong()
                || versionNode.longValue() < 1) {
            throw new IllegalArgumentException();
        }
        long snapshotVersion = versionNode.longValue();
        var asOf = OffsetDateTime.parse(text(data.path("asOf"))).toInstant();
        JsonNode nodes = data.get("items");
        if (nodes == null || !nodes.isArray()) {
            throw new IllegalArgumentException();
        }
        var items = new ArrayList<RestrictionSnapshot.Item>(nodes.size());
        for (JsonNode node : nodes) {
            if (!node.isObject() || !ITEM.equals(fieldNames(node))
                    || !roomId.equals(node.path("roomId").textValue()) || textLength(node.path("roomId")) > 64
                    || !sameVersion(node.path("layoutVersion"), layoutVersion)
                    || !node.path("restricted").isBoolean() || !node.path("reason").isTextual()) {
                throw new IllegalArgumentException();
            }
            JsonNode itemVersion = node.path("version");
            if (!itemVersion.isIntegralNumber() || !itemVersion.canConvertToLong() || itemVersion.longValue() < 1) {
                throw new IllegalArgumentException();
            }
            var updatedAt = OffsetDateTime.parse(text(node.path("updatedAt"))).toInstant();
            items.add(new RestrictionSnapshot.Item(text(node.path("posId"), 64),
                    node.path("restricted").booleanValue(), updatedAt));
        }
        return new RestrictionSnapshot(roomId, layoutVersion, snapshotVersion, asOf, items);
    }

    private static boolean sameVersion(JsonNode node, long expected) {
        return node.isIntegralNumber() && node.canConvertToLong() && node.longValue() == expected;
    }

    private static int textLength(JsonNode node) {
        if (node == null || !node.isTextual() || node.textValue().isBlank()) {
            throw new IllegalArgumentException();
        }
        return node.textValue().codePointCount(0, node.textValue().length());
    }

    private static String text(JsonNode node) {
        if (node == null || !node.isTextual() || node.textValue().isBlank()) {
            throw new IllegalArgumentException();
        }
        return node.textValue();
    }

    private static String text(JsonNode node, int max) {
        String value = text(node);
        if (value.codePointCount(0, value.length()) > max) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    private static Set<String> fieldNames(JsonNode object) {
        var names = new java.util.HashSet<String>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }
}

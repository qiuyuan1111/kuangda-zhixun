package cn.edu.cumt.campus.governance.infrastructure.agent;

import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 可选 LLM 适配器（OpenAI 兼容接口）。关闭、未配置或调用异常时返回空并降级为规则解析。
 */
@Component
public class AgentLlmClient {

    private static final Logger log = LoggerFactory.getLogger(AgentLlmClient.class);

    private final GovernanceProperties properties;
    private final ObjectMapper objectMapper;

    /**
     * 创建 {@link AgentLlmClient} 实例并注入所需依赖。
     *
     * @param properties   治理配置
     * @param objectMapper JSON 序列化器
     */
    public AgentLlmClient(GovernanceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /**
     * 调用 LLM 生成解释文本；未启用/无密钥/超时/异常时返回空 Optional。
     *
     * @param systemPrompt 系统提示词
     * @param userPrompt   用户输入
     * @return 模型回复文本
     */
    public Optional<String> chat(String systemPrompt, String userPrompt) {
        GovernanceProperties.Agent agent = properties.getAgent();
        if (!agent.isLlmEnabled() || agent.getLlmApiKey().isBlank() || agent.getLlmBaseUrl().isBlank()) {
            return Optional.empty();
        }
        long timeoutMs = Math.max(500L, agent.getLlmTimeoutMs());
        try {
            String base = agent.getLlmBaseUrl().replaceAll("/+$", "");
            String url = base.endsWith("/chat/completions") ? base
                    : (base.contains("/v1") ? base + "/chat/completions" : base + "/v1/chat/completions");
            String payload = objectMapper.writeValueAsString(Map.of(
                    "model", agent.getLlmModel(),
                    "messages", List.of(
                            Map.of("role", "system", "content", systemPrompt),
                            Map.of("role", "user", "content", userPrompt)),
                    "temperature", 0.2));
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + agent.getLlmApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("event=agent_llm_failed status={}", response.statusCode());
                return Optional.empty();
            }
            JsonNode root = objectMapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            return content.isBlank() ? Optional.empty() : Optional.of(content.trim());
        } catch (Exception exception) {
            log.warn("event=agent_llm_fallback errorType={}", exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}

package cn.edu.cumt.campus.resource.agent.infrastructure;

import cn.edu.cumt.campus.resource.agent.domain.AgentModels;
import cn.edu.cumt.campus.resource.agent.domain.AgentSessionStorePort;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 基于本地私有 JSON 文件的智能体会话持久化仓储（零迁移侵入冻结库，重启保留最近 100 条会话轨迹）。
 */
@Repository
public class FileAgentSessionStore implements AgentSessionStorePort {

    private static final Logger log = LoggerFactory.getLogger(FileAgentSessionStore.class);
    private static final int MAX_SESSIONS = 100;
    private static final TypeReference<List<AgentModels.AgentSessionRecord>> LIST_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final Path storeFile;
    private final Map<String, AgentModels.AgentSessionRecord> cache = new LinkedHashMap<>();

    public FileAgentSessionStore(ResourceProperties properties, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        String workDir = properties.getAgent() != null && properties.getAgent().getWorkDir() != null
                ? properties.getAgent().getWorkDir()
                : "./data/agent";
        this.storeFile = Path.of(workDir).resolve("sessions.json");
        loadFromDisk();
    }

    @Override
    public synchronized void save(AgentModels.AgentSessionRecord session) {
        cache.remove(session.sessionId());
        cache.put(session.sessionId(), session);
        while (cache.size() > MAX_SESSIONS) {
            String oldestKey = cache.keySet().iterator().next();
            cache.remove(oldestKey);
        }
        persistToDisk();
    }

    @Override
    public synchronized Optional<AgentModels.AgentSessionRecord> findById(String sessionId) {
        return Optional.ofNullable(cache.get(sessionId));
    }

    @Override
    public synchronized List<AgentModels.AgentSessionRecord> listRecent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_SESSIONS));
        List<AgentModels.AgentSessionRecord> all = new ArrayList<>(cache.values());
        List<AgentModels.AgentSessionRecord> reversed = new ArrayList<>(Math.min(all.size(), safeLimit));
        for (int i = all.size() - 1; i >= 0 && reversed.size() < safeLimit; i--) {
            reversed.add(all.get(i));
        }
        return reversed;
    }

    /** 仅供测试清理隔离目录状态使用。 */
    public synchronized void clearAll() {
        cache.clear();
        try {
            Files.deleteIfExists(storeFile);
        } catch (IOException ex) {
            log.warn("清理 Agent 测试会话文件失败: {}", ex.getMessage());
        }
    }

    private void loadFromDisk() {
        if (!Files.isRegularFile(storeFile)) {
            return;
        }
        try {
            List<AgentModels.AgentSessionRecord> records = objectMapper.readValue(storeFile.toFile(), LIST_TYPE);
            for (AgentModels.AgentSessionRecord rec : records) {
                if (rec != null && rec.sessionId() != null) {
                    cache.put(rec.sessionId(), rec);
                }
            }
        } catch (Exception ex) {
            log.warn("读取 Agent 历史会话文件失败，将以空状态启动: {}", ex.getMessage());
        }
    }

    private void persistToDisk() {
        try {
            Path parent = storeFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = storeFile.resolveSibling("sessions.json.tmp");
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), new ArrayList<>(cache.values()));
            Files.move(tmp, storeFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            try {
                objectMapper.writerWithDefaultPrettyPrinter()
                        .writeValue(storeFile.toFile(), new ArrayList<>(cache.values()));
            } catch (IOException fallbackEx) {
                log.warn("持久化 Agent 会话文件失败: {}", fallbackEx.getMessage());
            }
        }
    }
}

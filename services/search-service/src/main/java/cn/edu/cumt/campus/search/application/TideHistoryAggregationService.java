package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.model.ArrivalSlot;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.domain.port.TideHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

/**
 * C-10：将 B IF-B-01 帧按教室 + 自然日 + 教学时段聚合，并在写入前校验 A 的教室开放资格。
 *
 * <p>只接收落在教学时段窗口内、且有可判定座位的帧；A 不可用、无资格、时段外或无法读取 A 规则时跳过，
 * 不编造历史样本。真实环境需累计 10 个有效日后预测引擎才输出概率档。</p>
 */
@Service
@ConditionalOnProperty(prefix = "campus.search.tide.history", name = "mode",
        havingValue = "kafka", matchIfMissing = true)
public class TideHistoryAggregationService {

    private static final Logger log = LoggerFactory.getLogger(TideHistoryAggregationService.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final long MAPPING_TTL_MS = 300_000L;

    private final ResourceQueryPort resourceQueryPort;
    private final TideHistoryRepository repository;

    private volatile OpeningSlotMapping cachedMapping;
    private volatile long mappingCachedAtMillis;

    public TideHistoryAggregationService(ResourceQueryPort resourceQueryPort,
                                         TideHistoryRepository repository) {
        this.resourceQueryPort = resourceQueryPort;
        this.repository = repository;
    }

    /**
     * 处理一帧已通过事件契约解析的样本；返回是否写入成功（重复事件或被过滤时返回 false）。
     */
    public boolean accept(TideFrameSample frame) {
        if (frame == null || frame.captureTime() == null || frame.decidableSeats() <= 0) {
            return false;
        }
        LocalDateTime local = LocalDateTime.ofInstant(frame.captureTime(), CAMPUS_ZONE);
        LocalTime localTime = local.toLocalTime();
        LocalDate date = local.toLocalDate();

        OpeningSlotMapping mapping = openingMapping(frame.traceId());
        if (mapping == null) {
            return false;
        }
        Optional<ArrivalSlot> arrival = mapping.slotAt(localTime);
        if (arrival.isEmpty() || arrival.get().window() == null
                || !arrival.get().window().contains(localTime)) {
            return false;
        }
        String slot = arrival.get().slot();
        if (slot == null || slot.isBlank()) {
            return false;
        }

        Optional<RoomEligibility> eligibility;
        try {
            eligibility = resourceQueryPort.getRoomEligibility(
                    frame.roomId(), date, slot, frame.traceId());
        } catch (RuntimeException ex) {
            log.warn("C-10 读取 A 教室资格失败，跳过该帧: roomId={}, date={}, slot={}",
                    frame.roomId(), date, slot);
            return false;
        }
        if (eligibility.isEmpty()
                || !RoomEligibility.AVAILABLE.equals(eligibility.get().eligibility())
                || eligibility.get().temporarilyClosed()) {
            return false;
        }
        return repository.record(frame, date, slot);
    }

    private OpeningSlotMapping openingMapping(String traceId) {
        long now = Instant.now().toEpochMilli();
        OpeningSlotMapping current = cachedMapping;
        if (current != null && now - mappingCachedAtMillis <= MAPPING_TTL_MS) {
            return current;
        }
        synchronized (this) {
            now = Instant.now().toEpochMilli();
            if (cachedMapping != null && now - mappingCachedAtMillis <= MAPPING_TTL_MS) {
                return cachedMapping;
            }
            try {
                OpeningSlotMapping loaded = resourceQueryPort.getOpeningSlotMapping(traceId);
                if (loaded == null || loaded.isEmpty()) {
                    loaded = OpeningSlotMapping.defaults();
                }
                cachedMapping = loaded;
                mappingCachedAtMillis = now;
                return loaded;
            } catch (RuntimeException ex) {
                log.warn("C-10 读取 A 开放规则时段映射失败，本帧跳过");
                return null;
            }
        }
    }
}
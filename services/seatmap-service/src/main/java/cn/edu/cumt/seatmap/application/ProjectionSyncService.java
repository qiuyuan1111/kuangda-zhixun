package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.domain.ProjectionEvent;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.RestrictionSnapshot;
import cn.edu.cumt.seatmap.domain.SeatSnapshot;

import java.util.UUID;

/** 消费 B/A/E 事件并写入 D 库投影；外部回查在数据库事务之外执行。 */
public final class ProjectionSyncService {
    public enum Outcome {
        APPLIED, DUPLICATE, LATE, STALE, VERSION_MISMATCH, LAYOUT_MISSING, LAYOUT_NOT_READY, NO_SNAPSHOT, DEGRADED,
        UNSUPPORTED_SOURCE, DEPENDENCY_UNAVAILABLE
    }

    public interface Store {
        Outcome applyFrame(ProjectionEvent.SeatFrame frame);

        Outcome applyInvalid(ProjectionEvent.MonitorInvalid invalid);

        Outcome applyLayoutChanged(ProjectionEvent.LayoutChanged event, PublishedLayout layout);

        Outcome applyRestrictionChanged(ProjectionEvent.RestrictionChanged event, RestrictionSnapshot snapshot);

        Outcome reconcileLatest(SeatSnapshot snapshot);

        /** 当前已安装的布局版本是否已高于事件版本；旧版布局事件无需回查上游。 */
        boolean isLayoutStale(String roomId, long layoutVersion);
    }

    public interface LayoutSource {
        PublishedLayout fetch(String roomId, long version, UUID traceId);
    }

    public interface LatestStateSource {
        SeatSnapshot fetch(String roomId, UUID traceId);
    }

    public interface RestrictionSource {
        RestrictionSnapshot fetch(String roomId, long layoutVersion, UUID traceId);
    }

    public interface CacheInvalidator {
        void invalidateRoom(String roomId);
    }

    private final LayoutSource layouts;
    private final Store store;
    private final CacheInvalidator caches;
    private final LatestStateSource latest;
    private final RestrictionSource restrictions;

    public ProjectionSyncService(LayoutSource layouts, Store store, CacheInvalidator caches) {
        this(layouts, store, caches, null, null);
    }

    public ProjectionSyncService(LayoutSource layouts, Store store, CacheInvalidator caches,
                                 LatestStateSource latest) {
        this(layouts, store, caches, latest, null);
    }

    public ProjectionSyncService(LayoutSource layouts, Store store, CacheInvalidator caches,
                                 LatestStateSource latest, RestrictionSource restrictions) {
        this.layouts = layouts;
        this.store = store;
        this.caches = caches;
        this.latest = latest;
        this.restrictions = restrictions;
    }

    /** 启动或漏收事件时按 IF-B-02 回查最新状态；对账结果不写 inbox_event。 */
    public Outcome reconcileLatest(String roomId, UUID traceId) {
        if (latest == null) {
            return Outcome.DEPENDENCY_UNAVAILABLE;
        }
        SeatSnapshot snapshot;
        try {
            snapshot = latest.fetch(roomId, traceId);
        } catch (RuntimeException unavailable) {
            return Outcome.DEPENDENCY_UNAVAILABLE;
        }
        return snapshot == null ? Outcome.NO_SNAPSHOT : store.reconcileLatest(snapshot);
    }

    public Outcome handle(ProjectionEvent event) {
        return switch (event) {
            case ProjectionEvent.SeatFrame frame -> frame.source() == ProjectionEvent.Source.REPLAY
                    ? Outcome.UNSUPPORTED_SOURCE : store.applyFrame(frame);
            case ProjectionEvent.MonitorInvalid invalid -> store.applyInvalid(invalid);
            case ProjectionEvent.LayoutChanged changed -> layoutChanged(changed);
            case ProjectionEvent.RestrictionChanged restriction -> restrictionChanged(restriction);
        };
    }

    private Outcome layoutChanged(ProjectionEvent.LayoutChanged event) {
        if (store.isLayoutStale(event.roomId(), event.layoutVersion())) {
            return Outcome.STALE;
        }
        PublishedLayout layout;
        try {
            layout = layouts.fetch(event.roomId(), event.layoutVersion(), event.traceId());
        } catch (RuntimeException unavailable) {
            caches.invalidateRoom(event.roomId());
            return Outcome.DEPENDENCY_UNAVAILABLE;
        }
        if (layout == null) {
            caches.invalidateRoom(event.roomId());
            return Outcome.LAYOUT_MISSING;
        }
        if (!event.roomId().equals(layout.roomId()) || event.layoutVersion() != layout.version()) {
            caches.invalidateRoom(event.roomId());
            return Outcome.VERSION_MISMATCH;
        }
        try {
            return store.applyLayoutChanged(event, layout);
        } finally {
            // 事务提交或回滚后再清缓存，避免并发读在提交前回填旧布局。
            caches.invalidateRoom(event.roomId());
        }
    }

    private Outcome restrictionChanged(ProjectionEvent.RestrictionChanged event) {
        if (store.isLayoutStale(event.roomId(), event.layoutVersion())) {
            return Outcome.STALE;
        }
        if (restrictions == null) {
            return Outcome.DEPENDENCY_UNAVAILABLE;
        }
        RestrictionSnapshot snapshot;
        try {
            snapshot = restrictions.fetch(event.roomId(), event.layoutVersion(), event.traceId());
        } catch (RuntimeException unavailable) {
            return Outcome.DEPENDENCY_UNAVAILABLE;
        }
        if (snapshot == null) {
            return Outcome.DEPENDENCY_UNAVAILABLE;
        }
        if (!event.roomId().equals(snapshot.roomId()) || event.layoutVersion() != snapshot.layoutVersion()
                || snapshot.snapshotVersion() < event.snapshotVersion()) {
            return Outcome.VERSION_MISMATCH;
        }
        if (snapshot.snapshotVersion() == event.snapshotVersion() && !matchesEvent(event, snapshot)) {
            return Outcome.VERSION_MISMATCH;
        }
        return store.applyRestrictionChanged(event, snapshot);
    }

    private static boolean matchesEvent(ProjectionEvent.RestrictionChanged event, RestrictionSnapshot snapshot) {
        for (RestrictionSnapshot.Item item : snapshot.items()) {
            if (event.posId().equals(item.posId())) {
                return item.restricted() == event.restricted();
            }
        }
        return !event.restricted();
    }
}

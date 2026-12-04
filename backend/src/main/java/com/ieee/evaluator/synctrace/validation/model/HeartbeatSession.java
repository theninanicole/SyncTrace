package com.ieee.evaluator.synctrace.validation.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Duration;
import java.time.Instant;

/**
 * One visit by a teacher to a page that reports active time by heartbeat (T6). The page beats
 * only while its tab is visible and the teacher was recently active; {@link #activeMs} adds the
 * time between beats that are close enough together (see
 * {@link com.ieee.evaluator.synctrace.validation.service.ActiveTime}).
 */
@Getter
@Setter
@MappedSuperclass
public abstract class HeartbeatSession {

    public static final String LEFT = "left";
    /** No heartbeat arrived for a while (tab closed or connection lost); ends at the last one. */
    public static final String STALE = "stale";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "teacher_user_id", nullable = false, length = 64)
    private String teacherUserId;

    /** Random id the page picks when it opens; its beats find this session by it. */
    @Column(name = "client_session_id", length = 64)
    private String clientSessionId;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    /** The last beat sent while the teacher was active. */
    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;

    /** The last beat of any kind; an open session that stops beating ends here. */
    @Column(name = "last_heartbeat_at", nullable = false)
    private Instant lastHeartbeatAt;

    /** Start of the interval currently being counted; null while the tab is hidden or idle. */
    @Column(name = "active_mark_at")
    private Instant activeMarkAt;

    /** Active time from heartbeats. Null on sessions recorded before heartbeats counted time. */
    @Column(name = "active_ms")
    private Long activeMs;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "end_reason", length = 12)
    private String endReason;

    /** Wall-clock length (open to close), kept for reference; T6 uses {@link #activeMs}. */
    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public boolean isOpen() {
        return endedAt == null;
    }

    public void end(Instant at, String reason) {
        Instant end = at.isBefore(startedAt) ? startedAt : at;
        endedAt = end;
        endReason = reason;
        durationMs = Duration.between(startedAt, end).toMillis();
    }

    /** Where the session ends: its end, or its last beat while still open or abandoned. */
    public Instant effectiveEnd() {
        return endedAt != null ? endedAt : lastHeartbeatAt;
    }

    /** Open and still beating as of {@code now}. */
    public boolean isLive(Instant now, long staleMs) {
        return isOpen() && Duration.between(lastHeartbeatAt, now).toMillis() <= staleMs;
    }
}

package com.ieee.evaluator.synctrace.validation.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.Duration;
import java.time.Instant;

/**
 * One teacher monitoring-and-review session of a team's Traceability Results (REQ-407, T6).
 * It ends when the teacher leaves the page, switches team, exports the report, or after the
 * inactivity cutoff, in which case it ends at the last activity so idle time is not counted.
 */
@Data
@Entity
@Table(name = "validation_review_sessions")
public class ReviewSession {

    public static final String LEFT = "left";
    public static final String TEAM_SWITCH = "team_switch";
    public static final String EXPORT = "export";
    public static final String IDLE = "idle";
    /** No heartbeat arrived for a while (tab closed or connection lost); ends at the last one. */
    public static final String STALE = "stale";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "team_id", nullable = false, length = 120)
    private String teamId;

    @Column(name = "teacher_user_id", nullable = false, length = 64)
    private String teacherUserId;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    /** The teacher's last interaction with the page (from the heartbeat's idle time). */
    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;

    /** When the page last sent a heartbeat; used to notice a page that was closed abruptly. */
    @Column(name = "last_heartbeat_at", nullable = false)
    private Instant lastHeartbeatAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "end_reason", length = 12)
    private String endReason;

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
}

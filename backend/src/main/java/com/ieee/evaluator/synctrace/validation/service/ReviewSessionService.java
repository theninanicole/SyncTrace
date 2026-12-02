package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.ReviewSession;
import com.ieee.evaluator.synctrace.validation.repository.ReviewSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Teacher monitoring-and-review sessions on a team's Traceability Results (REQ-407, target T6).
 *
 * <p>The page sends a heartbeat every minute carrying {@code idleMs}, the time since the teacher
 * last interacted with it (mouse, keys, scroll). Rules:
 * <ul>
 *   <li>The first heartbeat with recent interaction opens a session.</li>
 *   <li>Leaving the page, switching team or exporting the report ends it at that moment.</li>
 *   <li>No interaction for the idle cutoff (30 min) ends it at the last interaction, so idle
 *       time beyond the cutoff is never counted; the next interaction starts a new session.</li>
 *   <li>A page that stops sending heartbeats (closed abruptly) is ended at its last heartbeat,
 *       or at the last interaction + cutoff if that is earlier.</li>
 * </ul>
 * Calls arrive one at a time on the validation-metrics thread.
 */
@Service
public class ReviewSessionService {

    private final ReviewSessionRepository repository;
    private final ValidationProperties.Review settings;

    public ReviewSessionService(ReviewSessionRepository repository, ValidationProperties properties) {
        this.repository = repository;
        this.settings = properties.review();
    }

    @Transactional
    public void heartbeat(String teamId, String teacherId, long idleMs, Instant at) {
        Instant activity = activityAt(at, idleMs);
        boolean idle = idleMs >= settings.idleCutoffMs();
        ReviewSession current = null;

        for (ReviewSession open : repository.findByTeacherUserIdAndEndedAtIsNullOrderByIdAsc(teacherId)) {
            Optional<Instant> staleEnd = staleEnd(open, at, settings);
            if (staleEnd.isPresent()) {
                open.end(staleEnd.get(), ReviewSession.STALE);
            } else if (!sameTeam(open, teamId)) {
                // The page for another team never said goodbye; this teacher is elsewhere now.
                open.end(open.getLastHeartbeatAt(), ReviewSession.TEAM_SWITCH);
            } else if (idle) {
                open.end(latest(open.getLastActivityAt(), activity), ReviewSession.IDLE);
            } else {
                open.setLastActivityAt(latest(open.getLastActivityAt(), activity));
                open.setLastHeartbeatAt(at);
                current = open;
            }
            repository.save(open);
        }

        if (current == null && !idle) {
            ReviewSession session = new ReviewSession();
            session.setTeamId(teamId);
            session.setTeacherUserId(teacherId);
            session.setStartedAt(activity);
            session.setLastActivityAt(activity);
            session.setLastHeartbeatAt(at);
            session.setCreatedAt(at);
            repository.save(session);
        }
    }

    /** The page reports the session is over: left, team_switch, export, or idle. */
    @Transactional
    public void end(String teamId, String teacherId, String reason, long idleMs, Instant at) {
        for (ReviewSession open : repository.findByTeacherUserIdAndEndedAtIsNullOrderByIdAsc(teacherId)) {
            if (!sameTeam(open, teamId)) continue;
            Optional<Instant> staleEnd = staleEnd(open, at, settings);
            if (staleEnd.isPresent()) {
                open.end(staleEnd.get(), ReviewSession.STALE);
            } else if (idleMs >= settings.idleCutoffMs() || ReviewSession.IDLE.equals(reason)) {
                open.end(latest(open.getLastActivityAt(), activityAt(at, idleMs)), ReviewSession.IDLE);
            } else {
                open.end(at, normalizeReason(reason));
            }
            repository.save(open);
        }
    }

    /**
     * Duration to report for a session as of {@code now}: its stored duration once ended, the
     * duration up to its inferred end if the page went away, or null while still in progress.
     */
    public static Long effectiveDurationMs(ReviewSession session, Instant now, ValidationProperties.Review settings) {
        if (!session.isOpen()) return session.getDurationMs();
        return staleEnd(session, now, settings)
            .map(end -> Math.max(0, Duration.between(session.getStartedAt(), end).toMillis()))
            .orElse(null);
    }

    /** Where an open session ends if its page has gone quiet, or empty while it is still live. */
    static Optional<Instant> staleEnd(ReviewSession session, Instant now, ValidationProperties.Review settings) {
        Instant idleEnd = session.getLastActivityAt().plusMillis(settings.idleCutoffMs());
        boolean pageGone = Duration.between(session.getLastHeartbeatAt(), now).toMillis() > settings.staleMs();
        boolean idleTooLong = now.isAfter(idleEnd);
        if (!pageGone && !idleTooLong) return Optional.empty();
        if (idleTooLong && !pageGone) return Optional.of(session.getLastActivityAt());
        Instant end = session.getLastHeartbeatAt().isBefore(idleEnd) ? session.getLastHeartbeatAt() : session.getLastActivityAt();
        return Optional.of(end);
    }

    static Instant activityAt(Instant at, long idleMs) {
        return at.minusMillis(Math.max(0, idleMs));
    }

    private static Instant latest(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static boolean sameTeam(ReviewSession session, String teamId) {
        return ValidationFilter.key(session.getTeamId()).equals(ValidationFilter.key(teamId));
    }

    private static String normalizeReason(String reason) {
        if (ReviewSession.TEAM_SWITCH.equals(reason) || ReviewSession.EXPORT.equals(reason)) return reason;
        return ReviewSession.LEFT;
    }
}

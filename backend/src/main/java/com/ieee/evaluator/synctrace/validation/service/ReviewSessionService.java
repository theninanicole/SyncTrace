package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.HeartbeatSession;
import com.ieee.evaluator.synctrace.validation.model.OverviewSession;
import com.ieee.evaluator.synctrace.validation.model.ReviewSession;
import com.ieee.evaluator.synctrace.validation.repository.OverviewSessionRepository;
import com.ieee.evaluator.synctrace.validation.repository.ReviewSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Teacher sessions for T6 (REQ-407): visits to a team's results page (opened from the Overview)
 * and to the Overview page itself.
 *
 * <p>The page picks a random session id when it opens and beats with it every
 * {@code heartbeat-interval-ms} while the tab is visible and the teacher was active within
 * {@code idle-threshold-ms}; it sends {@code active: false} when the tab is hidden or the teacher
 * goes idle, and an end beat when it closes. Rules:
 * <ul>
 *   <li>Active time adds the gap between consecutive beats when it is at most
 *       {@code max-beat-gap-ms} and the earlier beat was active ({@link ActiveTime}); open-to-close
 *       time is not used.</li>
 *   <li>A beat more than {@code review-gap-ms} after the session's last one ends that session
 *       at its last beat and starts a new one (the teacher came back to a page left open).</li>
 *   <li>A session that stops beating is over at its last beat (see {@link HeartbeatSession#isLive}).</li>
 * </ul>
 * Calls arrive one at a time on the validation-metrics thread.
 */
@Service
public class ReviewSessionService {

    private final ReviewSessionRepository reviewRepository;
    private final OverviewSessionRepository overviewRepository;
    private final ValidationProperties.Review settings;

    public ReviewSessionService(ReviewSessionRepository reviewRepository,
            OverviewSessionRepository overviewRepository, ValidationProperties properties) {
        this.reviewRepository = reviewRepository;
        this.overviewRepository = overviewRepository;
        this.settings = properties.review();
    }

    /** A beat from a team's results page. */
    @Transactional
    public void teamResultsBeat(String teamId, String teacherId, String clientSessionId,
            boolean active, boolean end, Instant at) {
        Supplier<ReviewSession> create = () -> {
            ReviewSession session = new ReviewSession();
            session.setTeamId(teamId);
            session.setPage(ReviewSession.TEAM_RESULTS);
            return session;
        };
        Optional<ReviewSession> existing = reviewRepository
            .findFirstByTeacherUserIdAndClientSessionIdOrderByIdDesc(teacherId, clientSessionId)
            // A session id is used for one team only; never move time to another team.
            .filter(s -> ValidationFilter.key(s.getTeamId()).equals(ValidationFilter.key(teamId)));
        beat(existing, create, reviewRepository::save, teacherId, clientSessionId, active, end, at);
    }

    /** A beat from the Overview page (no team). */
    @Transactional
    public void overviewBeat(String teacherId, String clientSessionId, boolean active, boolean end, Instant at) {
        beat(overviewRepository.findFirstByTeacherUserIdAndClientSessionIdOrderByIdDesc(teacherId, clientSessionId),
            OverviewSession::new, overviewRepository::save, teacherId, clientSessionId, active, end, at);
    }

    private <S extends HeartbeatSession> void beat(Optional<S> existing, Supplier<S> create,
            Consumer<S> save, String teacherId, String clientSessionId,
            boolean active, boolean end, Instant at) {
        S session = existing.orElse(null);
        if (session != null && Duration.between(session.getLastHeartbeatAt(), at).toMillis() > settings.reviewGapMs()) {
            // The page sat hidden or idle past the review gap: what follows is a new session.
            if (session.isOpen()) {
                session.end(session.getLastHeartbeatAt(), HeartbeatSession.STALE);
                save.accept(session);
            }
            session = null;
        } else if (session != null && !session.isOpen() && !end) {
            session = null; // beats after an end (should not happen) start a new session
        }

        if (session == null) {
            if (!active || end) return; // nothing to count yet
            session = create.get();
            session.setTeacherUserId(teacherId);
            session.setClientSessionId(clientSessionId);
            session.setStartedAt(at);
            session.setLastActivityAt(at);
            session.setLastHeartbeatAt(at);
            session.setActiveMarkAt(at);
            session.setActiveMs(0L);
            session.setCreatedAt(at);
        } else if (session.isOpen()) {
            ActiveTime.Step step = ActiveTime.accumulate(session.getActiveMarkAt(), at,
                settings.maxBeatGapMs(), active && !end);
            long sofar = session.getActiveMs() == null ? 0 : session.getActiveMs();
            session.setActiveMs(sofar + step.addMs());
            session.setActiveMarkAt(step.newLast());
            if (at.isAfter(session.getLastHeartbeatAt())) session.setLastHeartbeatAt(at);
            if (active && at.isAfter(session.getLastActivityAt())) session.setLastActivityAt(at);
        }
        if (end && session.isOpen()) session.end(session.getLastHeartbeatAt(), HeartbeatSession.LEFT);
        save.accept(session);
    }
}

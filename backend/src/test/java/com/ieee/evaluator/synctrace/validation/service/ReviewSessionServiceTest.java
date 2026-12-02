package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.ReviewSession;
import com.ieee.evaluator.synctrace.validation.repository.ReviewSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** T6 review sessions: duration, the 30-minute inactivity cutoff, and how sessions end. */
class ReviewSessionServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-25T01:00:00Z");
    private static final long MIN = 60_000;

    private final List<ReviewSession> store = new ArrayList<>();
    private ReviewSessionService service;
    private ValidationProperties.Review settings;

    @BeforeEach
    void setUp() {
        ReviewSessionRepository repository = mock(ReviewSessionRepository.class);
        when(repository.save(any())).thenAnswer(invocation -> {
            ReviewSession session = invocation.getArgument(0);
            if (!store.contains(session)) {
                session.setId((long) store.size() + 1);
                store.add(session);
            }
            return session;
        });
        when(repository.findByTeacherUserIdAndEndedAtIsNullOrderByIdAsc(anyString())).thenAnswer(invocation ->
            store.stream().filter(s -> s.isOpen() && s.getTeacherUserId().equals(invocation.getArgument(0))).toList());
        ValidationProperties properties = ValidationProperties.defaults();
        settings = properties.review();
        service = new ReviewSessionService(repository, properties);
    }

    private static Instant at(double minutes) {
        return T0.plusMillis((long) (minutes * MIN));
    }

    /** The page beats once a minute from {@code from} to {@code to}; the teacher last interacted at {@code lastInteraction}. */
    private void beats(String team, int from, int to, double lastInteraction) {
        for (int minute = from; minute <= to; minute++) {
            long idle = (long) (Math.max(0, minute - lastInteraction) * MIN);
            service.heartbeat(team, "t1", idle, at(minute));
        }
    }

    @Test
    void leavingThePageEndsTheSessionThen() {
        beats("TEAM-A", 0, 7, 2);
        service.end("TEAM-A", "t1", ReviewSession.LEFT, (long) (5.5 * MIN), at(7.5));

        assertEquals(1, store.size());
        ReviewSession session = store.get(0);
        assertEquals(ReviewSession.LEFT, session.getEndReason());
        assertEquals((long) (7.5 * MIN), session.getDurationMs(), "idle under the cutoff still counts");
    }

    @Test
    void thirtyMinutesWithoutInteractionEndsAtTheLastInteraction() {
        beats("TEAM-A", 0, 33, 4);                            // last interaction at minute 4
        assertTrue(store.get(0).isOpen(), "idle 29 min: still open");
        service.heartbeat("TEAM-A", "t1", 30 * MIN, at(34));  // cutoff reached

        ReviewSession session = store.get(0);
        assertFalse(session.isOpen());
        assertEquals(ReviewSession.IDLE, session.getEndReason());
        assertEquals(4 * MIN, session.getDurationMs(), "idle time beyond the last interaction is not counted");
        assertEquals(1, store.size(), "an idle heartbeat does not start a new session");

        // The teacher comes back: a new session starts at that interaction.
        service.heartbeat("TEAM-A", "t1", 0, at(50));
        assertEquals(2, store.size());
        assertEquals(at(50), store.get(1).getStartedAt());
    }

    @Test
    void anIdleEndFromThePageAlsoEndsAtTheLastInteraction() {
        beats("TEAM-A", 0, 32, 3);
        service.end("TEAM-A", "t1", ReviewSession.IDLE, 30 * MIN, at(33));
        assertEquals(3 * MIN, store.get(0).getDurationMs());
    }

    @Test
    void exportingEndsTheSession() {
        beats("TEAM-A", 0, 5, 5);
        service.end("TEAM-A", "t1", ReviewSession.EXPORT, 0, at(6));
        assertEquals(ReviewSession.EXPORT, store.get(0).getEndReason());
        assertEquals(6 * MIN, store.get(0).getDurationMs());
    }

    @Test
    void openingAnotherTeamEndsTheFirstTeamsSession() {
        service.heartbeat("TEAM-A", "t1", 0, at(0));
        service.heartbeat("TEAM-A", "t1", 0, at(2));
        service.heartbeat("TEAM-B", "t1", 0, at(2.5));

        assertEquals(2, store.size());
        assertEquals(ReviewSession.TEAM_SWITCH, store.get(0).getEndReason());
        assertEquals(2 * MIN, store.get(0).getDurationMs());
        assertTrue(store.get(1).isOpen());
        assertEquals("TEAM-B", store.get(1).getTeamId());
    }

    @Test
    void aPageThatStopsReportingIsEndedAtItsLastHeartbeat() {
        beats("TEAM-A", 0, 5, 5);
        ReviewSession session = store.get(0);

        assertNull(ReviewSessionService.effectiveDurationMs(session, at(6), settings), "still live");
        assertEquals(5 * MIN, ReviewSessionService.effectiveDurationMs(session, at(40), settings),
            "tab closed without saying goodbye: counted up to the last heartbeat");

        // The next heartbeat stores that end.
        service.heartbeat("TEAM-A", "t1", 0, at(40));
        assertEquals(ReviewSession.STALE, session.getEndReason());
        assertEquals(5 * MIN, session.getDurationMs());
    }

    @Test
    void sessionsAreTrackedPerTeacher() {
        service.heartbeat("TEAM-A", "t1", 0, at(0));
        service.heartbeat("TEAM-A", "t2", 0, at(1));
        service.end("TEAM-A", "t1", ReviewSession.LEFT, 0, at(3));
        assertFalse(store.get(0).isOpen());
        assertTrue(store.get(1).isOpen());
    }
}

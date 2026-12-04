package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.config.ValidationProperties;
import com.ieee.evaluator.synctrace.validation.model.HeartbeatSession;
import com.ieee.evaluator.synctrace.validation.model.OverviewSession;
import com.ieee.evaluator.synctrace.validation.model.ReviewSession;
import com.ieee.evaluator.synctrace.validation.repository.OverviewSessionRepository;
import com.ieee.evaluator.synctrace.validation.repository.ReviewSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** T6 sessions: active time from heartbeats, hidden and idle time, and when a new session starts. */
class ReviewSessionServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-25T01:00:00Z");
    private static final long MIN = 60_000;

    private final List<ReviewSession> reviews = new ArrayList<>();
    private final List<OverviewSession> overviews = new ArrayList<>();
    private ReviewSessionService service;

    @BeforeEach
    void setUp() {
        ReviewSessionRepository reviewRepository = mock(ReviewSessionRepository.class);
        when(reviewRepository.save(any())).thenAnswer(invocation -> store(reviews, invocation.getArgument(0)));
        when(reviewRepository.findFirstByTeacherUserIdAndClientSessionIdOrderByIdDesc(anyString(), anyString()))
            .thenAnswer(invocation -> latest(reviews, invocation.getArgument(0), invocation.getArgument(1)));
        OverviewSessionRepository overviewRepository = mock(OverviewSessionRepository.class);
        when(overviewRepository.save(any())).thenAnswer(invocation -> store(overviews, invocation.getArgument(0)));
        when(overviewRepository.findFirstByTeacherUserIdAndClientSessionIdOrderByIdDesc(anyString(), anyString()))
            .thenAnswer(invocation -> latest(overviews, invocation.getArgument(0), invocation.getArgument(1)));
        service = new ReviewSessionService(reviewRepository, overviewRepository, ValidationProperties.defaults());
    }

    private static <S extends HeartbeatSession> S store(List<S> list, S session) {
        if (!list.contains(session)) {
            session.setId((long) list.size() + 1);
            list.add(session);
        }
        return session;
    }

    private static <S extends HeartbeatSession> Optional<S> latest(List<S> list, String teacher, String clientId) {
        return list.stream()
            .filter(s -> s.getTeacherUserId().equals(teacher) && clientId.equals(s.getClientSessionId()))
            .max(Comparator.comparing(HeartbeatSession::getId));
    }

    private static Instant at(double minutes) {
        return T0.plusMillis((long) (minutes * MIN));
    }

    /** Active beats every 30 s from {@code from} to {@code to} minutes. */
    private void beats(String team, double from, double to) {
        for (double minute = from; minute <= to + 1e-9; minute += 0.5) {
            service.teamResultsBeat(team, "t1", "page-1", true, false, at(minute));
        }
    }

    @Test
    void activeTimeIsTheTimeBetweenBeats() {
        beats("TEAM-A", 0, 5);
        service.teamResultsBeat("TEAM-A", "t1", "page-1", true, true, at(5.25));

        ReviewSession session = reviews.get(0);
        assertEquals(ReviewSession.TEAM_RESULTS, session.getPage());
        assertEquals((long) (5.25 * MIN), session.getActiveMs());
        assertEquals(at(5.25), session.getEndedAt());
        assertEquals(HeartbeatSession.LEFT, session.getEndReason());
    }

    @Test
    void hiddenTimeIsNotCounted() {
        beats("TEAM-A", 0, 2);
        service.teamResultsBeat("TEAM-A", "t1", "page-1", false, false, at(2.5)); // tab hidden
        beats("TEAM-A", 10, 12); // visible again, within the review gap

        assertEquals(1, reviews.size());
        assertEquals((long) (4.5 * MIN), reviews.get(0).getActiveMs());
    }

    @Test
    void idleTimeIsNotCountedWhenTheBeatsStop() {
        beats("TEAM-A", 0, 3);
        // No activity for 2 minutes: the page stops beating until the teacher moves again.
        beats("TEAM-A", 8, 9);

        assertEquals(1, reviews.size());
        assertEquals(4 * MIN, reviews.get(0).getActiveMs());
    }

    @Test
    void aBeatAfterTheReviewGapStartsANewSession() {
        beats("TEAM-A", 0, 1);
        beats("TEAM-A", 40, 41);

        assertEquals(2, reviews.size());
        assertEquals(HeartbeatSession.STALE, reviews.get(0).getEndReason());
        assertEquals(at(1), reviews.get(0).getEndedAt());
        assertEquals(MIN, reviews.get(0).getActiveMs());
        assertEquals(MIN, reviews.get(1).getActiveMs());
        assertTrue(reviews.get(1).isOpen());
    }

    @Test
    void anInactiveFirstBeatRecordsNothing() {
        service.teamResultsBeat("TEAM-A", "t1", "page-1", false, false, at(0));
        service.teamResultsBeat("TEAM-A", "t1", "page-1", false, true, at(1));
        assertTrue(reviews.isEmpty());
    }

    @Test
    void aSessionIdNeverMovesTimeToAnotherTeam() {
        beats("TEAM-A", 0, 1);
        service.teamResultsBeat("TEAM-B", "t1", "page-1", true, false, at(1.5));

        assertEquals(2, reviews.size());
        assertEquals(MIN, reviews.get(0).getActiveMs());
        assertEquals("TEAM-B", reviews.get(1).getTeamId());
        assertEquals(0L, reviews.get(1).getActiveMs());
    }

    @Test
    void overviewBeatsAreRecordedApartFromTeams() {
        service.overviewBeat("t1", "ov-1", true, false, at(0));
        service.overviewBeat("t1", "ov-1", true, false, at(0.5));
        service.overviewBeat("t1", "ov-1", true, true, at(0.75));

        assertTrue(reviews.isEmpty());
        assertEquals(1, overviews.size());
        assertEquals((long) (0.75 * MIN), overviews.get(0).getActiveMs());
        assertFalse(overviews.get(0).isOpen());
    }
}

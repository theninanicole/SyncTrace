package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.validation.model.OverviewSession;
import com.ieee.evaluator.synctrace.validation.model.ReviewSession;
import com.ieee.evaluator.synctrace.validation.model.ValidationEvent;
import com.ieee.evaluator.synctrace.validation.repository.ValidationEventRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.*;

/**
 * Writes validation metrics off the request path. Every call only enqueues work onto one
 * dedicated background thread, so recording never adds a blocking database call to a user's
 * request; tasks run strictly one at a time, so session updates never race each other.
 * Any failure while writing is logged and dropped: a metric must never break the user's action.
 */
@Slf4j
@Component
public class ValidationRecorder {

    private static final int QUEUE_CAPACITY = 1_000;

    private final Executor executor;
    private final ExecutorService ownedExecutor;
    private final ValidationEventRepository eventRepository;
    private final CoverageService coverageService;
    private final Clock clock;
    // Teacher review sessions (T6); optional so the recorder still works without them in tests.
    private ReviewSessionService reviewSessionService;

    @Autowired(required = false)
    void setReviewSessionService(ReviewSessionService reviewSessionService) {
        this.reviewSessionService = reviewSessionService;
    }

    // T2 coverage versions; optional for the same reason.
    private GoalCoverageHistoryService goalCoverageHistoryService;

    @Autowired(required = false)
    void setGoalCoverageHistoryService(GoalCoverageHistoryService goalCoverageHistoryService) {
        this.goalCoverageHistoryService = goalCoverageHistoryService;
    }

    @Autowired
    public ValidationRecorder(ValidationEventRepository eventRepository, CoverageService coverageService) {
        this(newBackgroundExecutor(), eventRepository, coverageService, Clock.systemUTC());
    }

    /** @param executor where writes run; tests pass {@code Runnable::run} to run them inline */
    public ValidationRecorder(Executor executor, ValidationEventRepository eventRepository,
            CoverageService coverageService, Clock clock) {
        this.executor = executor;
        this.ownedExecutor = executor instanceof ExecutorService service ? service : null;
        this.eventRepository = eventRepository;
        this.coverageService = coverageService;
        this.clock = clock;
    }

    private static ExecutorService newBackgroundExecutor() {
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(runnable, "validation-metrics");
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(QUEUE_CAPACITY), threads,
            (task, pool) -> log.warn("Validation metrics queue is full; a metric write was dropped."));
    }

    public Instant now() {
        return clock.instant();
    }

    public void recordEvent(ValidationEvent event) {
        submit("event " + event.getMetricCode(), () -> eventRepository.save(event));
    }

    /** T5 (M7): snapshot coverage after a recommendations step (success, failed or timeout). */
    public void recordCoverage(String teamId, String analysisRunId, String recommendationStatus) {
        if (teamId == null || teamId.isBlank()) return;
        Instant at = now();
        submit("coverage", () -> coverageService.record(teamId.trim(), analysisRunId, recommendationStatus, at));
    }

    /** T2: a team-wide Analyze run finished; save the team's coverage as its next version. */
    public void recordGoalCoverageVersion(String teamId, String analysisRunId) {
        if (goalCoverageHistoryService == null || teamId == null || teamId.isBlank()) return;
        Instant at = now();
        submit("goal coverage version", () -> goalCoverageHistoryService.record(teamId.trim(), analysisRunId, at));
    }

    /**
     * T6: a beat from a teacher's page. {@code teamId} is the team for the team's results page and
     * null for the Overview page; {@code active} = tab visible and recent activity; {@code end} = page closed.
     */
    public void reviewBeat(String page, String teamId, String teacherId, String clientSessionId,
            boolean active, boolean end) {
        if (reviewSessionService == null || teacherId == null || clientSessionId == null) return;
        Instant at = now();
        if (ReviewSession.TEAM_RESULTS.equals(page) && teamId != null) {
            submit("review heartbeat", () -> reviewSessionService.teamResultsBeat(
                teamId.trim(), teacherId, clientSessionId, active, end, at));
        } else if (OverviewSession.PAGE.equals(page)) {
            submit("overview heartbeat", () -> reviewSessionService.overviewBeat(
                teacherId, clientSessionId, active, end, at));
        }
    }

    /**
     * Waits until every write queued before this call has run (tests, and checks before an
     * export right after a session). Returns false if they did not finish within the timeout.
     */
    public boolean awaitIdle(Duration timeout) {
        CountDownLatch done = new CountDownLatch(1);
        try {
            executor.execute(done::countDown);
            return done.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void submit(String what, Runnable task) {
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    log.warn("Validation metric write failed ({}): {}", what, e.getMessage());
                }
            });
        } catch (RuntimeException e) {
            log.warn("Validation metric write could not be queued ({}): {}", what, e.getMessage());
        }
    }

    @PreDestroy
    void shutdown() {
        if (ownedExecutor == null) return;
        ownedExecutor.shutdown();
        try {
            if (!ownedExecutor.awaitTermination(5, TimeUnit.SECONDS)) ownedExecutor.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ownedExecutor.shutdownNow();
        }
    }
}

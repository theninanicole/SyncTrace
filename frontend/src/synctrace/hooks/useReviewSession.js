import { useEffect } from 'react';
import { sendReviewHeartbeat } from '../api';

// T6 (REQ-407). Keep in step with synctrace.validation.review.* in application.properties.
/** How often an open, visible page beats while the teacher is active. */
export const REVIEW_HEARTBEAT_INTERVAL_MS = 30_000;
/** No mouse, key or scroll activity for this long: the page stops beating (idle time is not counted). */
export const REVIEW_IDLE_THRESHOLD_MS = 2 * 60_000;

/** Where the beats come from: a team's results page (opened from the Overview), or the Overview. */
export const REVIEW_PAGE = { TEAM_RESULTS: 'team_results', OVERVIEW: 'overview' };

const ACTIVITY_EVENTS = ['pointerdown', 'pointermove', 'keydown', 'wheel', 'scroll', 'touchstart'];

function newSessionId() {
  if (typeof crypto !== 'undefined' && crypto.randomUUID) return crypto.randomUUID();
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`;
}

/**
 * Invisible T6 heartbeat. While `page` is open (for `teamCode` on a team's results page), beat
 * every 30 s, but only while the tab is visible and the teacher was active in the last 2 minutes.
 * When the tab is hidden or the teacher goes idle, one inactive beat closes the counted interval;
 * the next activity resumes beating. Leaving the page (or switching team) sends an end beat.
 * The server counts active time from the beats and groups visits into reviews.
 */
export function useReviewSession(page, teamCode = null, enabled = true) {
  useEffect(() => {
    if (!enabled || !page) return undefined;
    if (page === REVIEW_PAGE.TEAM_RESULTS && !teamCode) return undefined;

    const sessionId = newSessionId();
    let lastActivity = Date.now();
    let beating = false; // last beat sent was an active one
    let closed = false;

    const visible = () => document.visibilityState === 'visible';
    const active = () => visible() && Date.now() - lastActivity < REVIEW_IDLE_THRESHOLD_MS;
    const send = (event, isActive) => sendReviewHeartbeat({ page, teamCode, sessionId, event, active: isActive });

    const tick = () => {
      if (closed) return;
      if (active()) {
        send('beat', true);
        beating = true;
      } else if (beating) {
        send('beat', false); // hidden or idle: stop counting here
        beating = false;
      }
    };

    const onActivity = () => {
      lastActivity = Date.now();
      if (!beating && visible()) tick(); // back from idle: resume at once
    };
    const onVisibility = () => {
      if (visible()) lastActivity = Date.now();
      tick();
    };
    const close = () => {
      if (closed) return;
      closed = true;
      send('end', active());
    };

    tick();
    const timer = setInterval(tick, REVIEW_HEARTBEAT_INTERVAL_MS);
    ACTIVITY_EVENTS.forEach((type) => window.addEventListener(type, onActivity, { passive: true }));
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pagehide', close);

    return () => {
      clearInterval(timer);
      ACTIVITY_EVENTS.forEach((type) => window.removeEventListener(type, onActivity));
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pagehide', close);
      close();
    };
  }, [page, teamCode, enabled]);
}

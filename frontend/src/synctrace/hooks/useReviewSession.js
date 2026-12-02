import { useCallback, useEffect, useLayoutEffect, useRef } from 'react';
import { sendReviewHeartbeat } from '../api';

// How often the open Results page reports in, and how long without any interaction ends the
// review (the server applies the same 30-minute cutoff and ends the session at the last
// interaction, so idle time is never counted).
const HEARTBEAT_INTERVAL_MS = 60_000;
const IDLE_CUTOFF_MS = 30 * 60_000;
const ACTIVITY_EVENTS = ['pointerdown', 'pointermove', 'keydown', 'wheel', 'scroll', 'touchstart'];

/**
 * Invisible teacher review session (REQ-407, target T6): while a teacher has `teamCode`'s
 * Traceability Results open, report every minute how long since they last interacted. The
 * session ends when they leave the page or switch team (cleanup), export the report
 * (call the returned `endForExport`), or stop interacting for 30 minutes; the next interaction
 * after that starts a new session.
 */
export function useReviewSession(teamCode, enabled = true) {
  const lastInteraction = useRef(0); // set when the effect starts
  const ended = useRef(false);
  const teamRef = useRef(teamCode);

  // Layout effects run before passive cleanups, so the cleanup below already sees the new team
  // and can tell a team switch from leaving the page.
  useLayoutEffect(() => {
    teamRef.current = teamCode;
  }, [teamCode]);

  useEffect(() => {
    if (!enabled || !teamCode) return undefined;

    lastInteraction.current = Date.now();
    ended.current = false;
    const idleMs = () => Date.now() - lastInteraction.current;

    const beat = () => {
      if (ended.current) return;
      if (idleMs() >= IDLE_CUTOFF_MS) {
        ended.current = true;
        sendReviewHeartbeat(teamCode, 'end', { idleMs: idleMs(), reason: 'idle' });
        return;
      }
      sendReviewHeartbeat(teamCode, 'beat', { idleMs: idleMs() });
    };

    const onActivity = (event) => {
      lastInteraction.current = Date.now();
      // Merely moving the mouse (e.g. away from the Export dialog) does not reopen a review.
      if (ended.current && event?.type !== 'pointermove') {
        // Back after an idle end or an export: a new session starts now.
        ended.current = false;
        beat();
      }
    };
    const onVisibility = () => {
      if (document.visibilityState === 'visible') onActivity();
    };
    const onPageHide = () => {
      if (!ended.current) sendReviewHeartbeat(teamCode, 'end', { idleMs: idleMs(), reason: 'left' });
      ended.current = true;
    };

    beat();
    const timer = setInterval(beat, HEARTBEAT_INTERVAL_MS);
    ACTIVITY_EVENTS.forEach((type) => window.addEventListener(type, onActivity, { passive: true }));
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pagehide', onPageHide);

    return () => {
      clearInterval(timer);
      ACTIVITY_EVENTS.forEach((type) => window.removeEventListener(type, onActivity));
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pagehide', onPageHide);
      if (!ended.current) {
        // Unmount = left the page; a different team = switched team.
        const reason = teamRef.current && teamRef.current !== teamCode ? 'team_switch' : 'left';
        sendReviewHeartbeat(teamCode, 'end', { idleMs: idleMs(), reason });
      }
      ended.current = true;
    };
  }, [teamCode, enabled]);

  /** The report was exported: that ends this review. */
  const endForExport = useCallback(() => {
    if (!enabled || !teamCode || ended.current) return;
    ended.current = true;
    sendReviewHeartbeat(teamCode, 'end', { idleMs: Date.now() - lastInteraction.current, reason: 'export' });
  }, [teamCode, enabled]);

  return { endForExport };
}

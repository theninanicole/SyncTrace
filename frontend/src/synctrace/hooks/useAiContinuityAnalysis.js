import { useState } from 'react';
import { API_BASE_URL } from '../../api';
import { detectContinuityGaps, generateDiagnosticRecommendations } from '../api';

function generateSessionId() {
  return crypto.randomUUID
    ? crypto.randomUUID()
    : Math.random().toString(36).slice(2) + Date.now().toString(36);
}

/**
 * Runs AI continuity analysis (gap detection + diagnostic recommendations) for one team,
 * streaming progress from the backend. Shared by the teacher and student results views.
 */
export function useAiContinuityAnalysis(teamCode, { showToast, setAiFindings, setAiRecommendations, onComplete }) {
  const [running, setRunning] = useState(false);
  const [progress, setProgress] = useState({ step: '', message: '', percent: 0 });

  async function run() {
    if (!teamCode) {
      showToast?.('Select a team above to run AI analysis.', 'error');
      return;
    }

    const sessionId = generateSessionId();
    setRunning(true);
    setAiFindings([]);
    setAiRecommendations([]);

    // Gap detection and recommendations each stream their own 0–100% on the same session.
    // Map each phase's backend percent into its slice of the overall bar, and never let the
    // bar move backwards (late events from a finished phase would otherwise drag it down).
    let band = [0, 60];
    let shown = 0;
    const report = (step, message, overall) => {
      shown = Math.max(shown, Math.round(overall));
      setProgress({ step, message, percent: shown });
    };
    const enterPhase = (from, to, step, message) => {
      band = [from, to];
      report(step, message, from);
    };

    report('RECEIVED', 'Starting AI continuity analysis...', 0);

    const es = new EventSource(`${API_BASE_URL}/ai/progress/${sessionId}`);

    es.addEventListener('progress', (e) => {
      try {
        const { step, message, percent } = JSON.parse(e.data);
        // A phase's own COMPLETE is not the end of the whole run; cap it at the band's top.
        const [from, to] = band;
        const local = Math.max(0, Math.min(100, Number(percent) || 0));
        report(step === 'COMPLETE' ? 'PROCESSING' : step, message, from + ((to - from) * local) / 100);
      } catch { /* ignore parse errors */ }
    });

    es.addEventListener('done', () => {
      es.close();
    });

    es.addEventListener('error', (e) => {
      try {
        const { error: msg } = JSON.parse(e.data || '{}');
        if (msg) showToast?.(`AI analysis error: ${msg}`, 'error');
      } catch { /* ignore */ }
      es.close();
    });

    es.onerror = () => {
      es.close();
    };

    try {
      // Both detectContinuityGaps and generateDiagnosticRecommendations are scoped to a
      // single team on the backend: gap detection only counts components/mappings that
      // belong to teamCode (goals with none are skipped), and recommendations are generated
      // only from findings already tagged with that teamCode. Students are always scoped
      // to their own team server-side regardless of the teamCode sent.
      // The session id doubles as the analysis run id, so the server can tie both steps of
      // this one run together (T2 coverage version, T5 diagnosis coverage).
      // Step 1: coverage checks plus an AI review of each goal (it streams "Reviewed goal 2 of 5").
      enterPhase(2, 55, 'DETECTING', 'Checking coverage and reviewing each goal with AI...');
      const gapsData = await detectContinuityGaps(teamCode, null, sessionId);
      setAiFindings(gapsData.findings || []);
      if (gapsData.warning) showToast?.(gapsData.warning, 'error');

      enterPhase(55, 95, 'RECOMMENDING', 'Generating diagnostic recommendations...');
      const recommendationsData = await generateDiagnosticRecommendations(teamCode, 'auto', sessionId, sessionId);
      setAiRecommendations(recommendationsData.recommendations || []);

      band = [95, 99];
      report('SAVING', 'Refreshing results...', 95);
      await onComplete?.();

      band = [100, 100];
      report('COMPLETE', 'AI analysis complete', 100);

      // Say how many goals the AI actually reviewed, so "no AI findings" can't hide a review that never ran.
      const reviewed = gapsData.aiReview?.reviewedGoals ?? 0;
      const reviewNote = ` AI reviewed ${reviewed} goal${reviewed === 1 ? '' : 's'}.`;
      if (gapsData.findings.length === 0 && recommendationsData.recommendations.length === 0) {
        showToast?.(`AI analysis complete. No continuity gaps or recommendations found.${reviewNote}`, 'success');
      } else {
        showToast?.(`AI analysis complete. Found ${gapsData.count} gap(s) and ${recommendationsData.count} recommendation(s).${reviewNote}`, 'success');
      }
    } catch (err) {
      showToast?.(err.message, 'error');
    } finally {
      setRunning(false);
      es.close();
    }
  }

  return { running, progress, run };
}

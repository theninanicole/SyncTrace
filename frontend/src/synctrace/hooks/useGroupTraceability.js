import { useCallback, useEffect, useMemo, useState } from 'react';
import { fetchClassRoster } from '../../services/dashboardService';
import { useTraceabilityResultsData } from './useTraceabilityResultsData';
import { groupStatus } from './useGroupOverview';
import { objectiveCoverage } from '../constants';

function mapBackendStatus(status) {
  switch (status) {
    case 'READY':
      return 'ready';
    case 'ON_TRACK':
      return 'revision';
    case 'AT_RISK':
    case 'BLOCKED':
      return 'critical';
    default:
      return 'critical';
  }
}

/**
 * Group (per-team) view of the traceability results. Rows, findings and analysis status
 * come from the same hook the Traceability Results page uses, so both pages always agree.
 * Previously this hook rebuilt the matrix itself and filtered components through the
 * teacher's evaluation history on the client; whenever that history request failed or
 * was slow every cell rendered as "Missing", and the status column never saw the
 * analysis run, which made results look different from one visit to the next.
 */
export function useGroupTraceability(teamCode, showToast) {
  const {
    loading,
    rows,
    activeDocTypes,
    aiIssues,
    analysisStatus,
    mappingActivity,
    analyzed,
    summary,
    refresh,
    reviewIssue,
    undoIssueReview,
  } = useTraceabilityResultsData(teamCode, { showToast, enabled: Boolean(teamCode), includeSummary: true });

  const [section, setSection] = useState('');
  useEffect(() => {
    let cancelled = false;
    if (!teamCode) return undefined;
    fetchClassRoster()
      .catch(() => [])
      .then((roster) => {
        if (cancelled) return;
        const match = roster.find((s) => s.groupCode?.toUpperCase() === teamCode.toUpperCase());
        setSection(match?.section || '');
      });
    return () => { cancelled = true; };
  }, [teamCode]);

  const derived = useMemo(() => {
    let lastTraceability = null;
    // SMART goal coverage: covered objective-stage pairs ÷ (objectives × active stages).
    const { covered: coveredCount, total: totalCells } = objectiveCoverage(rows, activeDocTypes);
    rows.forEach((row) => {
      activeDocTypes.forEach((dt) => (row.cells[dt] || []).forEach((component) => {
        const updatedAt = component.mappingCreatedAt || component.createdAt;
        if (updatedAt && (!lastTraceability || new Date(updatedAt) > new Date(lastTraceability))) {
          lastTraceability = updatedAt;
        }
      }));
    });
    const percent = totalCells > 0 ? Math.round((coveredCount / totalCells) * 100) : 0;
    // Same rule as the Overview: the latest recorded mapping change; mapping timestamps stand in
    // only for a team with an analysis; a team with neither shows no date.
    const updatedAt = mappingActivity?.performedAt || (analyzed ? lastTraceability : null);
    return { coveredCount, totalCells, percent, lastTraceability: updatedAt };
  }, [activeDocTypes, rows, mappingActivity, analyzed]);

  const reload = useCallback(() => refresh(), [refresh]);

  return {
    loading,
    section,
    rows,
    activeDocTypes,
    ...derived,
    status: summary ? mapBackendStatus(summary.status) : groupStatus(derived.coveredCount, derived.totalCells),
    // The backend score is computed from the same clusters and findings shown in the matrix.
    readinessScore: typeof summary?.readinessScore === 'number' ? summary.readinessScore : derived.percent,
    readinessStatus: summary?.status ?? null,
    findingCount: summary?.totalFindings ?? 0,
    // Gaps dismissed in review; already left out of findingCount and the readiness score.
    dismissedCount: summary?.dismissedFindings ?? 0,
    aiIssues,
    analysisStatus,
    reload,
    reviewIssue,
    undoIssueReview,
  };
}

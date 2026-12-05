import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  getSmartGoals,
  getAllGoalComponents,
  getContinuityFindings,
  getContinuityAnalysisStatus,
  getContinuitySummary,
  getDiagnosticRecommendations,
  getLatestMappingActivity,
  reviewContinuityFinding,
  undoContinuityFindingReview,
} from '../api';
import {
  DOC_TYPES,
  calculateTraceabilityMetrics,
  isStageCovered,
  unrealizedStages,
  objectiveIdsOf,
  groupGoalsIntoClusters,
  resolveActiveDocTypes,
} from '../constants';
import { buildAiIssues } from '../utils/gapIssues';
import { useMappingsChangedRefresh } from '../utils/mappingEvents';

export function isAnalysisStale(analysisStatus, mappingActivity) {
  const analyzedAt = analysisStatus?.lastAnalyzedAt;
  const changedAt = mappingActivity?.performedAt;
  return Boolean(analyzedAt && changedAt && new Date(changedAt) > new Date(analyzedAt));
}

/**
 * Single loader for a team's traceability matrix. The teacher Results page, the teacher
 * group page and the student Results card all read through this hook so they always show
 * the same rows, cells and Passed/Failed status for the same team.
 */
export function useTraceabilityResultsData(teamCode, options = {}) {
  const { showToast, enabled = true, includeSummary = false } = options;
  const [goals, setGoals] = useState([]);
  const [componentsByGoal, setComponentsByGoal] = useState({});
  const [loading, setLoading] = useState(true);
  const [aiFindings, setAiFindings] = useState([]);
  const [aiRecommendations, setAiRecommendations] = useState([]);
  const [analysisStatus, setAnalysisStatus] = useState(null);
  const [mappingActivity, setMappingActivity] = useState(null);
  const [summary, setSummary] = useState(null);
  // Switching teams quickly can leave an older request in flight; only the latest may
  // write state, otherwise one team's findings can land on another team's matrix.
  const requestIdRef = useRef(0);

  // silent: background refreshes keep the current matrix on screen instead of a loading state.
  const loadResults = useCallback(async ({ silent = false } = {}) => {
    const requestId = ++requestIdRef.current;
    if (!enabled) {
      setGoals([]);
      setComponentsByGoal({});
      setAiFindings([]);
      setAiRecommendations([]);
      setAnalysisStatus(null);
      setSummary(null);
      setLoading(false);
      return;
    }

    if (!silent) setLoading(true);
    try {
      const [goalList, allGoalComponents, findingsData, analysisStatusData, recommendationsData, activity, summaryData] = await Promise.all([
        getSmartGoals(teamCode || undefined),
        getAllGoalComponents(teamCode || undefined),
        teamCode ? getContinuityFindings(teamCode).catch(() => ({ findings: [] })) : { findings: [] },
        teamCode ? getContinuityAnalysisStatus(teamCode).catch(() => null) : null,
        teamCode ? getDiagnosticRecommendations(teamCode).catch(() => ({ recommendations: [] })) : { recommendations: [] },
        teamCode ? getLatestMappingActivity(teamCode).catch(() => null) : null,
        teamCode && includeSummary ? getContinuitySummary(teamCode).catch(() => null) : null,
      ]);
      if (requestId !== requestIdRef.current) return;
      setGoals(goalList);
      setComponentsByGoal(allGoalComponents);
      setAiFindings(findingsData.findings || []);
      setAnalysisStatus(analysisStatusData);
      setAiRecommendations(recommendationsData.recommendations || []);
      setMappingActivity(activity);
      setSummary(summaryData);
    } catch (err) {
      if (requestId !== requestIdRef.current) return;
      if (!silent) showToast?.(err.message, 'error');
    } finally {
      if (!silent && requestId === requestIdRef.current) setLoading(false);
    }
  }, [enabled, includeSummary, showToast, teamCode]);

  useEffect(() => {
    loadResults();
  }, [loadResults]);

  const refreshSilently = useCallback(() => {
    if (enabled) loadResults({ silent: true });
  }, [enabled, loadResults]);
  useMappingsChangedRefresh(teamCode, refreshSilently, { pollMs: 30000 });

  // An analysis describes the mapping as it was when it ran; once the mapping has been saved
  // or changed since, it no longer applies and is hidden until the analysis is run again.
  const analysisCurrent = !isAnalysisStale(analysisStatus, mappingActivity);
  const currentFindings = useMemo(() => (analysisCurrent ? aiFindings : []), [analysisCurrent, aiFindings]);
  const currentRecommendations = useMemo(
    () => (analysisCurrent ? aiRecommendations : []),
    [analysisCurrent, aiRecommendations],
  );

  const baseRows = useMemo(() => {
    return groupGoalsIntoClusters(goals).map((cluster, clusterIndex) => {
      const memberGoalIds = [cluster.primary.id, ...cluster.children.map((child) => child.id)];
      const mappedById = new Map();
      memberGoalIds.forEach((goalId) => {
        const mapped = componentsByGoal[goalId] || componentsByGoal[String(goalId)] || [];
        mapped.forEach((component) => {
          mappedById.set(component.id ?? `${component.docType}:${component.name}`, component);
        });
      });
      const cells = {};
      DOC_TYPES.forEach((dt) => {
        cells[dt] = [...mappedById.values()].filter((component) => component.docType === dt);
      });
      // REQ-309: a dismissed gap was judged a false positive, so it no longer fails the row.
      // Confirmed and not-yet-reviewed gaps still count.
      const validationIssues = [];
      const dismissedIssues = [];
      const openFindings = [];
      const memberGoalIdSet = new Set(memberGoalIds);
      currentFindings
        .filter((finding) => memberGoalIdSet.has(finding.goalId))
        .forEach((finding) => {
          if (finding.review?.status === 'DISMISSED') dismissedIssues.push(finding.description);
          else {
            validationIssues.push(finding.description);
            openFindings.push(finding);
          }
        });
      return {
        goalId: cluster.id,
        memberGoalIds,
        // Numbered by position within the team (G1, G2, …), matching the group view.
        code: `G${clusterIndex + 1}`,
        description: cluster.primary.description,
        specificDescriptions: cluster.children.map((child) => child.description),
        teamCode: cluster.primary.teamCode || '',
        cells,
        // Stages whose components don't realize the goal, by the latest analysis.
        unrealizedStages: unrealizedStages(memberGoalIds, openFindings),
        // What SMART goal coverage counts: the goal's transactions and their open gaps.
        objectiveIds: objectiveIdsOf(cluster),
        openFindings,
        aligned: validationIssues.length === 0,
        validationIssues,
        dismissedIssues,
        createdAt: cluster.primary.createdAt,
      };
    });
  }, [currentFindings, componentsByGoal, goals]);

  const activeDocTypes = useMemo(
    () => resolveActiveDocTypes(baseRows),
    [baseRows],
  );

  const rows = useMemo(() => baseRows.map((row) => ({
    ...row,
    activeDocTypes,
    coveredTypes: activeDocTypes.filter((docType) => isStageCovered(row, docType)).length,
  })), [activeDocTypes, baseRows]);

  const metrics = useMemo(
    () => calculateTraceabilityMetrics(rows, activeDocTypes),
    [activeDocTypes, rows],
  );

  const goalCodeById = useMemo(() => {
    const codeById = new Map();
    rows.forEach((row) => {
      row.memberGoalIds.forEach((goalId) => codeById.set(goalId, row.code));
    });
    return codeById;
  }, [rows]);

  const aiIssues = useMemo(
    () => buildAiIssues(currentFindings, currentRecommendations, goalCodeById),
    [currentFindings, currentRecommendations, goalCodeById],
  );

  // REQ-309: Confirm / Dismiss. The server answers with the gap's new review state, which is
  // applied to every current finding of the same gap.
  // Readiness is computed on the server and ignores dismissed gaps, so reload it after a review.
  const applyReview = useCallback((findingId, review) => {
    setAiFindings((current) => current.map((f) => (f.id === findingId ? { ...f, review } : f)));
    if (includeSummary && teamCode) {
      const requestId = requestIdRef.current;
      getContinuitySummary(teamCode)
        .then((data) => { if (requestId === requestIdRef.current) setSummary(data); })
        .catch(() => { /* keep the previous summary */ });
    }
  }, [includeSummary, teamCode]);

  const reviewIssue = useCallback(async (issue, decision, reason) => {
    try {
      const { review } = await reviewContinuityFinding(issue.findingId, decision, reason);
      applyReview(issue.findingId, review);
      showToast?.(decision === 'CONFIRMED' ? 'Gap confirmed.' : 'Gap dismissed.', 'success');
    } catch (err) {
      showToast?.(err.message, 'error');
    }
  }, [applyReview, showToast]);

  const undoIssueReview = useCallback(async (issue) => {
    try {
      const { review } = await undoContinuityFindingReview(issue.findingId);
      applyReview(issue.findingId, review);
      showToast?.('Review undone.', 'success');
    } catch (err) {
      showToast?.(err.message, 'error');
    }
  }, [applyReview, showToast]);

  return {
    goals,
    componentsByGoal,
    reviewIssue,
    undoIssueReview,
    loading,
    rows,
    activeDocTypes,
    metrics,
    aiFindings: currentFindings,
    aiRecommendations: currentRecommendations,
    analysisStatus: analysisCurrent ? analysisStatus : null,
    // Coverage needs the analysis to tell whether components realize their goals: only score it
    // once an analysis has run on the current mapping.
    coverageScored: analysisCurrent && Boolean(analysisStatus?.lastAnalyzedAt),
    // Latest recorded mapping change, and whether the team has any analysis (current or not).
    mappingActivity,
    analyzed: Boolean(analysisStatus?.lastAnalyzedAt),
    summary,
    aiIssues,
    setAiFindings,
    setAiRecommendations,
    refresh: () => loadResults(),
  };
}

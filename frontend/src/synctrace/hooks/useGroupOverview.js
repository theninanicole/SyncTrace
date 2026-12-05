import { useCallback, useEffect, useState } from 'react';
import {
  getSmartGoals,
  getAllGoalComponents,
  getContinuityFindings,
  getContinuityAnalysisStatus,
  getLatestMappingActivity,
} from '../api';
import { fetchClassRoster } from '../../services/dashboardService';
import {
  DOC_TYPES,
  clusterCategoryStatus,
  groupGoalsIntoClusters,
  objectiveIdsOf,
  objectivesCovered,
  resolveActiveDocTypes,
} from '../constants';
import { isAnalysisStale } from './useTraceabilityResultsData';

/**
 * A team's latest analysis, as the Results page uses it: its open (not dismissed) findings,
 * and whether it scores the current mapping (an analysis exists and no mapping changed since).
 */
async function loadTeamAnalysis(teamCode) {
  const [findingsData, status, activity] = await Promise.all([
    getContinuityFindings(teamCode).catch(() => ({ findings: [] })),
    getContinuityAnalysisStatus(teamCode).catch(() => null),
    getLatestMappingActivity(teamCode).catch(() => null),
  ]);
  const scored = Boolean(status?.lastAnalyzedAt) && !isAnalysisStale(status, activity);
  const openFindings = (findingsData?.findings || []).filter((f) => f.review?.status !== 'DISMISSED');
  return {
    scored,
    openFindings,
    analyzed: Boolean(status?.lastAnalyzedAt),
    lastActivityAt: activity?.performedAt || null,
  };
}

export function groupStatus(coveredCount, totalCells) {
  if (totalCells === 0 || coveredCount === 0) return 'critical';
  if (coveredCount === totalCells) return 'ready';
  return 'revision';
}

export const STATUS_META = {
  ready:    { label: 'Ready',          chip: 'status-chip--sent' },
  revision: { label: 'Needs Revision', chip: 'status-chip--pending' },
  critical: { label: 'Critical Gap',   chip: 'status-chip--critical' },
  unscored: { label: 'Not Analyzed',   chip: 'status-chip--neutral' },
};

export function useGroupOverview(showToast) {
  const [goals, setGoals] = useState([]);
  const [groups, setGroups] = useState([]);
  const [loading, setLoading] = useState(true);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [goalList, roster, componentsByGoal] = await Promise.all([
        getSmartGoals(),
        fetchClassRoster().catch(() => []),
        getAllGoalComponents().catch(() => ({})),
      ]);
      setGoals(goalList);

      const teamSectionMap = new Map();
      const displayCodeByKey = new Map();
      const teamKeys = new Set();

      roster.forEach((s) => {
        if (!s.groupCode) return;
        const key = s.groupCode.toUpperCase();
        teamKeys.add(key);
        if (!displayCodeByKey.has(key)) displayCodeByKey.set(key, s.groupCode);
        if (s.section && !teamSectionMap.has(key)) teamSectionMap.set(key, s.section);
      });

      // Goals are team-scoped, so a team's coverage is measured against its own goal
      // clusters (the rows of its matrix) — not against every team's goals combined, and
      // without guessing ownership from the teacher's evaluation history.
      const goalsByTeam = new Map();
      goalList.forEach((goal) => {
        if (!goal.teamCode) return;
        const key = goal.teamCode.toUpperCase();
        teamKeys.add(key);
        if (!displayCodeByKey.has(key)) displayCodeByKey.set(key, goal.teamCode);
        if (!goalsByTeam.has(key)) goalsByTeam.set(key, []);
        goalsByTeam.get(key).push(goal);
      });

      const sortedKeys = [...teamKeys].sort((a, b) => a.localeCompare(b));
      const analyses = await Promise.all(sortedKeys.map((key) => (goalsByTeam.has(key)
        ? loadTeamAnalysis(displayCodeByKey.get(key) || key)
        : { scored: false, openFindings: [], analyzed: false, lastActivityAt: null })));

      const groupList = sortedKeys.map((key, teamIndex) => {
        const teamCode = displayCodeByKey.get(key) || key;
        const analysis = analyses[teamIndex];
        const clusters = groupGoalsIntoClusters(goalsByTeam.get(key) || []);
        let lastTraceability = null;
        const goalData = clusters.map((cluster, index) => {
          const docTypeStatus = clusterCategoryStatus(cluster, DOC_TYPES);
          const cells = {};
          DOC_TYPES.forEach((docType) => {
            cells[docType] = docTypeStatus[docType] ? [{}] : [];
          });
          const components = [];
          [cluster.primary, ...cluster.children].forEach((member) => {
            (componentsByGoal[member.id] || componentsByGoal[String(member.id)] || []).forEach((c) => {
              components.push(c);
              const updatedAt = c.mappingCreatedAt || c.createdAt;
              if (updatedAt && (!lastTraceability || new Date(updatedAt) > new Date(lastTraceability))) {
                lastTraceability = updatedAt;
              }
            });
          });
          return {
            goalId: cluster.id,
            index,
            description: cluster.primary.description,
            docTypeStatus,
            cells,
            components,
            memberGoalIds: [cluster.primary, ...cluster.children].map((member) => member.id),
            objectiveIds: objectiveIdsOf(cluster),
          };
        });
        const activeDocTypes = resolveActiveDocTypes(goalData);
        const scoredGoals = goalData.map((goal) => {
          // Same rule as the Results page and T2: an objective counts in a stage when the goal has
          // every required component there and no open gap of the latest analysis names it.
          const members = new Set(goal.memberGoalIds.map(String));
          const row = {
            cells: Object.fromEntries(DOC_TYPES.map((docType) => [
              docType, goal.components.filter((c) => c.docType === docType)])),
            objectiveIds: goal.objectiveIds,
            openFindings: analysis.openFindings.filter((f) => members.has(String(f.goalId))),
          };
          return {
            goalId: goal.goalId,
            index: goal.index,
            description: goal.description,
            docTypeStatus: goal.docTypeStatus,
            coveredCount: activeDocTypes.reduce((sum, docType) => sum + objectivesCovered(row, docType), 0),
            totalCount: goal.objectiveIds.length * activeDocTypes.length,
          };
        });
        const totalCells = scoredGoals.reduce((sum, g) => sum + g.totalCount, 0);
        const coveredCount = scoredGoals.reduce((sum, g) => sum + g.coveredCount, 0);
        // SMART goal coverage: objectives covered per stage ÷ (objectives × reached stages). Like
        // the Results page, it is scored only by an analysis of the current mapping; until then "—".
        const percent = !analysis.scored ? null
          : totalCells > 0 ? Math.round((coveredCount / totalCells) * 100) : 0;

        // "Traceability updated at": the latest recorded mapping change. Mapping timestamps stand in
        // only for a team with an analysis (its activity may predate the log); a team with neither
        // shows no date.
        const traceabilityUpdatedAt = analysis.lastActivityAt
          || (analysis.analyzed ? lastTraceability : null);

        return {
          teamCode,
          section: teamSectionMap.get(key) || '',
          percent,
          coveredCount,
          totalCells,
          // Without an analysis of the current mapping there is nothing to judge readiness on.
          status: analysis.scored ? groupStatus(coveredCount, totalCells) : 'unscored',
          lastTraceability: traceabilityUpdatedAt,
          perGoal: scoredGoals,
          activeDocTypes,
          readinessScore: percent,
          readinessStatus: null,
          findingCount: null,
        };
      });

      setGroups(groupList);
    } catch (err) {
      showToast?.(err.message, 'error');
    } finally {
      setLoading(false);
    }
  }, [showToast]);

  useEffect(() => {
    load();
  }, [load]);

  return { goals, groups, loading, reload: load };
}

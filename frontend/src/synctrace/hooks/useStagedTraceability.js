import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  getSmartGoals,
  createSmartGoal,
  updateSmartGoal,
  deleteSmartGoal,
  extractSmartGoalsFromProposal,
  saveReviewedSmartGoals,
  getTraceComponents,
  extractTraceComponents,
  createTraceComponent,
  deleteTraceComponent,
  getStagedMappings,
  addStagedMappings,
  removeStagedMapping,
  syncStagedMappings,
} from '../api';
import { notifyMappingsChanged, useMappingsChangedRefresh } from '../utils/mappingEvents';
import { useStageHeartbeat } from './useStageHeartbeat';
import { API_BASE_URL, getEvaluationHistory } from '../../api';
import { extractSubmissionMeta } from '../../utils/dashboardUtils';
import {
  STAGES,
  COMPONENT_DOC_TYPES,
  artifactKindLabel,
  formatArtifactKind,
  groupGoalsIntoClusters,
  componentLabel,
  DOC_TYPE_LABELS,
} from '../constants';

/**
 * The staged mapping chain (stage, sourceId, targetId) is shared per team on the server, so
 * every teacher and student sees the same workspace. Save Mapping asks the server to turn
 * the chain into the GoalComponentMapping rows that continuity detection, readiness
 * scoring, audit export and the results matrix read.
 *
 * Before the workspace was shared it lived in each browser's localStorage. The first time
 * a team's shared workspace is empty, this browser's old chain for that team is uploaded
 * so earlier work isn't lost.
 */
const LEGACY_MAPPINGS_STORAGE_KEY = 'synctrace.stagedMappings';
const LEGACY_SEEDED_KEY = 'synctrace.stagedMappings.seeded';

function loadLegacyMappings() {
  try {
    const parsed = JSON.parse(localStorage.getItem(LEGACY_MAPPINGS_STORAGE_KEY) || '[]');
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

function legacySeedDone(teamCode) {
  try {
    return JSON.parse(localStorage.getItem(LEGACY_SEEDED_KEY) || '[]').includes(teamCode.toUpperCase());
  } catch {
    return true;
  }
}

function markLegacySeedDone(teamCode) {
  try {
    const done = JSON.parse(localStorage.getItem(LEGACY_SEEDED_KEY) || '[]');
    localStorage.setItem(LEGACY_SEEDED_KEY, JSON.stringify([...new Set([...done, teamCode.toUpperCase()])]));
  } catch {
    // localStorage unavailable — nothing to seed from anyway.
  }
}

function toWorkspaceMapping(row) {
  return { id: row.id, stage: row.stage, sourceId: row.sourceId, targetId: row.targetId, origin: row.origin || 'MANUAL' };
}

/** A component id can be a target in any stage and a source in any stage but PROPOSAL_SRS. */
function referencesComponent(mapping, componentId) {
  return mapping.targetId === componentId
    || (mapping.sourceId === componentId && mapping.stage !== 'PROPOSAL_SRS');
}

function emptyComponentLibrary() {
  return COMPONENT_DOC_TYPES.reduce((acc, dt) => {
    acc[dt] = [];
    return acc;
  }, {});
}

/** Short label for a mapping end: G1, G2… for SMART goals, the document code for components. */
function mappingItemLabel(item) {
  if (!item) return 'component';
  return item.code || componentLabel(item);
}

function computeStageStatus({ stage, sourceItems, targetItems, mappingsForStage }) {
  if (!stage) return 'Not Started';
  if (sourceItems.length === 0 || targetItems.length === 0) return 'Needs Attention';
  if (mappingsForStage.length === 0) return 'Not Started';
  const mappedSourceIds = new Set(mappingsForStage.map((m) => m.sourceId));
  const allSourcesMapped = sourceItems.every((s) => mappedSourceIds.has(s.id));
  return allSourcesMapped ? 'Mapped' : 'In Progress';
}

/**
 * Opens the extraction's progress stream. Resolves once the stream is connected, so no event
 * is lost to the extraction finishing first; a stream that cannot connect only costs the live
 * updates, never the extraction itself.
 */
export function openProgressStream(sessionId, onProgress) {
  const es = new EventSource(`${API_BASE_URL}/ai/progress/${sessionId}`);
  es.addEventListener('progress', (e) => {
    try {
      onProgress(JSON.parse(e.data));
    } catch { /* ignore parse errors */ }
  });
  es.addEventListener('done', () => es.close());
  return new Promise((resolve) => {
    const connected = () => resolve(es);
    es.onopen = connected;
    es.onerror = () => {
      es.close();
      connected();
    };
    setTimeout(connected, 2000);
  });
}

/**
 * Staged traceability workspace. SMART goals, components and the source-to-target
 * mapping chain are all shared, backend-persisted data for the team; saveMapping()
 * publishes the chain to the goal-to-component links the results read.
 */
export function useStagedTraceability(showToast, teamCode) {
  const [selectedStage, setSelectedStageState] = useState(STAGES[0].key);
  // Invisible validation metric M4: time spent on the open stage.
  useStageHeartbeat(teamCode, selectedStage);
  const [selectedSourceId, setSelectedSourceId] = useState(null);
  const [selectedTargetIds, setSelectedTargetIds] = useState(() => new Set());

  const [smartGoals, setSmartGoals] = useState([]);
  const [loadingGoals, setLoadingGoals] = useState(false);
  const [extractingGoals, setExtractingGoals] = useState(false);

  const [components, setComponents] = useState(emptyComponentLibrary);
  const [loadingComponents, setLoadingComponents] = useState(false);
  const [extractingComponents, setExtractingComponents] = useState(false);
  const [extractionProgress, setExtractionProgress] = useState(null); // { message, percent } while extracting

  const [mappings, setMappings] = useState([]);
  const [mappingsLoaded, setMappingsLoaded] = useState(false);

  // Document types this team has an evaluated submission for (SRS, SDD, …). The SRS → target
  // stages unlock only once the target document has been evaluated. null = still loading.
  const [evaluatedDocTypes, setEvaluatedDocTypes] = useState(null);

  const [saveState, setSaveState] = useState('idle'); // idle | saving | verifying
  const [verification, setVerification] = useState({ status: 'idle', message: null, verifiedAt: null });
  const [lastError, setLastError] = useState(null);

  // Switching teams while a load is still running used to let the earlier team's response
  // land last (or clear the loading flag early), leaving the wrong or no data until a page
  // refresh. Each loader only applies the response of its latest request.
  const goalsRequestRef = useRef(0);
  const componentsRequestRef = useRef(0);
  const mappingsRequestRef = useRef(0);

  const loadSmartGoals = useCallback(async () => {
    const requestId = ++goalsRequestRef.current;
    setLoadingGoals(true);
    try {
      const data = await getSmartGoals(teamCode || undefined);
      if (requestId === goalsRequestRef.current) setSmartGoals(data);
    } catch (err) {
      if (requestId === goalsRequestRef.current) showToast?.(err.message, 'error');
    } finally {
      if (requestId === goalsRequestRef.current) setLoadingGoals(false);
    }
  }, [teamCode, showToast]);

  const loadComponents = useCallback(async () => {
    const requestId = ++componentsRequestRef.current;
    setLoadingComponents(true);
    try {
      const [allComponents, history] = await Promise.all([
        getTraceComponents(undefined, undefined, teamCode),
        getEvaluationHistory().catch(() => []),
      ]);
      if (requestId !== componentsRequestRef.current) return;
      const historyTeamMap = new Map(
        history.map((h) => [h.id, extractSubmissionMeta(h.fileName).teamCode])
      );

      const next = emptyComponentLibrary();
      allComponents.forEach((c) => {
        if (!next[c.docType]) return; // PROPOSAL components live in SmartGoals, not here
        const ownerTeam = c.sourceHistoryId ? historyTeamMap.get(c.sourceHistoryId) : null;
        if (teamCode && ownerTeam && ownerTeam.toUpperCase() !== teamCode.toUpperCase()) return;
        next[c.docType].push({
          id: c.id,
          docType: c.docType,
          name: c.name,
          type: artifactKindLabel(c.artifactKind) || formatArtifactKind(c.artifactKind) || 'Component',
          description: c.content || '',
          codeName: c.codeName || '',
          origin: c.aiExtracted ? 'extracted' : 'manual',
        });
      });
      setComponents(next);
    } catch (err) {
      if (requestId === componentsRequestRef.current) showToast?.(err.message, 'error');
    } finally {
      if (requestId === componentsRequestRef.current) setLoadingComponents(false);
    }
  }, [teamCode, showToast]);

  useEffect(() => {
    loadSmartGoals();
    loadComponents();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [teamCode]);

  const loadMappings = useCallback(async () => {
    const requestId = ++mappingsRequestRef.current;
    if (!teamCode) {
      setMappings([]);
      setMappingsLoaded(false);
      return;
    }
    try {
      const rows = await getStagedMappings(teamCode);
      if (requestId !== mappingsRequestRef.current) return;
      setMappings(rows.map(toWorkspaceMapping));
      setMappingsLoaded(true);
    } catch (err) {
      if (requestId === mappingsRequestRef.current) showToast?.(err.message, 'error');
    }
  }, [teamCode, showToast]);

  useEffect(() => {
    setMappingsLoaded(false);
    loadMappings();
  }, [loadMappings]);

  // Edits and saves by other users (or other tabs), including teacher changes to SMART
  // goals, show up without a reload.
  const refreshShared = useCallback(() => {
    loadMappings();
    loadSmartGoals();
  }, [loadMappings, loadSmartGoals]);
  useMappingsChangedRefresh(teamCode, refreshShared, { pollMs: 30000 });

  // One-time upload of this browser's pre-sharing chain into an empty shared workspace.
  useEffect(() => {
    if (!teamCode || !mappingsLoaded || mappings.length > 0 || loadingGoals || loadingComponents) return;
    if (legacySeedDone(teamCode)) return;
    const goalIds = new Set(groupGoalsIntoClusters(smartGoals).map((cluster) => cluster.id));
    const componentIds = new Set(Object.values(components).flat().map((c) => c.id));
    const known = (id, isGoal) => (isGoal ? goalIds.has(id) : componentIds.has(id));
    const legacy = loadLegacyMappings().filter((m) => STAGES.some((s) => s.key === m.stage)
      && known(m.sourceId, m.stage === 'PROPOSAL_SRS') && known(m.targetId, false));
    markLegacySeedDone(teamCode);
    if (legacy.length === 0) return;
    Promise.allSettled(legacy.map((m) => addStagedMappings(teamCode, [
      { stage: m.stage, sourceId: m.sourceId, targetId: m.targetId },
    ]))).then(() => {
      loadMappings();
      showToast?.('Your earlier mapping work was added to the shared workspace. Save Mapping to publish it.', 'info');
    });
  }, [teamCode, mappingsLoaded, mappings.length, loadingGoals, loadingComponents, smartGoals, components, loadMappings, showToast]);

  const stage = useMemo(() => STAGES.find((s) => s.key === selectedStage) || STAGES[0], [selectedStage]);

  useEffect(() => {
    let cancelled = false;
    setEvaluatedDocTypes(null);
    if (!teamCode) return undefined;
    getEvaluationHistory(teamCode)
      .then((history) => {
        if (cancelled) return;
        setEvaluatedDocTypes(new Set(
          (history || []).map((h) => extractSubmissionMeta(h.fileName).documentType).filter(Boolean)
        ));
      })
      // If history can't be loaded, don't lock anyone out over it.
      .catch(() => { if (!cancelled) setEvaluatedDocTypes(new Set(STAGES.flatMap((s) => [s.sourceType, s.targetType]))); });
    return () => { cancelled = true; };
  }, [teamCode]);

  // SMART Goals as matrix rows (G1, G2, …) and, for each SRS component mapped in Proposal → SRS,
  // the goals it belongs to. The SRS → target stages list their sources under these goals.
  const goalRows = useMemo(
    () => groupGoalsIntoClusters(smartGoals).map((cluster, index) => ({
      id: cluster.id,
      code: `G${index + 1}`,
      memberIds: [cluster.id, ...cluster.children.map((child) => child.id)],
      description: cluster.primary.description || '',
      specifics: cluster.children.map((child) => child.description || ''),
    })),
    [smartGoals]
  );

  const srsGoalIndexes = useMemo(() => {
    const rowByMember = new Map();
    goalRows.forEach((row, index) => row.memberIds.forEach((id) => rowByMember.set(id, index)));
    const result = new Map(); // SRS component id -> Set of goal row indexes
    mappings.filter((m) => m.stage === 'PROPOSAL_SRS').forEach((m) => {
      const index = rowByMember.get(m.sourceId);
      if (index === undefined) return;
      if (!result.has(m.targetId)) result.set(m.targetId, new Set());
      result.get(m.targetId).add(index);
    });
    return result;
  }, [goalRows, mappings]);

  /**
   * Unlock rule for the stages that start from the SRS (SRS → SDD, STD, SPMP): the team has an
   * evaluated submission of the target document, and every SMART Goal has at least one SRS
   * component from Proposal → SRS. Returns { locked, reasons } per stage key.
   */
  const stageLocks = useMemo(() => {
    const locks = {};
    STAGES.forEach((s) => {
      if (s.sourceType !== 'SRS') {
        locks[s.key] = { locked: false, reasons: [] };
        return;
      }
      const reasons = [];
      if (evaluatedDocTypes && !evaluatedDocTypes.has(s.targetType)) {
        reasons.push(`The ${DOC_TYPE_LABELS[s.targetType] || s.targetType} has not been submitted and evaluated yet.`);
      }
      if (!loadingGoals && mappingsLoaded) {
        if (goalRows.length === 0) {
          reasons.push('No SMART Goals yet. Extract or add them in Proposal → SRS.');
        } else {
          const covered = new Set();
          srsGoalIndexes.forEach((indexes) => indexes.forEach((i) => covered.add(i)));
          const missing = goalRows.filter((_, i) => !covered.has(i)).map((row) => row.code);
          if (missing.length) {
            reasons.push(`Proposal → SRS is not finished: ${missing.join(', ')} ${missing.length === 1 ? 'has' : 'have'} no SRS component yet.`);
          }
        }
      }
      locks[s.key] = { locked: reasons.length > 0, reasons };
    });
    return locks;
  }, [evaluatedDocTypes, loadingGoals, mappingsLoaded, goalRows, srsGoalIndexes]);

  // Each doc type is produced as a target by exactly one earlier stage. A component only
  // becomes a valid source once it's been mapped as a target in that preceding stage.
  const precedingStage = useMemo(
    () => STAGES.find((s) => s.targetType === stage.sourceType) || null,
    [stage]
  );

  // Stages whose source is a SMART Goal besides Proposal → SRS (mirrors GOAL_SOURCE_STAGES on the server).
  const goalSource = stage.sourceType === 'SRS';

  // A GENERAL objective and its SPECIFIC children are treated as one SMART Goal:
  // only the cluster (keyed by the GENERAL/orphan-SPECIFIC id) is a mappable source.
  const sourceItems = useMemo(() => {
    if (stage.sourceType === 'PROPOSAL') {
      return groupGoalsIntoClusters(smartGoals).map((cluster, index) => ({
        id: cluster.id,
        // Numbered like the SMART goal column, Results matrix and Issues panel (G1, G2, …).
        code: `G${index + 1}`,
        description: cluster.primary.description,
        goalKind: cluster.primary.goalKind,
      }));
    }
    // SRS → SDD / STD / SPMP are mapped per SMART Goal: the goal is the source (G3 → SD-09),
    // and its SRS components from Proposal → SRS are shown on its card as a guide.
    if (goalSource) {
      const srsLibrary = components.SRS || [];
      return goalRows.map((row, index) => ({
        id: row.id,
        code: row.code,
        description: row.description,
        specifics: row.specifics,
        srsComponents: srsLibrary.filter((c) => srsGoalIndexes.get(c.id)?.has(index)),
      }));
    }
    const library = components[stage.sourceType] || [];
    if (!precedingStage) return library;
    const mappedIds = new Set(
      mappings.filter((m) => m.stage === precedingStage.key).map((m) => m.targetId)
    );
    return library.filter((item) => mappedIds.has(item.id));
  }, [stage, goalSource, goalRows, srsGoalIndexes, precedingStage, smartGoals, components, mappings]);

  const targetItems = useMemo(() => components[stage.targetType] || [], [stage, components]);


  const mappingsForStage = useMemo(
    () => mappings.filter((m) => m.stage === selectedStage),
    [mappings, selectedStage]
  );

  // Coverage counts source items with at least one target; a source may have many.
  const coverage = useMemo(() => {
    const mappedSourceIds = new Set(mappingsForStage.map((m) => m.sourceId));
    const total = sourceItems.length;
    const mapped = sourceItems.filter((s) => mappedSourceIds.has(s.id)).length;
    return {
      total,
      mapped,
      unmapped: total - mapped,
      percent: total === 0 ? 0 : Math.round((mapped / total) * 100),
    };
  }, [sourceItems, mappingsForStage]);

  const stageStatus = useMemo(
    () => computeStageStatus({ stage, sourceItems, targetItems, mappingsForStage }),
    [stage, sourceItems, targetItems, mappingsForStage]
  );

  function setSelectedStage(key) {
    setSelectedStageState(key);
    setSelectedSourceId(null);
    setSelectedTargetIds(new Set());
  }

  function selectSource(id) {
    setSelectedSourceId((prev) => (prev === id ? null : id));
  }

  function selectTarget(id) {
    setSelectedTargetIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  function clearTargetSelection() {
    setSelectedTargetIds(new Set());
  }

  async function establishMapping() {
    if (!selectedSourceId || selectedTargetIds.size === 0) return;
    if (!teamCode) {
      showToast?.('Select a team before mapping.', 'error');
      return;
    }
    // Many-to-many: a source can gain more targets and a target can serve many sources.
    // Only the exact same source → target pair is rejected as a duplicate.
    const existingTargetIds = new Set(
      mappingsForStage.filter((m) => m.sourceId === selectedSourceId).map((m) => m.targetId)
    );
    const duplicateIds = [...selectedTargetIds].filter((id) => existingTargetIds.has(id));
    const newMappings = [...selectedTargetIds]
      .filter((targetId) => !existingTargetIds.has(targetId))
      .map((targetId) => ({ stage: selectedStage, sourceId: selectedSourceId, targetId }));

    const sourceLabel = mappingItemLabel(sourceItems.find((s) => s.id === selectedSourceId));
    const targetLabels = (ids) => ids
      .map((id) => mappingItemLabel(targetItems.find((t) => t.id === id)))
      .join(', ');

    if (newMappings.length === 0) {
      showToast?.(
        `${sourceLabel} → ${targetLabels(duplicateIds)} ${duplicateIds.length === 1 ? 'is' : 'are'} already mapped.`,
        'error'
      );
      return;
    }
    try {
      const rows = await addStagedMappings(teamCode, newMappings);
      setMappings((prev) => {
        const known = new Set(prev.map((m) => m.id));
        return [...prev, ...rows.filter((r) => !known.has(r.id)).map(toWorkspaceMapping)];
      });
      setSelectedTargetIds(new Set());
      notifyMappingsChanged(teamCode);
      const skipped = duplicateIds.length > 0
        ? ` Skipped ${targetLabels(duplicateIds)} (already mapped).`
        : '';
      showToast?.(
        `Mapped ${sourceLabel} → ${targetLabels(newMappings.map((m) => m.targetId))}.${skipped}`,
        'success'
      );
    } catch (err) {
      showToast?.(err.message || 'Failed to establish mapping.', 'error');
    }
  }

  async function removeMapping(mappingId) {
    const removed = mappings.find((m) => m.id === mappingId);
    setMappings((prev) => prev.filter((m) => m.id !== mappingId));
    try {
      await removeStagedMapping(teamCode, mappingId);
      notifyMappingsChanged(teamCode);
    } catch (err) {
      if (removed) setMappings((prev) => [...prev, removed]);
      showToast?.(err.message || 'Failed to remove mapping.', 'error');
    }
  }

  function deselectComponent(componentId) {
    if (selectedSourceId === componentId) setSelectedSourceId(null);
    if (selectedTargetIds.has(componentId)) {
      setSelectedTargetIds((prev) => {
        const next = new Set(prev);
        next.delete(componentId);
        return next;
      });
    }
  }

  // A type change can move the component to another library and drop its mappings.
  function handleComponentUpdated(updated) {
    const stillInLibrary = components[updated.docType]?.some((c) => c.id === updated.id);
    if (!stillInLibrary) deselectComponent(updated.id);
    loadComponents();
    loadMappings();
    notifyMappingsChanged(teamCode);
  }

  async function removeComponent(docType, componentId) {
    try {
      await deleteTraceComponent(componentId);
      setComponents((prev) => ({
        ...prev,
        [docType]: prev[docType].filter((c) => c.id !== componentId),
      }));
      // The server drops the component's links from the shared chain along with it.
      setMappings((prev) => prev.filter((m) => !referencesComponent(m, componentId)));
      notifyMappingsChanged(teamCode);
      deselectComponent(componentId);
      showToast?.('Component deleted.', 'success');
    } catch (err) {
      showToast?.(err.message || 'Failed to delete component.', 'error');
    }
  }

  /**
   * Reads the goals for a proposal and returns the draft goal tree for review, or null on failure.
   * Nothing is saved until saveReviewedGoals() is called with the reviewed tree.
   */
  async function extractSmartGoals(fileId, fileName, historyId) {
    // The server takes the goals from the proposal evaluation report's SMART Goals section (as the
    // teacher last edited it) and uses AI on the document only when the report has no such section.
    // Both paths go through the server so the run is timed as M1.
    setExtractingGoals(true);
    setLastError(null);
    try {
      const sessionId = crypto.randomUUID ? crypto.randomUUID() : Math.random().toString(36).slice(2);
      const result = await extractSmartGoalsFromProposal(
        fileId, fileName, 'auto', sessionId, teamCode || undefined, historyId);
      if (!result.goals?.length) {
        showToast?.(result.source === 'report'
          ? 'The SMART Goals section of this evaluation report is empty.'
          : 'No SMART goals found in this proposal.', 'info');
      }
      return result.goals || [];
    } catch (err) {
      setLastError(err.message || 'Failed to extract SMART goals.');
      showToast?.(err.message || 'Failed to extract SMART goals.', 'error');
      return null;
    } finally {
      setExtractingGoals(false);
    }
  }

  async function saveReviewedGoals(goals) {
    try {
      const { created } = await saveReviewedSmartGoals(teamCode, goals);
      await loadSmartGoals();
      notifyMappingsChanged(teamCode);
      showToast?.(
        created > 0
          ? `Saved ${created} SMART goal${created === 1 ? '' : 's'}.`
          : 'These SMART goals are already saved.',
        created > 0 ? 'success' : 'info'
      );
      return true;
    } catch (err) {
      showToast?.(err.message || 'Failed to save SMART goals.', 'error');
      return false;
    }
  }

  // Teacher edits to SMART goals are saved immediately and shared with the team.
  async function addGoal(description, parentGoalId = null) {
    if (!teamCode) {
      showToast?.('Select a team before adding SMART goals.', 'error');
      return false;
    }
    try {
      await createSmartGoal(description.trim(), {
        goalKind: parentGoalId ? 'SPECIFIC' : 'GENERAL',
        parentGoalId,
        teamCode,
      });
      await loadSmartGoals();
      notifyMappingsChanged(teamCode);
      showToast?.(parentGoalId ? 'Specific objective added.' : 'SMART goal added.', 'success');
      return true;
    } catch (err) {
      showToast?.(err.message || 'Failed to add SMART goal.', 'error');
      return false;
    }
  }

  async function updateGoal(goalId, description) {
    try {
      const updated = await updateSmartGoal(goalId, description.trim());
      setSmartGoals((prev) => prev.map((g) => (g.id === goalId ? { ...g, description: updated.description } : g)));
      notifyMappingsChanged(teamCode);
      showToast?.('SMART goal updated.', 'success');
      return true;
    } catch (err) {
      showToast?.(err.message || 'Failed to update SMART goal.', 'error');
      return false;
    }
  }

  async function deleteGoal(goalId) {
    try {
      await deleteSmartGoal(goalId);
      // The server also deletes a general goal's specific objectives and every mapping that
      // references the deleted goals, so reload both rather than guessing locally.
      if (selectedSourceId === goalId) setSelectedSourceId(null);
      await Promise.all([loadSmartGoals(), loadMappings()]);
      notifyMappingsChanged(teamCode);
      showToast?.('SMART goal deleted.', 'success');
      return true;
    } catch (err) {
      showToast?.(err.message || 'Failed to delete SMART goal.', 'error');
      return false;
    }
  }

  async function extractComponents(historyIds) {
    if (!historyIds || historyIds.length === 0) return false;
    setExtractingComponents(true);
    setExtractionProgress({ message: 'Starting extraction…', percent: 0 });
    setLastError(null);
    try {
      let totalFound = 0;
      let failed = 0;
      for (const [index, historyId] of historyIds.entries()) {
        const prefix = historyIds.length > 1 ? `Document ${index + 1} of ${historyIds.length} · ` : '';
        const sessionId = crypto.randomUUID ? crypto.randomUUID() : Math.random().toString(36).slice(2);
        const es = await openProgressStream(sessionId, ({ message, percent }) => {
          setExtractionProgress({
            message: `${prefix}${message}`,
            percent: Math.round(((index + percent / 100) / historyIds.length) * 100),
          });
        });
        try {
          const result = await extractTraceComponents(historyId, sessionId);
          totalFound += result.count || 0;
        } catch {
          failed += 1;
        } finally {
          es.close();
        }
      }
      setExtractionProgress({ message: 'Updating the component library…', percent: 100 });
      await loadComponents();

      if (failed === 0) {
        showToast?.(`Extracted ${totalFound} component(s) across ${historyIds.length} document(s).`, 'success');
      } else {
        showToast?.(
          `${historyIds.length - failed} of ${historyIds.length} document(s) extracted (${totalFound} component(s) found). ${failed} failed.`,
          'error'
        );
      }
      return failed < historyIds.length;
    } catch (err) {
      setLastError(err.message || 'Failed to extract components.');
      showToast?.(err.message || 'Failed to extract components.', 'error');
      return false;
    } finally {
      setExtractingComponents(false);
      setExtractionProgress(null);
    }
  }

  async function addComponent(docType, data) {
    try {
      const created = await createTraceComponent(
        docType,
        data.name.trim(),
        (data.description || '').trim() || data.name.trim(),
        data.type,
        (data.codeName || '').trim() || undefined,
        data.imageData || undefined,
        teamCode
      );
      await loadComponents();
      showToast?.(`${created.name} added to the ${docType} library.`, 'success');
      return created;
    } catch (err) {
      showToast?.(err.message || 'Failed to add component.', 'error');
      return null;
    }
  }

  async function saveMapping() {
    if (!teamCode) {
      const message = 'Select a team before saving the mapping.';
      showToast?.(message, 'error');
      return { ok: false, message };
    }

    setSaveState('saving');
    setLastError(null);
    try {
      // The server derives every goal link from the shared chain (all stages) and removes
      // links an earlier save produced that the chain no longer implies.
      await syncStagedMappings(teamCode, selectedStage);
      notifyMappingsChanged(teamCode);

      setSaveState('verifying');

      const mappedSourceIds = new Set(mappingsForStage.map((m) => m.sourceId));
      const unmapped = sourceItems.filter((s) => !mappedSourceIds.has(s.id));
      const verified = {
        status: unmapped.length === 0 ? 'verified' : 'attention',
        message: unmapped.length === 0
          ? `All ${stage.label} ${goalSource ? 'SMART Goals' : 'source components'} are traced.`
          : `${unmapped.length} ${goalSource ? 'SMART Goal(s)' : 'source component(s)'} in ${stage.label} are not yet mapped.`,
        verifiedAt: new Date().toISOString(),
      };
      setVerification(verified);

      showToast?.(
        unmapped.length === 0
          ? 'Mapping saved. Traceability verified — full coverage.'
          : 'Mapping saved. Traceability verified — some gaps remain.',
        unmapped.length === 0 ? 'success' : 'info'
      );
      return { ok: true, verification: verified };
    } catch (err) {
      const message = err.message || 'Failed to save mapping.';
      setLastError(message);
      setVerification({ status: 'error', message, verifiedAt: null });
      showToast?.(message, 'error');
      return { ok: false, message };
    } finally {
      setSaveState('idle');
    }
  }

  return {
    stages: STAGES,
    stage,
    precedingStage,
    stageLocks,
    stageLock: stageLocks[stage.key] || { locked: false, reasons: [] },
    // True once the team has an evaluated submission of this document type (false while loading).
    isEvaluated: (docType) => Boolean(evaluatedDocTypes?.has(docType)),
    selectedStage,
    setSelectedStage,

    smartGoalsExtracted: smartGoals.length > 0,
    smartGoals,
    loadingGoals,
    extractingGoals,
    extractSmartGoals,
    saveReviewedGoals,
    addGoal,
    updateGoal,
    deleteGoal,

    components,
    loadingComponents,
    extractingComponents,
    extractionProgress,
    extractComponents,
    addComponent,
    removeComponent,
    handleComponentUpdated,

    sourceItems,
    targetItems,
    goalSource,
    selectedSourceId,
    selectedTargetIds,
    selectSource,
    selectTarget,
    clearTargetSelection,

    mappings,
    mappingsForStage,
    establishMapping,
    removeMapping,

    coverage,
    stageStatus,
    saveState,
    verification,
    lastError,
    saveMapping,
  };
}

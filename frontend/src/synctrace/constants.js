/** Shared SyncTrace taxonomy matching adviser requirements. */

export const DOC_TYPES = ['SRS', 'SDD', 'SPMP', 'STD', 'IMPLEMENTATION'];

export const GOAL_KINDS = [
  { value: 'GENERAL', label: 'General (→ modules)' },
  { value: 'SPECIFIC', label: 'Specific (→ functions/transactions)' },
];

/** The five fixed staged-mapping stages. Only one is worked on at a time. */
export const STAGES = [
  { key: 'PROPOSAL_SRS', label: 'Proposal → SRS', sourceType: 'PROPOSAL', targetType: 'SRS' },
  { key: 'SRS_SDD', label: 'SRS → SDD', sourceType: 'SRS', targetType: 'SDD' },
  { key: 'SRS_STD', label: 'SRS → STD', sourceType: 'SRS', targetType: 'STD' },
  { key: 'SRS_SPMP', label: 'SRS → SPMP', sourceType: 'SRS', targetType: 'SPMP' },
  { key: 'SDD_IMPLEMENTATION', label: 'SDD → Implementation', sourceType: 'SDD', targetType: 'IMPLEMENTATION' },
];

export function mappingStageLabel(stageKey) {
  return STAGES.find((stage) => stage.key === stageKey)?.label || stageKey;
}

export const DOC_TYPE_LABELS = {
  PROPOSAL: 'Proposal',
  SRS: 'SRS',
  SDD: 'SDD',
  SPMP: 'SPMP',
  STD: 'STD',
  IMPLEMENTATION: 'Implementation',
};

/** Component-library document types (Proposal is handled via SMART Goals, not a component library). */
export const COMPONENT_DOC_TYPES = ['SRS', 'SDD', 'SPMP', 'STD', 'IMPLEMENTATION'];

export const ARTIFACT_KINDS_BY_DOC_TYPE = {
  SRS: [
    { value: 'USE_CASE', label: 'Use Case Diagram' },
    { value: 'ACTIVITY', label: 'Activity Diagram' },
    { value: 'WIREFRAME', label: 'Wireframe' },
  ],
  SDD: [
    { value: 'SEQUENCE', label: 'Sequence Diagram' },
    { value: 'CLASS', label: 'Class Diagram' },
    { value: 'UI', label: 'UI Design' },
    { value: 'DATA_MODEL', label: 'Data Design / ERD' },
  ],
  SPMP: [
    { value: 'TASK', label: 'Task' },
    { value: 'DELIVERABLE', label: 'Deliverable' },
    { value: 'MILESTONE', label: 'Milestone' },
    { value: 'OTHER_SPMP', label: 'Other SPMP Artifact' },
  ],
  STD: [
    { value: 'TEST_DESIGN', label: 'Test Design' },
    { value: 'TEST_CASE', label: 'Test Case' },
    { value: 'TEST_LOG', label: 'Test Log' },
    { value: 'OTHER_STD', label: 'Other STD Artifact' },
  ],
  IMPLEMENTATION: [
    { value: 'IMPL_OO', label: 'Object-Oriented Code (Class)' },
    { value: 'IMPL_NON_OO', label: 'Non-OO Code (Function / Module)' },
    { value: 'OTHER_IMPLEMENTATION', label: 'Other Implementation Artifact' },
  ],
};

/** Label for an artifact kind using the adviser wording above. */
export function artifactKindLabel(kind) {
  if (!kind || kind === 'UNSPECIFIED') return null;
  for (const options of Object.values(ARTIFACT_KINDS_BY_DOC_TYPE)) {
    const match = options.find((o) => o.value === kind);
    if (match) return match.label;
  }
  return formatArtifactKind(kind);
}

export function formatArtifactKind(kind) {
  if (!kind || kind === 'UNSPECIFIED') return null;
  return String(kind).replaceAll('_', ' ');
}

/** Short label for matrices/chips — prefers document code (UC-01). */
/**
 * The descriptive part of a component's name, without the code shown as its label
 * ("Use Case Diagram" for "UC-1.1 — Use Case Diagram"). Empty when the name adds nothing.
 */
export function componentDescription(component) {
  const name = (component?.name || '').trim();
  if (!name) return '';
  const label = componentLabel(component);
  if (name.toLowerCase() === label.toLowerCase()) return '';
  if (!name.toLowerCase().startsWith(label.toLowerCase())) return name;
  const rest = name.slice(label.length);
  // Only strip a whole leading code: "UC-1" must not be cut out of "UC-10 — Checkout".
  if (!/^[\s—–:-]/.test(rest)) return name;
  return rest.replace(/^[\s—–:-]+/, '').trim();
}

export function componentLabel(component) {
  if (!component) return '';
  const code = (component.codeName || '').trim();
  if (code) return code;
  const name = (component.name || '').trim();
  if (!name) return 'Component';
  const match = name.match(
    /\b((?:UC|TC|FR|NFR|CL|CD|SQ|AD|DFD|CTX|MS|TK|DL|TD|TL|WF|UI|ER)[-\s_]?\d{1,3}(?:\.\d{1,3})*)\b/i,
  );
  if (match) {
    return match[1].toUpperCase().replace(/[\s_]+/g, '-').replace(/([A-Z]+)(\d)/, '$1-$2');
  }
  return name.length > 28 ? `${name.slice(0, 27)}…` : name;
}

export function preferredArtifactHint(goalKind) {
  if (goalKind === 'GENERAL') {
    return 'Prefer module-level artifacts (context/data modules, classes, milestones, deliverables).';
  }
  return 'Prefer function/transaction artifacts (use cases, activities, sequences, UI, test cases).';
}

/** Order goals as GENERAL parents, then SPECIFIC children, then orphan specifics. */
export function orderGoalsHierarchically(goals) {
  if (!Array.isArray(goals) || goals.length === 0) return [];
  const byId = new Map(goals.map((g) => [g.id, g]));
  const childrenByParent = new Map();
  const roots = [];
  const orphans = [];

  goals.forEach((g) => {
    if (g.goalKind === 'GENERAL') {
      roots.push(g);
      return;
    }
    if (g.parentGoalId && byId.has(g.parentGoalId)) {
      if (!childrenByParent.has(g.parentGoalId)) childrenByParent.set(g.parentGoalId, []);
      childrenByParent.get(g.parentGoalId).push(g);
      return;
    }
    orphans.push(g);
  });

  const ordered = [];
  roots.forEach((parent) => {
    ordered.push(parent);
    (childrenByParent.get(parent.id) || []).forEach((child) => ordered.push(child));
  });
  orphans.forEach((g) => ordered.push(g));

  const seen = new Set(ordered.map((g) => g.id));
  goals.forEach((g) => {
    if (!seen.has(g.id)) ordered.push(g);
  });
  return ordered;
}

/**
 * Group a flat goals list into SMART Goal clusters: a GENERAL objective together
 * with its SPECIFIC children counts as ONE SMART Goal. An orphan SPECIFIC goal
 * (no GENERAL parent) is its own single-member cluster.
 * Each cluster: { id, primary, children }, where `id` (== primary.id) is the
 * canonical goal id used for selection and component mapping.
 */
export function groupGoalsIntoClusters(goals) {
  if (!Array.isArray(goals) || goals.length === 0) return [];
  const clusterById = new Map();
  const order = [];

  goals.forEach((g) => {
    if (g.goalKind === 'GENERAL') {
      clusterById.set(g.id, { id: g.id, primary: g, children: [] });
    }
  });

  goals.forEach((g) => {
    if (g.goalKind === 'GENERAL') {
      if (!order.includes(g.id)) order.push(g.id);
      return;
    }
    const parentCluster = g.parentGoalId ? clusterById.get(g.parentGoalId) : null;
    if (parentCluster) {
      parentCluster.children.push(g);
      if (!order.includes(parentCluster.id)) order.push(parentCluster.id);
    } else {
      clusterById.set(g.id, { id: g.id, primary: g, children: [] });
      order.push(g.id);
    }
  });

  return order.map((id) => clusterById.get(id));
}

/** Combined categoryStatus for a cluster: a doc type is covered if ANY objective
 *  in the cluster (general or any of its specifics) has it mapped. */
export function clusterCategoryStatus(cluster, docTypes) {
  const members = [cluster.primary, ...cluster.children];
  const status = {};
  docTypes.forEach((dt) => {
    status[dt] = members.some((g) => g.categoryStatus?.[dt]);
  });
  return status;
}

/** Document types currently mapped to at least one goal in the team's matrix. */
export function resolveActiveDocTypes(rows) {
  const active = new Set();
  rows.forEach((row) => {
    DOC_TYPES.forEach((docType) => {
      if ((row.cells?.[docType] || []).length > 0) active.add(docType);
    });
  });

  return DOC_TYPES.filter((docType) => active.has(docType));
}

/**
 * Component kinds a SMART goal needs in a stage before that stage counts as covered for it.
 * Stages not listed need any mapped component. Keep in step with
 * TraceabilityClusterService.requiredKinds on the server.
 */
export const REQUIRED_KINDS_BY_DOC_TYPE = {
  SRS: ['USE_CASE', 'ACTIVITY', 'WIREFRAME'],
  SDD: ['UI', 'CLASS', 'SEQUENCE', 'DATA_MODEL'],
};

/**
 * True when a goal's components in this stage include every required kind (or, where no kind
 * is required, at least one component). A goal is fully covered only when this holds for
 * every stage started, i.e. it has all the components needed to support it.
 */
export function isStageComplete(components, docType) {
  if (!components?.length) return false;
  const present = new Set(components.map((c) => c?.artifactKind).filter(Boolean));
  return (REQUIRED_KINDS_BY_DOC_TYPE[docType] || []).every((kind) => present.has(kind));
}

/**
 * Gap categories meaning a goal's components in a stage don't realize it. Keep in step with
 * TraceabilityClusterService.GapCategory.AI on the server.
 */
const REALIZATION_GAP_CATEGORIES = new Set([
  'MISSING_REQUIREMENT', 'CONTRADICTION', 'DOWNSTREAM_OMISSION', 'IMPLEMENTATION_GAP',
  'UNRELATED_COMPONENT', 'BROKEN_CONTINUITY',
]);

/**
 * Stages where the analysis found that a goal's components don't realize it: the target stage
 * of each open (not dismissed) AI gap of the goal; every stage when its AI review didn't finish.
 * Same rule as TraceabilityClusterService.unrealizedStages.
 */
export function unrealizedStages(memberGoalIds, openFindings) {
  const members = new Set(memberGoalIds);
  const stages = new Set();
  (openFindings || []).forEach((finding) => {
    if (!members.has(finding.goalId)) return;
    if (finding.category === 'REVIEW_INCOMPLETE') DOC_TYPES.forEach((dt) => stages.add(dt));
    else if (REALIZATION_GAP_CATEGORIES.has(finding.category) && finding.docTypeTo) stages.add(finding.docTypeTo);
  });
  return stages;
}

/**
 * A goal's cell in a stage is covered when it has every required component there and those
 * components realize the goal (no open analysis gap in that stage).
 */
export function isStageCovered(row, docType) {
  return isStageComplete(row.cells?.[docType], docType) && !row.unrealizedStages?.has(docType);
}

/**
 * A goal's transactions, the unit SMART goal coverage counts: its Specific objectives, or the
 * General goal itself when it has none. Same as TraceabilityClusterService.objectiveIds.
 */
export function objectiveIdsOf(cluster) {
  return cluster.children?.length ? cluster.children.map((child) => child.id) : [cluster.primary.id];
}

/**
 * How many of a goal's objectives are covered in a stage. None when the goal lacks a required
 * component there or its AI review didn't finish. Otherwise an objective is covered unless an
 * open (not dismissed) AI gap in that stage names it ("objective:<id>" in its components); an
 * objective with no use case at all in the SRS is uncovered in every stage. Gaps naming no
 * objective fail the goal's status but don't count against coverage.
 * Same rule as TraceabilityClusterService.objectivesCovered.
 *
 * @param row needs cells, objectiveIds and openFindings (the goal's findings, dismissed left out)
 */
export function objectivesCovered(row, docType) {
  if (!isStageComplete(row.cells?.[docType], docType)) return 0;
  const findings = row.openFindings || [];
  if (findings.some((f) => f.category === 'REVIEW_INCOMPLETE')) return 0;
  const uncovered = new Set();
  findings.forEach((finding) => {
    if (!REALIZATION_GAP_CATEGORIES.has(finding.category) || !finding.components) return;
    finding.components.split(',').forEach((raw) => {
      const ref = raw.trim();
      if (!ref.startsWith('objective:')) return;
      const parts = ref.slice('objective:'.length).split(':');
      const wholeObjectiveMissing = parts.length === 1 && finding.docTypeTo === 'SRS'
        && finding.category === 'MISSING_REQUIREMENT';
      if (finding.docTypeTo === docType || wholeObjectiveMissing) uncovered.add(String(parts[0]));
    });
  });
  return (row.objectiveIds || []).filter((id) => !uncovered.has(String(id))).length;
}

/** Covered and total objective-stage pairs of the rows, over the active stages. */
export function objectiveCoverage(rows, activeDocTypes) {
  let covered = 0;
  let total = 0;
  rows.forEach((row) => {
    activeDocTypes.forEach((docType) => {
      covered += objectivesCovered(row, docType);
      total += (row.objectiveIds || []).length;
    });
  });
  return { covered, total };
}

export function calculateTraceabilityMetrics(rows, activeDocTypes) {
  let missingCells = 0;
  let totalPairs = 0;
  let unmappedGoals = 0;
  let partialGoals = 0;
  let fullyCoveredGoals = 0;

  rows.forEach((row) => {
    const objectives = (row.objectiveIds || []).length;
    let covered = 0;
    activeDocTypes.forEach((docType) => { covered += objectivesCovered(row, docType); });
    const rowTotal = objectives * activeDocTypes.length;
    totalPairs += rowTotal;
    missingCells += rowTotal - covered;

    // Unmapped: nothing mapped at all. A goal with components but missing a required kind is partial.
    const mappedAny = activeDocTypes.some((docType) => (row.cells[docType] || []).length > 0);
    if (!mappedAny) unmappedGoals++;
    else if (covered < rowTotal) partialGoals++;
    else fullyCoveredGoals++;
  });

  // Like T2: covered objective-stage pairs ÷ (objectives × active stages), so each transaction counts.
  const alignmentPercent = totalPairs > 0
    ? Math.round(((totalPairs - missingCells) / totalPairs) * 100)
    : 0;

  return {
    alignmentPercent,
    unmappedGoals,
    partialGoals,
    missingCells,
    fullyCoveredGoals,
  };
}

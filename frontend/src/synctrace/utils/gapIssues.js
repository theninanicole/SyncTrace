import { DOC_TYPES } from '../constants';

export const DOC_TYPE_SEVERITY = {
  SRS: { level: 'HIGH', label: 'Requirements (SRS)', confidence: 92 },
  SDD: { level: 'HIGH', label: 'Design (SDD)', confidence: 88 },
  SPMP: { level: 'MEDIUM', label: 'Project Management (SPMP)', confidence: 76 },
  STD: { level: 'MEDIUM', label: 'Testing (STD)', confidence: 74 },
  IMPLEMENTATION: { level: 'LOW', label: 'Implementation', confidence: 68 },
};

export const LEVEL_WEIGHT = { HIGH: 0, MEDIUM: 1, LOW: 2 };

const AI_SEVERITY_CONFIDENCE = { CRITICAL: 97, HIGH: 90, MEDIUM: 75, LOW: 60 };

/** Issue title per gap category (ContinuityFinding.category); older findings have none. */
function issueTitle(category, fromLabel, toLabel) {
  switch (category) {
    case 'UNMAPPED_GOAL': return 'Unmapped SMART Goal';
    case 'MISSING_STAGE': return `Missing stage: ${toLabel}`;
    case 'MISSING_COMPONENT': return 'Missing SRS artifact';
    case 'MISSING_REQUIREMENT': return 'Missing requirement';
    case 'CONTRADICTION': return fromLabel === toLabel
      ? `Contradiction within ${fromLabel}`
      : `Contradiction: ${fromLabel} ↔ ${toLabel}`;
    case 'DOWNSTREAM_OMISSION': return `Downstream omission: ${fromLabel} → ${toLabel}`;
    case 'IMPLEMENTATION_GAP': return 'Implementation gap';
    case 'BROKEN_CONTINUITY': return `Broken continuity: ${fromLabel} → ${toLabel}`;
    case 'UNRELATED_COMPONENT':return `Mapped component doesn't align with the goal: ${toLabel}`;
    case 'REVIEW_INCOMPLETE': return 'AI review incomplete';
    default: return `Continuity gap: ${fromLabel} → ${toLabel}`;
  }
}

function docTypeLabel(docType) {
  return DOC_TYPE_SEVERITY[docType]?.label || (docType === 'PROPOSAL' ? 'Proposal' : docType);
}

function readableIssueText(value) {
  const text = String(value || '').trim().replace(/\s+/g, ' ');
  return text ? `${text.charAt(0).toUpperCase()}${text.slice(1)}` : text;
}

/** Short inline diagnosis for a matrix row (shown under the goal). */
export function buildRowDiagnosis(row) {
  const activeDocTypes = row.activeDocTypes || DOC_TYPES;
  const missing = activeDocTypes.filter((docType) => (row.cells[docType] || []).length === 0);
  const mapped = activeDocTypes.flatMap((dt) => row.cells[dt] || []);

  if (mapped.length === 0) {
    const labels = activeDocTypes.map((docType) => (docType === 'IMPLEMENTATION' ? 'CODE' : docType));
    return `No artifacts mapped yet. Add ${labels.join(', ')} link${labels.length === 1 ? '' : 's'} for this goal.`;
  }

  if (missing.length > 0) {
    const labels = missing.map((dt) => (dt === 'IMPLEMENTATION' ? 'CODE' : dt));
    const primary = labels[0];
    const tip = primary === 'STD'
      ? 'Recommend adding a test case (e.g. TC-xx).'
      : primary === 'CODE'
        ? 'Recommend linking an implementation file from GitHub ingest.'
        : `Recommend mapping a ${primary} component.`;
    return `${labels.join(', ')} coverage is missing. ${tip}`;
  }

  return null;
}

/**
 * Converts backend ContinuityFinding + DiagnosticRecommendation records (from
 * /synctrace/continuity/detect-gaps and /synctrace/continuity/recommendations) into
 * the issue shape the Issues panel expects.
 */
export function buildAiIssues(findings, recommendations, goalCodeById = new Map()) {
  const recsByFindingId = new Map();
  recommendations.forEach((rec) => {
    if (!recsByFindingId.has(rec.findingId)) recsByFindingId.set(rec.findingId, []);
    recsByFindingId.get(rec.findingId).push(rec);
  });

  return findings.map((finding) => {
    const rawLevel = ['HIGH', 'MEDIUM', 'LOW'].includes(finding.severity) ? finding.severity : 'HIGH';
    const goalCode = goalCodeById.get(finding.goalId) || null;
    const fromLabel = docTypeLabel(finding.docTypeFrom);
    const toLabel = docTypeLabel(finding.docTypeTo);
    const matchedRecs = recsByFindingId.get(finding.id) || [];
    // The fix is stored one step per line.
    const fixSteps = matchedRecs
      .flatMap((r) => String(r.recommendation || '').split('\n'))
      .map(readableIssueText)
      .filter(Boolean);
    const fix = fixSteps.join(' ') || undefined;
    const rootCause = readableIssueText(matchedRecs.map((r) => r.rootCause).filter(Boolean).join(' ')) || undefined;

    return {
      id: `ai-${finding.id}`,
      findingId: finding.id,
      // REQ-309 review state: { status, decision } (one shared decision per gap).
      review: finding.review || null,
      level: rawLevel,
      confidence: AI_SEVERITY_CONFIDENCE[finding.severity] ?? AI_SEVERITY_CONFIDENCE[rawLevel],
      // The goal code is shown once, as a chip beside the severity pill, not in the title or tags.
      goalCode,
      title: issueTitle(finding.category, fromLabel, toLabel),
      category: finding.category || null,
      components: finding.components ? finding.components.split(',') : [],
      summary: readableIssueText(finding.description || 'The AI continuity check found a broken link between these artifacts.'),
      rootCause,
      fix,
      fixSteps,
      tags: [finding.teamCode].filter(Boolean),
      reported: finding.detectedAt ? new Date(finding.detectedAt).toLocaleDateString() : undefined,
    };
  });
}

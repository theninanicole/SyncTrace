import { useMemo, useState } from 'react';
import { CircleCheck, CircleDashed, CircleX, Link2, Search } from 'lucide-react';
import { componentLabel } from '../../constants';
import './TraceabilityMatrix.css';

const DOC_COLUMNS = [
  { key: 'SRS', label: 'SRS' },
  { key: 'SDD', label: 'SDD' },
  { key: 'SPMP', label: 'SPMP' },
  { key: 'STD', label: 'STD' },
  { key: 'IMPLEMENTATION', label: 'Implementation' },
];

function TraceabilityMatrix({
  rows,
  onComponentClick,
  onAddClick,
  emptyMessage = 'No SMART goals to display.',
  readOnly = false,
  analysisStatus = null,
}) {
  const [search, setSearch] = useState('');

  const activeDocTypes = rows[0]?.activeDocTypes;
  const visibleDocColumns = useMemo(
    () => DOC_COLUMNS.filter((col) => (
      activeDocTypes
        ? activeDocTypes.includes(col.key)
        : rows.some((row) => (row.cells[col.key] || []).length > 0)
    )),
    [activeDocTypes, rows],
  );

  const filteredRows = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return rows;
    return rows.filter((row) => {
      const haystack = [
        row.code,
        row.description,
        ...(row.specificDescriptions || []),
        ...visibleDocColumns.flatMap((col) => (row.cells[col.key] || []).map((c) => componentLabel(c))),
      ].join(' ').toLowerCase();
      return haystack.includes(q);
    });
  }, [rows, search, visibleDocColumns]);

  if (rows.length === 0) {
    return (
      <div className="empty-state">
        <p>{emptyMessage}</p>
      </div>
    );
  }

  if (visibleDocColumns.length === 0) {
    return (
      <div className="empty-state">
        <p>No mapped documents to display.</p>
      </div>
    );
  }

  return (
    <div className="trm-wrap">
      <label className="trm-search">
        <Search size={15} aria-hidden="true" />
        <input
          type="search"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          placeholder="Search goals"
          aria-label="Search goals"
        />
      </label>

      <div className="trm-table-wrap">
        <div
          className="trm-table"
          style={{
            gridTemplateColumns: visibleDocColumns.length > 0
              ? `260px repeat(${visibleDocColumns.length}, minmax(160px, 1fr)) 140px`
              : '260px 140px',
          }}
        >
          <div className="trm-th trm-th--goal">
            <span>SMART Goal</span>
          </div>
          {visibleDocColumns.map((col) => (
            <div className="trm-th" key={col.key}>
              <span>{col.label}</span>
            </div>
          ))}
          <div className="trm-th trm-th--last">
            <span>Status</span>
          </div>

          {filteredRows.length === 0 && (
            <div className="trm-empty-filter">No goals match “{search.trim()}”.</div>
          )}

          {filteredRows.map((row) => {
            const hasAnalysisRun = Boolean(analysisStatus?.lastAnalyzedAt);
            const requiredDocTypes = row.activeDocTypes || visibleDocColumns.map((column) => column.key);
            const missingDocTypes = requiredDocTypes.filter((docType) => (row.cells[docType] || []).length === 0);
            const issues = row.validationIssues || [];
            // Passed needs a completed analysis, every active document type mapped,
            // and no continuity findings for this goal. Mapping alone is not enough.
            const complete = hasAnalysisRun
              && requiredDocTypes.length > 0
              && missingDocTypes.length === 0
              && issues.length === 0;
            const failReasons = [
              ...(missingDocTypes.length
                ? [`Missing ${missingDocTypes.map((docType) => (docType === 'IMPLEMENTATION' ? 'CODE' : docType)).join(', ')}`]
                : []),
              ...issues,
            ];
            const goalDetails = [
              row.description,
              ...(row.specificDescriptions?.length
                ? ['', 'Specific objectives:', ...row.specificDescriptions.map((description) => `- ${description}`)]
                : []),
            ].join('\n');
            return (
              <div className="trm-row" key={row.goalId}>
                <div
                  className="trm-cell trm-cell--goal"
                  title={goalDetails}
                  aria-label={goalDetails}
                >
                  <div className="trm-goal-primary">
                    <span className="trm-goal-kind trm-goal-kind--general">{row.code}</span>
                    <span className="trm-goal-desc">{row.description}</span>
                  </div>
                </div>

                {visibleDocColumns.map((col) => {
                  const components = row.cells[col.key] || [];
                  return (
                    <div className="trm-cell" key={col.key}>
                      {components.length === 0 ? (
                        <span
                          className={`trm-chip trm-chip--missing${readOnly ? ' trm-chip--readonly' : ''}`}
                          onClick={readOnly ? undefined : () => onAddClick?.(row, col.key)}
                        >
                          Missing
                        </span>
                      ) : (
                        <div className="trm-chip-stack">
                          {components.map((c, i) => {
                            const label = componentLabel(c);
                            return (
                              <span className="trm-chip-item" key={c.id}>
                                <button
                                  type="button"
                                  className={`trm-chip ${col.key === 'IMPLEMENTATION' ? 'trm-chip--impl' : 'trm-chip--doc'}`}
                                  onClick={() => onComponentClick?.(c)}
                                  title={`${c.name || label}${c.sourceRemoved ? ' (Source removed)' : ''}`}
                                >
                                  {col.key === 'IMPLEMENTATION' && <Link2 size={12} />}
                                  <span className="trm-chip__label">{label}</span>
                                  {c.sourceRemoved && <span className="trm-chip__source-removed">Source removed</span>}
                                </button>
                                {i < components.length - 1 && <span className="trm-chip-sep" aria-hidden="true">,</span>}
                              </span>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  );
                })}

                <div className="trm-cell trm-cell--last trm-cell--status">
                  {!hasAnalysisRun ? (
                    <span className="trm-status-badge trm-status-badge--neutral" title="Run AI Analysis to verify continuity.">
                      <CircleDashed size={14} /> Not analyzed
                    </span>
                  ) : complete ? (
                    <span
                      className="trm-status-badge trm-status-badge--pass"
                      title={row.dismissedIssues?.length
                        ? `All active document types are mapped; ${row.dismissedIssues.length} gap${row.dismissedIssues.length === 1 ? ' was' : 's were'} dismissed in review.`
                        : 'All active document types are mapped and analysis found no continuity issues.'}
                    >
                      <CircleCheck size={14} /> Passed
                    </span>
                  ) : (
                    <span
                      className="trm-status-badge trm-status-badge--fail"
                      title={failReasons.join('; ') || 'Required component coverage is incomplete.'}
                    >
                      <CircleX size={14} /> Failed
                    </span>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}

export default TraceabilityMatrix;

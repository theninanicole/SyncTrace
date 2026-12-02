import { useEffect, useMemo, useState } from 'react';
import AppModal from '../../../../components/common/AppModal';
import { getEvaluationHistory } from '../../../../api';
import { extractSubmissionMeta, formatDateTime } from '../../../../utils/dashboardUtils';

function ExtractComponentsDialog({ isOpen, onClose, teamCode, stage, extracting, progress, onExtract }) {
  const [checkedIds, setCheckedIds] = useState(new Set());
  const [historyItems, setHistoryItems] = useState([]);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState(null);

  useEffect(() => {
    if (!isOpen) return;
    // eslint-disable-next-line react-hooks/set-state-in-effect
    setCheckedIds(new Set());
    setLoading(true);
    setLoadError(null);
    getEvaluationHistory(teamCode)
      .then(setHistoryItems)
      .catch((err) => setLoadError(err.message || 'Failed to load evaluated documents.'))
      .finally(() => setLoading(false));
  }, [isOpen, teamCode]);

  // Limit to the documents on either side of the selected stage (e.g. SRS → SDD shows only SRS and SDD).
  const allowedTypes = useMemo(
    () => (stage ? [stage.sourceType, stage.targetType] : null),
    [stage]
  );

  const docs = useMemo(() => {
    return historyItems
      .map((item) => ({ ...item, meta: extractSubmissionMeta(item.fileName) }))
      .filter((item) => item.meta.documentType && item.meta.documentType !== 'PROPOSAL'
        && (!allowedTypes || allowedTypes.includes(item.meta.documentType))
        && (!teamCode || item.meta.teamCode.toUpperCase() === teamCode.toUpperCase()))
      .sort((a, b) => new Date(b.evaluatedAt) - new Date(a.evaluatedAt));
  }, [historyItems, teamCode, allowedTypes]);

  if (!isOpen) return null;

  function toggle(id) {
    setCheckedIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  async function handleExtract() {
    const historyIds = docs.filter((d) => checkedIds.has(d.id)).map((d) => d.id);
    const ok = await onExtract(historyIds);
    if (ok) onClose();
  }

  return (
    <AppModal
      isOpen={isOpen}
      onClose={onClose}
      title="Extract Components"
      subtitle={stage
        ? `Select one or more evaluated ${stage.label} documents to extract components from.`
        : 'Select one or more evaluated documents to extract components from.'}
      footer={
        <div className="modal-actions" style={{ justifyContent: 'space-between', width: '100%' }}>
          <span className="tm-muted">{checkedIds.size} document(s) selected</span>
          <div className="modal-actions">
            <button className="btn" onClick={onClose} disabled={extracting}>Close</button>
            <button className="btn btn--primary" disabled={checkedIds.size === 0 || extracting} onClick={handleExtract}>
              {extracting ? 'Extracting…' : 'Extract Components'}
            </button>
          </div>
        </div>
      }
    >
      {loading ? (
        <p className="tm-muted">Loading evaluated documents…</p>
      ) : loadError ? (
        <div className="empty-state">
          <p>{loadError}</p>
        </div>
      ) : docs.length === 0 ? (
        <div className="empty-state">
          <p>
            {teamCode ? `No evaluated ${stage ? `${stage.label} ` : ''}documents found for ${teamCode}.` : 'No evaluated documents found.'}
          </p>
        </div>
      ) : (
        <div className="tm-team-list">
          {docs.map((doc) => {
            const checked = checkedIds.has(doc.id);
            return (
              <label key={doc.id} className={`tm-team-doc ${checked ? 'tm-team-doc--checked' : ''}`}>
                <input type="checkbox" checked={checked} onChange={() => toggle(doc.id)} disabled={extracting} />
                <span className="tm-badge" data-doctype={doc.meta.documentType}>{doc.meta.documentType}</span>
                <span className="tm-team-doc__meta">
                  {doc.meta.teamCode || 'Unassigned'} · v{doc.version} · {formatDateTime(doc.evaluatedAt)}
                </span>
              </label>
            );
          })}
        </div>
      )}
      {extracting && (
        <div className="stm-extract-progress">
          <span className="stm-extract-progress__label">Progress</span>
          <div
            className="stm-extract-progress__bar"
            role="progressbar"
            aria-valuemin={0}
            aria-valuemax={100}
            aria-valuenow={progress?.percent ?? 0}
          >
            <div className="stm-extract-progress__fill" style={{ width: `${progress?.percent ?? 0}%` }} />
          </div>
          <p className="tm-muted">{progress?.message || 'Extracting components…'} {progress?.percent ?? 0}%</p>
        </div>
      )}
    </AppModal>
  );
}

export default ExtractComponentsDialog;

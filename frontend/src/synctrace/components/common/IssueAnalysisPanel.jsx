import { useMemo, useState } from 'react';
import { Check, Undo2, X } from 'lucide-react';
import './IssueAnalysisPanel.css';

const LEVEL_FILTERS = [
  { key: 'ALL', label: 'All' },
  { key: 'HIGH', label: 'High' },
  { key: 'MEDIUM', label: 'Medium' },
  { key: 'LOW', label: 'Low' },
];

/** The reason given when this gap was dismissed, if any. */
function dismissalReason(review) {
  const decision = review?.decision;
  return decision?.decision === 'DISMISSED' ? decision.reason || null : null;
}

function ReviewButtons({ issue, busy, onConfirm, onDismiss, onUndo }) {
  // One shared decision per gap: anyone on the page can change or undo it.
  const current = issue.review?.decision || null;
  const active = current?.decision;
  return (
    <div className="iap-review-actions">
      <button
        type="button"
        className={`iap-review-btn iap-review-btn--confirm${active === 'CONFIRMED' ? ' iap-review-btn--active' : ''}`}
        disabled={busy || active === 'CONFIRMED'}
        aria-pressed={active === 'CONFIRMED'}
        onClick={(e) => { e.stopPropagation(); onConfirm(issue); }}
      >
        <Check size={13} /> {active === 'CONFIRMED' ? 'Confirmed' : 'Confirm'}
      </button>
      <button
        type="button"
        className={`iap-review-btn iap-review-btn--dismiss${active === 'DISMISSED' ? ' iap-review-btn--active' : ''}`}
        disabled={busy || active === 'DISMISSED'}
        aria-pressed={active === 'DISMISSED'}
        onClick={(e) => { e.stopPropagation(); onDismiss(issue); }}
      >
        <X size={13} /> {active === 'DISMISSED' ? 'Dismissed' : 'Dismiss'}
      </button>
      {current && (
        <button
          type="button"
          className="iap-review-btn iap-review-btn--undo"
          disabled={busy}
          title="Undo this decision"
          onClick={(e) => { e.stopPropagation(); onUndo(issue); }}
        >
          <Undo2 size={13} /> Undo
        </button>
      )}
    </div>
  );
}

function isDismissed(issue) {
  return issue.review?.status === 'DISMISSED';
}

function IssueCard({ issue, active, onClick }) {
  const dismissed = isDismissed(issue);
  return (
    <div className={`iap-issue-card${active ? ' iap-issue-card--active' : ''}${dismissed ? ' iap-issue-card--dismissed' : ''}`}>
      <button type="button" className="iap-issue-card__select" onClick={() => onClick(issue)}>
        <div className="iap-issue-badges">
          <div className={`iap-issue-level iap-issue-level--${issue.level.toLowerCase()}`}>{issue.level}</div>
          {issue.goalCode && <div className="iap-issue-goal" title={`SMART goal ${issue.goalCode}`}>{issue.goalCode}</div>}
        </div>
        <div className="iap-issue-card__body">
          <div className="iap-issue-title">{issue.title}</div>
          {dismissed && <span className="iap-issue-dismissed-tag">Dismissed · not counted</span>}
          <div className="iap-issue-meta">{issue.tags.join(' • ')}</div>
        </div>
      </button>
    </div>
  );
}

/**
 * @param onReviewIssue (issue, 'CONFIRMED' | 'DISMISSED', reason) => Promise; when given (with
 *        onUndoIssueReview), each finding gets Confirm / Dismiss buttons (REQ-309). Teachers and
 *        students share one final decision per gap.
 */
function IssueAnalysisPanel({
  issues,
  selectedIssue,
  onSelectIssue,
  loading = false,
  issuesEmptyMessage = 'No issues detected.',
  detailEmptyMessage = 'Select an issue to review the recommendation.',
  onReviewIssue,
  onUndoIssueReview,
}) {
  const [levelFilter, setLevelFilter] = useState('ALL');
  const [busyId, setBusyId] = useState(null);
  const [dismissingId, setDismissingId] = useState(null);
  const [reason, setReason] = useState('');

  const counts = useMemo(() => {
    const tally = { ALL: issues.length, HIGH: 0, MEDIUM: 0, LOW: 0 };
    issues.forEach((issue) => { tally[issue.level] += 1; });
    return tally;
  }, [issues]);
  const dismissedCount = useMemo(() => issues.filter(isDismissed).length, [issues]);

  const filteredIssues = levelFilter === 'ALL' ? issues : issues.filter((issue) => issue.level === levelFilter);
  const canReview = Boolean(onReviewIssue && onUndoIssueReview);

  async function run(issue, action) {
    setBusyId(issue.id);
    try {
      await action();
    } finally {
      setBusyId(null);
    }
  }

  const reviewProps = (issue) => (canReview && issue.findingId ? {
    busy: busyId === issue.id,
    onConfirm: (target) => run(target, () => onReviewIssue(target, 'CONFIRMED')),
    // Dismissing asks for an optional reason.
    onDismiss: (target) => {
      setReason('');
      setDismissingId(target.id);
    },
    onUndo: (target) => run(target, () => onUndoIssueReview(target)),
  } : null);

  async function submitDismiss(issue) {
    await run(issue, () => onReviewIssue(issue, 'DISMISSED', reason.trim()));
    setDismissingId(null);
    setReason('');
  }

  const selectedReview = selectedIssue ? reviewProps(selectedIssue) : null;
  const selectedReason = selectedIssue ? dismissalReason(selectedIssue.review) : null;

  return (
    <div className="iap-grid">
      <aside className="iap-sidebar">
        <div className="iap-issues-header">
          Issues <span className="iap-issues-count">
            {filteredIssues.length} of {issues.length} shown
            {dismissedCount > 0 && <> · {dismissedCount} dismissed</>}
          </span>
        </div>

        {issues.length > 0 && (
          <div className="iap-filter-row">
            {LEVEL_FILTERS.map((f) => (
              <button
                type="button"
                key={f.key}
                className={`iap-filter-chip ${levelFilter === f.key ? 'iap-filter-chip--active' : ''}`}
                onClick={() => setLevelFilter(f.key)}
              >
                {f.key !== 'ALL' && <span className={`iap-filter-chip__dot iap-filter-chip__dot--${f.key.toLowerCase()}`} aria-hidden="true" />}
                {f.label} <span className="iap-filter-chip__count">{counts[f.key]}</span>
              </button>
            ))}
          </div>
        )}

        <div className="iap-issue-list">
          {loading && <p className="tm-muted">Loading issue list...</p>}
          {!loading && filteredIssues.length === 0 && (
            <div className="empty-state">
              <p>{issues.length === 0 ? issuesEmptyMessage : `No ${levelFilter.toLowerCase()} severity issues.`}</p>
            </div>
          )}
          {!loading && filteredIssues.length > 0 && filteredIssues.map((iss) => (
            <IssueCard
              key={iss.id}
              issue={iss}
              active={selectedIssue?.id === iss.id}
              onClick={onSelectIssue}
            />
          ))}
        </div>
      </aside>

      <section className="iap-detail">
        {selectedIssue ? (
          <>
            <div className="iap-detail__meta">
              Issue analysis • {[selectedIssue.goalCode, ...selectedIssue.tags].filter(Boolean).join(' • ')}
              {selectedIssue.reported && (
                <span className="iap-detail__reported">Reported {selectedIssue.reported}</span>
              )}
            </div>
            <h2 className="iap-detail__title">{selectedIssue.title}</h2>

            <div className="iap-confidence">
              <div className="iap-confidence__label">Severity</div>
              <div className="iap-confidence__bar"><div className="iap-confidence__fill" style={{ width: `${selectedIssue.confidence}%` }} /></div>
              <div className="iap-confidence__value">{selectedIssue.confidence}%</div>
            </div>

            <div className="iap-section">
              <h3>Why it happened</h3>
              <p>{selectedIssue.summary}</p>
            </div>

            {selectedIssue.fix && (
              <div className="iap-section iap-section--positive">
                <h3>Suggested fix</h3>
                <p>{selectedIssue.fix}</p>
              </div>
            )}

            {selectedReview && (
              <div className="iap-review">
                {selectedReason && <p className="iap-review__reason">Reason: {selectedReason}</p>}

                {dismissingId === selectedIssue.id ? (
                  <div className="iap-review__dismiss">
                    <label className="tm-field-label" htmlFor="iap-dismiss-reason">Reason (optional)</label>
                    <textarea
                      id="iap-dismiss-reason"
                      className="tm-input iap-review__reason-input"
                      rows={2}
                      maxLength={500}
                      value={reason}
                      placeholder="e.g. The test case exists as TC-04 but was named differently."
                      onChange={(e) => setReason(e.target.value)}
                    />
                    <div className="iap-review-actions">
                      <button type="button" className="iap-review-btn iap-review-btn--dismiss"
                        disabled={busyId === selectedIssue.id} onClick={() => submitDismiss(selectedIssue)}>
                        <X size={13} /> {busyId === selectedIssue.id ? 'Saving…' : 'Dismiss gap'}
                      </button>
                      <button type="button" className="iap-review-btn" onClick={() => setDismissingId(null)}>Cancel</button>
                    </div>
                  </div>
                ) : (
                  <ReviewButtons issue={selectedIssue} {...selectedReview} />
                )}
              </div>
            )}
          </>
        ) : (
          <div className="empty-state"><p>{detailEmptyMessage}</p></div>
        )}
      </section>
    </div>
  );
}

export default IssueAnalysisPanel;

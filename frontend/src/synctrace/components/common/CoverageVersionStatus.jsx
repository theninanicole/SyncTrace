import '../../../styles/components/modal.css';
import './CoverageVersionStatus.css';

// Same badges as the IEEE evaluator's submission history.
const BADGE_CLASS = {
  IMPROVED: 'eval-status-badge eval-status-badge--improved',
  WORSENED: 'eval-status-badge eval-status-badge--worsened',
};

const badgeClass = (status) => BADGE_CLASS[status] || 'eval-status-badge eval-status-badge--same';
const formatPct = (pct) => (pct === null || pct === undefined ? '—' : `${pct}%`);

/**
 * The team's SMART Goal coverage version (one per Run AI Analysis), labelled INITIAL /
 * IMPROVED / SAME / WORSENED against the version before it, with the full history on expand.
 */
function CoverageVersionStatus({ versions = [] }) {
  if (!versions.length) {
    return (
      <div className="cv-status">
        <span className="cv-status__muted">No version yet · Run AI Analysis to save v1</span>
      </div>
    );
  }
  const latest = versions[versions.length - 1];
  const history = [...versions].reverse();

  return (
    <details className="cv-status">
      <summary className="cv-status__summary" title="Show version history">
        <span className="cv-status__version">v{latest.version}</span>
        <span className="cv-status__pct">{formatPct(latest.pct)} coverage</span>
        <span className={badgeClass(latest.status)}>{latest.status}</span>
      </summary>
      <ol className="cv-status__history" aria-label="Coverage version history">
        {history.map((v) => (
          <li key={v.version} className="cv-status__row">
            <span className="cv-status__version">v{v.version}</span>
            <span className="cv-status__pct">{formatPct(v.pct)}</span>
            <span className="cv-status__cells">{v.fullyCoveredGoals}/{v.goals} SMART goals fully covered · {v.activeStages} stage{v.activeStages === 1 ? '' : 's'}</span>
            <span className={badgeClass(v.status)}>{v.status}</span>
            <span className="cv-status__muted">{v.createdAt ? new Date(v.createdAt).toLocaleString() : ''}</span>
          </li>
        ))}
      </ol>
    </details>
  );
}

export default CoverageVersionStatus;

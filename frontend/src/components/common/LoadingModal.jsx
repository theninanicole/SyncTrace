import '../../styles/components/modal.css';
import '../../styles/components/loading-modal.css';

const ACRONYMS = new Set(['AI', 'SRS', 'SDD', 'SPMP', 'STD', 'UI', 'API']);
const SMALL_WORDS = new Set(['TO', 'OF', 'AND', 'FOR', 'IN', 'ON']);

function formatStep(step) {
  if (!step) return '';
  return step
    .split('_')
    .map((word, i) => {
      const upper = word.toUpperCase();
      if (ACRONYMS.has(upper)) return upper;
      if (i > 0 && SMALL_WORDS.has(upper)) return upper.toLowerCase();
      return upper.charAt(0) + upper.slice(1).toLowerCase();
    })
    .join(' ');
}

/**
 * Blocking, non-dismissible modal shown while a long-running operation streams progress.
 * `percent` is optional — without it the bar animates indeterminately.
 */
function LoadingModal({ isOpen, title = 'Working…', step, message, percent, note = 'Please keep this page open until it finishes.' }) {
  if (!isOpen) return null;

  const hasPercent = typeof percent === 'number' && !Number.isNaN(percent);
  const clamped = hasPercent ? Math.max(0, Math.min(100, Math.round(percent))) : 0;
  const stepLabel = formatStep(step);

  return (
    <div className="app-modal__overlay loading-modal__overlay" role="presentation">
      <div
        className="app-modal__container loading-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="loading-modal-title"
        aria-busy="true"
      >
        <div className="loading-modal__spinner" aria-hidden="true" />
        <h2 id="loading-modal-title" className="loading-modal__title">{title}</h2>
        {stepLabel && <span className="loading-modal__step">{stepLabel}</span>}
        <p className="loading-modal__message" aria-live="polite">{message || 'Starting…'}</p>

        <div
          className={`loading-modal__bar${hasPercent ? '' : ' loading-modal__bar--indeterminate'}`}
          role="progressbar"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={hasPercent ? clamped : undefined}
        >
          <div className="loading-modal__fill" style={hasPercent ? { width: `${clamped}%` } : undefined} />
        </div>
        {hasPercent && <span className="loading-modal__percent">{clamped}%</span>}

        {note && <p className="loading-modal__note">{note}</p>}
      </div>
    </div>
  );
}

export default LoadingModal;

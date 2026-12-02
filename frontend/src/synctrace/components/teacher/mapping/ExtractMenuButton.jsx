import { useEffect, useRef, useState } from 'react';
import { ChevronDown } from 'lucide-react';
import './ExtractMenuButton.css';

/**
 * One "Extract" button for the mapping header. On the Proposal → SRS stage it opens a menu to
 * choose SMART goals or components; on other stages only components can be extracted, so it
 * acts directly.
 */
function ExtractMenuButton({ showGoals, onExtractGoals, onExtractComponents, className = 'btn btn--soft' }) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef(null);

  useEffect(() => {
    if (!open) return undefined;
    const onPointerDown = (e) => { if (!rootRef.current?.contains(e.target)) setOpen(false); };
    const onKeyDown = (e) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('mousedown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);

  if (!showGoals) {
    return (
      <button className={className} type="button" onClick={onExtractComponents}>
        Extract Components
      </button>
    );
  }

  const choose = (action) => {
    setOpen(false);
    action();
  };

  return (
    <div className="extract-menu" ref={rootRef}>
      <button
        className={`${className} extract-menu__trigger`}
        type="button"
        aria-haspopup="menu"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
      >
        Extract <ChevronDown size={14} aria-hidden="true" />
      </button>
      {open && (
        <div className="extract-menu__list" role="menu">
          <button type="button" role="menuitem" className="extract-menu__item" onClick={() => choose(onExtractGoals)}>
            SMART Goals
          </button>
          <button type="button" role="menuitem" className="extract-menu__item" onClick={() => choose(onExtractComponents)}>
            Components
          </button>
        </div>
      )}
    </div>
  );
}

export default ExtractMenuButton;

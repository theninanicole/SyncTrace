import { useMemo, useState } from 'react';
import { componentLabel } from '../../../constants';

/**
 * Source column for the stages mapped per SMART Goal (SRS → SDD, STD, SPMP): one card per goal.
 * The goal is what the student clicks and links (G3 → SD-09). Its SRS components from
 * Proposal → SRS are shown as pills, a guide to what the targets should cover; clicking a pill
 * previews that component.
 */
function GoalSourceColumn({
  heading,
  goals,
  loading,
  selectedId,
  linkedIds,
  mappedCounts,
  onSelect,
  onPreview,
  emptyHint,
}) {
  const [query, setQuery] = useState('');

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return goals;
    return goals.filter((goal) => goal.code.toLowerCase().includes(q)
      || goal.description.toLowerCase().includes(q)
      || goal.srsComponents.some((c) => componentLabel(c).toLowerCase().includes(q)));
  }, [goals, query]);

  return (
    <div className="stm-column">
      <div className="stm-column__header">
        <span title={emptyHint}>{heading}</span>
      </div>

      <label className="stm-search">
        <input
          type="text"
          placeholder="Search goals or SRS components…"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
      </label>

      {loading ? (
        <div className="stm-column-empty"><p>Loading SMART Goals…</p></div>
      ) : goals.length === 0 ? (
        <div className="stm-column-empty"><p>{emptyHint}</p></div>
      ) : filtered.length === 0 ? (
        <p className="tm-muted stm-column-noresults">Nothing matches “{query}”.</p>
      ) : (
        <div className="stm-component-list">
          {filtered.map((goal) => {
            const count = mappedCounts?.[goal.id] || 0;
            const isSelected = selectedId === goal.id;
            const isLinked = linkedIds?.has(goal.id);
            const fullGoal = [goal.description, ...goal.specifics.map((d) => `• ${d}`)].join('\n');
            return (
              <div
                key={goal.id}
                className={[
                  'stm-component-card',
                  'stm-goal-source',
                  isSelected ? 'stm-component-card--selected' : '',
                  isLinked ? 'stm-component-card--linked' : '',
                ].filter(Boolean).join(' ')}
              >
                <button
                  type="button"
                  className="stm-goal-source__head"
                  onClick={() => onSelect(goal.id)}
                  aria-pressed={isSelected}
                  title={fullGoal}
                >
                  <span className="stm-component-card__top">
                    <span className="stm-component-card__name">{goal.code}</span>
                    {count > 0 && <span className="stm-mapped-count">{count}</span>}
                  </span>
                  <span className="stm-goal-source__desc">{goal.description}</span>
                </button>
                <div className="stm-goal-source__srs">
                  <span className="stm-goal-source__srs-label">SRS</span>
                  {goal.srsComponents.length === 0 ? (
                    <span className="stm-goal-source__srs-empty">None yet. Map them in Proposal → SRS.</span>
                  ) : goal.srsComponents.map((c) => (
                    <button
                      key={c.id}
                      type="button"
                      className="stm-goal-source__chip"
                      title={onPreview ? `Preview ${componentLabel(c)} · ${c.name}` : c.name}
                      onClick={onPreview ? () => onPreview(c) : undefined}
                      disabled={!onPreview}
                    >
                      {componentLabel(c)}
                    </button>
                  ))}
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

export default GoalSourceColumn;

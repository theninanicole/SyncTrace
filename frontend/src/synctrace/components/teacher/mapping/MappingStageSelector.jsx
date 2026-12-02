/**
 * @param locks        { [stageKey]: { locked, reasons } } from useStagedTraceability
 * @param disableLocked students can't open a locked stage; teachers can (to monitor), with a banner
 */
function MappingStageSelector({ stages, selectedStage, onChange, locks, disableLocked = false }) {
  return (
    <label className="stm-stage-select">
      <span className="stm-stage-select__label">Stage</span>
      <select value={selectedStage} onChange={(e) => onChange(e.target.value)}>
        {stages.map((s) => {
          const lock = locks?.[s.key];
          return (
            <option
              key={s.key}
              value={s.key}
              disabled={disableLocked && lock?.locked && s.key !== selectedStage}
              title={lock?.locked ? lock.reasons.join(' ') : undefined}
            >
              {s.label}{lock?.locked ? ' (locked)' : ''}
            </option>
          );
        })}
      </select>
    </label>
  );
}

export default MappingStageSelector;

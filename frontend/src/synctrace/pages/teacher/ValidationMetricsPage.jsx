import { Fragment, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ChevronDown, Plus, RefreshCw, Trash2 } from 'lucide-react';
import PanelHeader from '../../../components/common/PanelHeader';
import InfoHint from '../../../components/common/InfoHint';
import AppModal from '../../../components/common/AppModal';
import ToastMessage from '../../../components/common/ToastMessage';
import { useToast } from '../../../hooks/useToast';
import {
  createValidationSession,
  deleteValidationSession,
  exportValidationMetrics,
  getMetricsAccess,
  getValidationSessions,
  getValidationSummary,
} from '../../api';
import TeamSelect from '../../components/common/TeamSelect';
import './TraceabilityMappingPage.css';
import './OverviewPage.css';
import './ValidationMetricsPage.css';

const EXPORT_FORMATS = [
  { key: 'zip', label: 'CSV (zip)' },
  { key: 'xlsx', label: 'Excel (.xlsx)' },
];

const PERIODS = [
  { key: 'all', label: 'All time' },
  { key: 'session', label: 'Session' },
  { key: 'range', label: 'Date range' },
];

// The measurable SMART Goal targets (REQ-408).
const TARGET_HINTS = {
  T1: 'Server time of each SMART Goal extraction, component extraction (per document) and repository ingestion (per repository). Each run must succeed within 5 minutes.',
  T2: 'Covered cells ÷ (goal rows × stages started), saved as a new version after every Analyze run. v1 is the first attempt; the value is the latest version, and a team is measured only once it has a v2 (a correction). Each version is labelled against the one before it, comparing only the stages that version had, so starting a new stage is not a step back.',
  T3: 'Accepted + edited ÷ (accepted + edited + rejected) AI-suggested links. Pending and stale suggestions are not in the rate.',
  T4: 'Confirmed ÷ (confirmed + dismissed) gaps, by teachers or students. Each gap counts once by its latest decision; decisions carry forward to re-runs. Unreviewed gaps are not counted.',
  T5: 'Detected gaps that received both a diagnostic explanation and a recommendation, over every analysis run that found a gap.',
  T6: 'One teacher session on a team’s Traceability Results, until they leave, switch team, export, or stop interacting for 30 minutes (idle time is not counted).',
  T7: 'Server time to build and render the audit report, per export format.',
};

const PART_LABELS = { M1: 'Goal extraction', M2: 'Component extraction', M3: 'Repository ingestion' };

function formatDuration(ms) {
  if (ms === null || ms === undefined) return '—';
  if (ms < 1_000) return `${Math.round(ms)} ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`;
  const minutes = Math.floor(ms / 60_000);
  const seconds = Math.round((ms % 60_000) / 1000);
  return `${minutes}m ${String(seconds).padStart(2, '0')}s`;
}

function formatTarget(target) {
  if (target.targetUnit === '%') return `${target.target >= 100 ? '' : '≥ '}${target.target}%`;
  if (target.target >= 60_000 && target.target % 60_000 === 0) return `≤ ${target.target / 60_000} min`;
  if (target.target % 1_000 === 0) return `≤ ${target.target / 1_000} s`;
  return `≤ ${formatDuration(target.target)}`;
}

function formatPct(value) {
  return value === null || value === undefined ? '—' : `${value}%`;
}

function ResultBadge({ met }) {
  if (met === true) return <span className="status-chip status-chip--sent">Met</span>;
  if (met === false) return <span className="status-chip status-chip--critical">Not met</span>;
  return <span className="status-chip vm-chip--none">No data</span>;
}

const isTimed = (target) => target.targetUnit === 'ms';

function targetDetail(target) {
  const d = target.details || {};
  switch (target.code) {
    case 'T1':
    case 'T7':
      return target.failed ? `${target.failed} failed` : '';
    case 'T2': {
      const plural = (n, word) => `${n} team${n === 1 ? '' : 's'} ${word}`;
      // Teams without a score yet: mapping changed but not analyzed, or not updated since v1.
      const waiting = [
        d.awaitingAnalysisTeams ? plural(d.awaitingAnalysisTeams, 'updated the mapping · run Analyze to score it') : '',
        d.uncorrectedTeams ? plural(d.uncorrectedTeams, 'not updated since v1') : '',
      ].filter(Boolean);
      if (!d.totalCells) {
        if (!d.versions) return 'No analysis run yet';
        if (d.teams <= 1) {
          return d.awaitingAnalysisTeams
            ? 'Mapping updated since the last analysis · run Analyze to see the new score'
            : 'No score until the mapping is updated and analyzed (v2 or later)';
        }
        return waiting.join(' · ') || 'No score yet';
      }
      const parts = [
        `${d.fullyCoveredGoals} of ${target.count} SMART goals fully covered · ${d.activeStages} stages started`,
        `${d.partialGoals} partial · ${d.unmappedGoals} unmapped`,
        `v1 ${formatPct(d.initialPct)} → now ${formatPct(d.latestOnInitialStagesPct)} on v1's stages`,
      ];
      if (d.teams > 1) parts.push(`${d.correctedTeams} of ${d.teams} teams scored`);
      return [...parts, ...waiting].join(' · ');
    }
    case 'T3':
      return `${d.accepted} accepted · ${d.edited} edited · ${d.rejected} rejected · ${d.pending} pending`;
    case 'T4':
      return `${d.confirmed} confirmed · ${d.dismissed} dismissed · ${d.unreviewed} unreviewed`;
    case 'T5':
      return d.gapsDetected
        ? `${d.gapsWithBoth} of ${d.gapsDetected} gaps explained · latest run ${formatPct(d.latestRunPct)}`
        : 'No gaps detected yet';
    case 'T6':
      return d.inProgress ? `${d.inProgress} in progress` : '';
    default:
      return '';
  }
}

/** Per target: how many teams met it, out of the teams with data for it. */
function teamsMetByTarget(teams) {
  const tally = {};
  teams.forEach((team) => team.targets.forEach((target) => {
    if (target.targetMet === null || target.targetMet === undefined) return;
    tally[target.code] = tally[target.code] || { met: 0, measured: 0 };
    tally[target.code].measured += 1;
    if (target.targetMet) tally[target.code].met += 1;
  }));
  return tally;
}

function formatTeamsMet(tally) {
  return tally ? `${tally.met} of ${tally.measured}` : '—';
}

// Same badges as the IEEE evaluator's submission history.
const VERSION_BADGE = {
  IMPROVED: 'eval-status-badge eval-status-badge--improved',
  WORSENED: 'eval-status-badge eval-status-badge--worsened',
};

/** T2: one team's coverage versions, oldest first, labelled like the IEEE submission history. */
function CoverageVersions({ history }) {
  if (!history?.length) return null;
  return (
    <ol className="vm-versions" aria-label="SMART Goal coverage versions">
      {history.map((v) => (
        <li key={v.version} className="vm-versions__item"
          title={`${v.fullyCoveredGoals} of ${v.goals} SMART goals fully covered · ${v.activeStages} stages · ${new Date(v.createdAt).toLocaleString()}`}>
          <span className="vm-versions__label">v{v.version}</span>
          <span className="vm-num">{formatPct(v.pct)}</span>
          <span className={VERSION_BADGE[v.status] || 'eval-status-badge eval-status-badge--same'}>{v.status}</span>
        </li>
      ))}
    </ol>
  );
}

function TargetRow({ target, overview, teamsMet, part = false }) {
  const timed = isTimed(target);
  const detail = part ? '' : targetDetail(target);
  const history = !part && target.code === 'T2' ? target.details?.history : null;
  return (
    <tr className={part ? 'vm-row--part' : undefined}>
      <td>
        {part ? (
          <span className="vm-part-label">{PART_LABELS[target.code] || target.label}</span>
        ) : (
          <>
            <span className="vm-metric-code">{target.code}</span> {target.label}
            <InfoHint text={TARGET_HINTS[target.code]} />
            {detail && <div className="vm-detail">{detail}</div>}
            <CoverageVersions history={history} />
          </>
        )}
      </td>
      <td>{formatTarget(target)}</td>
      <td className="vm-num">{timed ? formatDuration(target.latestMs) : formatPct(target.valuePct)}</td>
      <td className="vm-num">{timed ? formatDuration(target.averageMs) : '—'}</td>
      <td className="vm-num">{timed ? formatDuration(target.maxMs) : '—'}</td>
      <td className="vm-num">{timed ? (target.overLimit ?? 0) : '—'}</td>
      {overview && <td className="vm-num">{part ? '' : formatTeamsMet(teamsMet[target.code])}</td>}
      <td><ResultBadge met={target.targetMet} /></td>
    </tr>
  );
}

/** @param teamsMet when set, the card is the all-teams overview and shows a "Teams met" column */
function TeamCard({ team, teamsMet = null, teamCount = 0 }) {
  const overview = teamsMet !== null;
  const met = team.targets.filter((t) => t.targetMet === true).length;
  const measured = team.targets.filter((t) => t.targetMet !== null && t.targetMet !== undefined).length;

  return (
    <section className={`card vm-team-card${overview ? ' vm-team-card--overview' : ''}`}>
      <header className="vm-team-card__header">
        <div>
          <h3 className="vm-team-card__title">{overview ? 'All teams overview' : `Team ${team.teamId}`}</h3>
          {overview && (
            <p className="tm-muted vm-overview-note">
              {teamCount} team{teamCount === 1 ? '' : 's'} · every run and decision pooled together, so averages and rates are over all teams.
            </p>
          )}
        </div>
        <span className="tm-badge">{measured === 0 ? 'No data yet' : `${met} of ${measured} measured targets met`}</span>
      </header>

      <div className="vm-table-wrap">
        <table className="app-table vm-table">
          <thead>
            <tr>
              <th>Target</th>
              <th>Goal</th>
              <th className="vm-num">Current</th>
              <th className="vm-num">Average</th>
              <th className="vm-num">Max</th>
              <th className="vm-num">Over limit</th>
              {overview && <th className="vm-num">Teams met</th>}
              <th>Result</th>
            </tr>
          </thead>
          <tbody>
            {team.targets.map((target) => (
              <Fragment key={target.code}>
                <TargetRow target={target} overview={overview} teamsMet={teamsMet || {}} />
                {(target.breakdown || []).filter((part) => part.count > 0).map((part) => (
                  <TargetRow key={`${target.code}-${part.code}`} target={part} overview={overview} teamsMet={{}} part />
                ))}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
      <p className="tm-muted vm-current-note">
        Current is the latest run or session for time targets, and the rate for percentage targets.
      </p>
    </section>
  );
}

function toIsoStart(date) {
  return date ? new Date(`${date}T00:00:00`).toISOString() : null;
}

function toIsoEndExclusive(date) {
  if (!date) return null;
  const end = new Date(`${date}T00:00:00`);
  end.setDate(end.getDate() + 1);
  return end.toISOString();
}

function sessionLabel(session) {
  const start = new Date(session.startsAt);
  const end = new Date(session.endsAt);
  const time = (d) => d.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  return `${session.name} (${start.toLocaleDateString()} ${time(start)}–${time(end)})`;
}

function NewSessionModal({ isOpen, onClose, onCreate, selectedTeams }) {
  const today = new Date().toISOString().slice(0, 10);
  const [name, setName] = useState('');
  const [date, setDate] = useState(today);
  const [start, setStart] = useState('09:00');
  const [end, setEnd] = useState('11:00');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  async function submit() {
    setError('');
    const startsAt = new Date(`${date}T${start}`);
    const endsAt = new Date(`${date}T${end}`);
    if (!(endsAt > startsAt)) {
      setError('The session must end after it starts.');
      return;
    }
    setSaving(true);
    try {
      const fallbackName = `Validation session — ${startsAt.toLocaleDateString([], { month: 'short', day: 'numeric' })}, `
        + `${startsAt.toLocaleTimeString([], { hour: 'numeric' })}–${endsAt.toLocaleTimeString([], { hour: 'numeric' })}`;
      await onCreate({
        name: name.trim() || fallbackName,
        sessionDate: date,
        startsAt: startsAt.toISOString(),
        endsAt: endsAt.toISOString(),
        teamIds: selectedTeams,
      });
      setName('');
      onClose();
    } catch (err) {
      setError(err.message);
    } finally {
      setSaving(false);
    }
  }

  return (
    <AppModal
      isOpen={isOpen}
      title="New validation session"
      subtitle="Marks a time window so exports can be filtered to it. Recording is always on."
      onClose={onClose}
      footer={(
        <>
          <button type="button" className="btn btn--ghost" onClick={onClose} disabled={saving}>Cancel</button>
          <button type="button" className="btn btn--primary" onClick={submit} disabled={saving}>
            {saving ? 'Saving…' : 'Create session'}
          </button>
        </>
      )}
    >
      <div className="vm-form">
        <label className="vm-form__field">
          <span className="tm-field-label">Name</span>
          <input className="tm-input" value={name} placeholder="Validation session — Nov 25, 9–11 AM"
            onChange={(e) => setName(e.target.value)} />
        </label>
        <div className="vm-form__row">
          <label className="vm-form__field">
            <span className="tm-field-label">Date</span>
            <input className="tm-input" type="date" value={date} onChange={(e) => setDate(e.target.value)} />
          </label>
          <label className="vm-form__field">
            <span className="tm-field-label">Start</span>
            <input className="tm-input" type="time" value={start} onChange={(e) => setStart(e.target.value)} />
          </label>
          <label className="vm-form__field">
            <span className="tm-field-label">End</span>
            <input className="tm-input" type="time" value={end} onChange={(e) => setEnd(e.target.value)} />
          </label>
        </div>
        <p className="tm-muted">
          Teams: {selectedTeams.length === 0 ? 'all teams' : selectedTeams.join(', ')} (from the team filter).
        </p>
        {error && <p className="vm-error">{error}</p>}
      </div>
    </AppModal>
  );
}

function ValidationMetricsContent() {
  const { toast, showToast, hideToast } = useToast();
  const [selectedTeams, setSelectedTeams] = useState([]);
  const [sessions, setSessions] = useState([]);
  const [period, setPeriod] = useState('all');
  const [sessionId, setSessionId] = useState('');
  const [fromDate, setFromDate] = useState('');
  const [toDate, setToDate] = useState('');
  const [summary, setSummary] = useState(null);
  const [loading, setLoading] = useState(true);
  const [exporting, setExporting] = useState('');
  const [exportMenuOpen, setExportMenuOpen] = useState(false);
  const exportMenuRef = useRef(null);

  useEffect(() => {
    if (!exportMenuOpen) return undefined;
    const onPointerDown = (e) => {
      if (!exportMenuRef.current?.contains(e.target)) setExportMenuOpen(false);
    };
    const onKeyDown = (e) => {
      if (e.key === 'Escape') setExportMenuOpen(false);
    };
    document.addEventListener('mousedown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('mousedown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [exportMenuOpen]);
  const [showNewSession, setShowNewSession] = useState(false);

  const filter = useMemo(() => ({
    teamCodes: selectedTeams,
    sessionId: period === 'session' && sessionId ? sessionId : null,
    from: period === 'range' ? toIsoStart(fromDate) : null,
    to: period === 'range' ? toIsoEndExclusive(toDate) : null,
  }), [selectedTeams, period, sessionId, fromDate, toDate]);

  const loadSummary = useCallback(async () => {
    setLoading(true);
    try {
      setSummary(await getValidationSummary(filter));
    } catch (err) {
      showToast(err.message, 'error');
    } finally {
      setLoading(false);
    }
  }, [filter, showToast]);

  useEffect(() => {
    getValidationSessions().then(setSessions).catch((err) => showToast(err.message, 'error'));
  }, [showToast]);

  useEffect(() => {
    if (period === 'session' && !sessionId) return;
    loadSummary();
  }, [loadSummary, period, sessionId]);

  async function handleExport(format) {
    setExporting(format);
    try {
      const { filename } = await exportValidationMetrics(format, filter);
      showToast(`Downloaded ${filename}`, 'success');
    } catch (err) {
      showToast(err.message, 'error');
    } finally {
      setExporting('');
    }
  }

  async function handleCreateSession(session) {
    const created = await createValidationSession(session);
    setSessions((current) => [created, ...current]);
    setPeriod('session');
    setSessionId(String(created.id));
    showToast('Validation session saved.', 'success');
  }

  async function handleDeleteSession() {
    if (!sessionId) return;
    try {
      await deleteValidationSession(sessionId);
      setSessions((current) => current.filter((s) => String(s.id) !== String(sessionId)));
      setSessionId('');
      showToast('Validation session removed. Recorded data is unchanged.', 'success');
    } catch (err) {
      showToast(err.message, 'error');
    }
  }

  const teamSummaries = useMemo(() => summary?.teams || [], [summary]);
  const teamsMet = useMemo(() => teamsMetByTarget(teamSummaries), [teamSummaries]);
  const showOverview = selectedTeams.length === 0 && summary?.overall && teamSummaries.length > 0;
  const exportLabel = selectedTeams.length === 1 ? `team ${selectedTeams[0]}` : (selectedTeams.length ? `${selectedTeams.length} teams` : 'all teams');

  return (
    <div className="vm-root">
      <ToastMessage toast={toast} onClose={hideToast} />

      <PanelHeader
        title="Metrics"
        subtitle="The measurable SMART Goal targets, recorded automatically for every team."
        actions={(
          <div className="vm-actions">
            <button type="button" className="btn btn--ghost" onClick={loadSummary} disabled={loading}>
              <RefreshCw size={14} /> Refresh
            </button>
            <div className="vm-export" ref={exportMenuRef}>
              <button type="button" className="btn btn--primary" disabled={!!exporting}
                aria-haspopup="menu" aria-expanded={exportMenuOpen}
                onClick={() => setExportMenuOpen((open) => !open)}>
                {exporting ? 'Exporting…' : 'Export'} <ChevronDown size={14} />
              </button>
              {exportMenuOpen && (
                <div className="vm-export__menu" role="menu">
                  {EXPORT_FORMATS.map((f) => (
                    <button key={f.key} type="button" role="menuitem" className="vm-export__item"
                      onClick={() => { setExportMenuOpen(false); handleExport(f.key); }}>
                      {f.label}
                    </button>
                  ))}
                </div>
              )}
            </div>
          </div>
        )}
      />

      <section className="card vm-filters">
        <div className="vm-filters__group">
          <span className="tm-field-label">Period</span>
          <div className="teacher-chip-group">
            {PERIODS.map((p) => (
              <button key={p.key} type="button"
                className={`teacher-chip ${period === p.key ? 'teacher-chip--active' : ''}`}
                onClick={() => setPeriod(p.key)}>
                {p.label}
              </button>
            ))}
          </div>
          {period === 'session' && (
            <div className="vm-filters__inline">
              <select className="tm-select vm-session-select" value={sessionId}
                onChange={(e) => setSessionId(e.target.value)} aria-label="Validation session">
                <option value="">{sessions.length ? 'Choose a session…' : 'No sessions yet'}</option>
                {sessions.map((s) => <option key={s.id} value={s.id}>{sessionLabel(s)}</option>)}
              </select>
              <button type="button" className="btn btn--ghost" onClick={() => setShowNewSession(true)}>
                <Plus size={14} /> New session
              </button>
              {sessionId && (
                <button type="button" className="btn btn--ghost" onClick={handleDeleteSession} aria-label="Delete session">
                  <Trash2 size={14} />
                </button>
              )}
            </div>
          )}
          {period === 'range' && (
            <div className="vm-filters__inline">
              <input className="tm-input vm-date" type="date" value={fromDate} aria-label="From"
                onChange={(e) => setFromDate(e.target.value)} />
              <span className="tm-muted">to</span>
              <input className="tm-input vm-date" type="date" value={toDate} aria-label="To"
                onChange={(e) => setToDate(e.target.value)} />
            </div>
          )}
        </div>

        <div className="vm-filters__group">
          <span className="tm-field-label">Teams</span>
          <TeamSelect
            value={selectedTeams[0] || ''}
            onChange={(code) => setSelectedTeams(code ? [code] : [])}
            allLabel="All teams"
          />
        </div>
        <p className="tm-muted vm-export-note">Exports include {exportLabel} for the selected period.</p>
      </section>

      {loading ? (
        <p className="tm-muted">Loading metrics…</p>
      ) : period === 'session' && !sessionId ? (
        <div className="empty-state">Choose a validation session, or create one for the time window you ran.</div>
      ) : teamSummaries.length === 0 ? (
        <div className="empty-state">
          No data recorded for this period yet. Targets fill in as teams extract goals and components, review AI
          suggestions and findings, and as teachers review results and export reports.
        </div>
      ) : (
        <div className="vm-team-list">
          {showOverview
            ? <TeamCard team={summary.overall} teamsMet={teamsMet} teamCount={teamSummaries.length} />
            : teamSummaries.map((team) => <TeamCard key={team.teamId} team={team} />)}
        </div>
      )}

      <NewSessionModal
        isOpen={showNewSession}
        onClose={() => setShowNewSession(false)}
        onCreate={handleCreateSession}
        selectedTeams={selectedTeams}
      />
    </div>
  );
}

/**
 * Validation metrics are for SyncTrace developers only. The page isn't linked anywhere; a
 * developer opens /synctrace/metrics, and the server confirms the account is on the developer
 * list (it also refuses every metrics request from anyone else).
 */
function ValidationMetricsPage() {
  const [access, setAccess] = useState('checking'); // checking | developer | denied

  useEffect(() => {
    let cancelled = false;
    getMetricsAccess()
      .then((data) => { if (!cancelled) setAccess(data?.developer ? 'developer' : 'denied'); })
      .catch(() => { if (!cancelled) setAccess('denied'); });
    return () => { cancelled = true; };
  }, []);

  if (access === 'developer') return <ValidationMetricsContent />;
  return (
    <div className="vm-root">
      <PanelHeader title="Metrics" subtitle={access === 'checking' ? 'Checking access…' : undefined} />
      {access === 'denied' && (
        <p className="tm-muted">This page is only available to SyncTrace developers.</p>
      )}
    </div>
  );
}

export default ValidationMetricsPage;

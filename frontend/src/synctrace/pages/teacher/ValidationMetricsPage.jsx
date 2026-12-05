import { Fragment, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { BarChart3, Download, RefreshCw } from 'lucide-react';
import PanelHeader from '../../../components/common/PanelHeader';
import InfoHint from '../../../components/common/InfoHint';
import ToastMessage from '../../../components/common/ToastMessage';
import { useToast } from '../../../hooks/useToast';
import {
  exportValidationMetrics,
  getMetricsAccess,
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

// The measurable SMART Goal targets (REQ-408).
const TIMED_FORMULAS = [
  'Average = total time ÷ number of runs.',
  'Max = the longest run. Over limit = runs longer than the Goal.',
];

const TARGET_HINTS = {
  T1: [
    'How long the server takes to extract or ingest.',
    '',
    'Each run counts: SMART goal extraction, component extraction (per document) and repository ingestion (per repository).',
    '',
    ...TIMED_FORMULAS,
    'Met when every run succeeds within the Goal.',
  ].join('\n'),
  T2: [
    'How many of the SMART goals’ objectives are covered after a team corrects its mapping.',
    '',
    'v1: the team’s first Analyze run.',
    'v2: the team’s latest Analyze run with links that differ from v1. A rerun with the same links doesn’t count.',
    '',
    'SMART Goal Traceability Coverage = Σ objectives covered in each reached stage ÷ (total objectives × stages the team has reached) × 100%',
    'Objectives: each SMART goal’s Specific objectives, or the General goal when it has none.',
    'Covered in a stage: the goal has every required component for that stage and no open gap there names the objective.',
    '',
    'Value = sum of the scored teams’ v2 coverage ÷ number of scored teams.',
    'Met when Value ≥ Goal and enough teams are scored (see Pass rule).',
    'Teams met is for information only.',
  ].join('\n'),
  T3: [
    'How often teams keep the links the AI suggests.',
    '',
    'Value = (accepted + edited) ÷ (accepted + edited + rejected).',
    'Pending and outdated suggestions aren’t counted.',
    'Met when Value ≥ Goal.',
  ].join('\n'),
  T4: [
    'How many AI-detected gaps turn out to be real.',
    '',
    'Value = confirmed ÷ (confirmed + dismissed), by teachers or students.',
    'Each gap counts once, by its latest decision. Decisions carry over to later runs.',
    'Unreviewed gaps aren’t counted.',
    'Met when Value ≥ Goal.',
  ].join('\n'),
  T5: [
    'How many detected gaps come with both an explanation and a recommendation.',
    '',
    'Value = gaps with both ÷ all detected gaps, across every analysis run that found a gap.',
    'Met when Value ≥ Goal.',
  ].join('\n'),
  T6: [
    'How long a teacher spends reviewing one team’s results.',
    '',
    'Counts time on a team’s results page opened from the Overview, only while the tab is visible and the teacher used the mouse, keyboard or scroll in the last 2 minutes.',
    'Visits by the same teacher to the same team within 30 minutes count as one review.',
    '',
    'Average = total review time ÷ number of reviews.',
    'Max = the longest review. Over limit = reviews longer than the Goal.',
    'Met when Average ≤ Goal.',
    'Over limit and Teams met are for information only.',
  ].join('\n'),
  T7: [
    'How long the server takes to build and render the audit report.',
    '',
    'Each export counts, in every format.',
    '',
    ...TIMED_FORMULAS,
    'Met when every export succeeds within the Goal.',
  ].join('\n'),
};

const PART_LABELS = { M1: 'Goal extraction', M2: 'Component extraction', M3: 'Repository ingestion' };

function formatDuration(ms) {
  if (ms === null || ms === undefined) return '—';
  if (ms < 1_000) return `${Math.round(ms)} ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`;
  // Round to whole seconds first, so 36m 59.6s reads 37m 00s, not 36m 60s.
  const totalSeconds = Math.round(ms / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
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

function ResultBadge({ met, notYetMeasurable = false }) {
  if (notYetMeasurable) return <span className="status-chip vm-chip--none">Not yet measurable</span>;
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
      const n = (count, word) => `${count ?? 0} team${count === 1 ? '' : 's'} ${word}`;
      const parts = [
        n(d.scoredTeams, 'scored'),
        n(d.pendingTeams, 'pending correction'),
        n(d.notStartedTeams, 'not started'),
      ];
      if (d.notYetMeasurable) parts.push(`Not yet measurable: needs ${d.minTeams} teams scored`);
      return parts.join(' · ');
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
      return target.count
        ? `${target.count} review${target.count === 1 ? '' : 's'} from ${d.sessions} session${d.sessions === 1 ? '' : 's'}`
        : 'No reviews yet';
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

/** Bar for a percentage target: fill = value, tick = goal. */
function RateMeter({ target }) {
  if (target.valuePct === null || target.valuePct === undefined) return null;
  const tone = target.targetMet === true ? 'ok' : target.targetMet === false ? 'bad' : 'none';
  return (
    <span className={`vm-meter vm-meter--${tone}`} aria-hidden="true">
      <span className="vm-meter__fill" style={{ width: `${Math.min(100, Math.max(0, target.valuePct))}%` }} />
      {target.target < 100 && <span className="vm-meter__goal" style={{ left: `${target.target}%` }} />}
    </span>
  );
}

function TargetLabel({ target, part }) {
  if (part) return <span className="vm-part-label">{PART_LABELS[target.code] || target.label}</span>;
  const detail = targetDetail(target);
  const t2 = target.code === 'T2' ? target.details : null;
  return (
    <>
      <div className="vm-target-name">
        <span className="vm-metric-code">{target.code}</span>
        <span>{target.label}</span>
        <InfoHint text={TARGET_HINTS[target.code]} />
      </div>
      {detail && <div className="vm-detail">{detail}</div>}
      {t2?.minTeams && t2.passRule ? <div className="vm-detail">Pass rule: {t2.passRule}</div> : null}
    </>
  );
}

/** One Value cell for a duration target: the average, then latest, max and over-limit. */
function DurationValue({ target }) {
  const missed = target.targetMet === false;
  return (
    <>
      <span className={`vm-value${missed ? ' vm-num--missed' : ''}`}>{formatDuration(target.averageMs)} avg</span>
      <span className="vm-value-sub">
        Latest {formatDuration(target.latestMs)} · Max {formatDuration(target.maxMs)}
        {target.overLimit ? <span className="vm-num--missed"> · {target.overLimit} over</span> : null}
      </span>
    </>
  );
}

/** @param compact one Value column for every target (the All tab) instead of the duration columns */
function TargetRow({ target, overview, teamsMet, part = false, compact = false }) {
  const timed = isTimed(target);
  const missed = target.targetMet === false;
  let valueCells;
  if (!timed) {
    valueCells = (
      <td className="vm-num vm-col-value">
        <span className={`vm-value${missed ? ' vm-num--missed' : ''}`}>{formatPct(target.valuePct)}</span>
        <RateMeter target={target} />
      </td>
    );
  } else if (compact) {
    valueCells = <td className="vm-num vm-col-value"><DurationValue target={target} /></td>;
  } else {
    valueCells = (
      <>
        <td className={`vm-num${missed ? ' vm-num--missed' : ''}`}>{formatDuration(target.latestMs)}</td>
        <td className="vm-num">{formatDuration(target.averageMs)}</td>
        <td className="vm-num">{formatDuration(target.maxMs)}</td>
        <td className={`vm-num${target.overLimit ? ' vm-num--missed' : ''}`}>{target.overLimit ?? 0}</td>
      </>
    );
  }
  return (
    <tr className={part ? 'vm-row--part' : undefined}>
      <td className="vm-col-target"><TargetLabel target={target} part={part} /></td>
      <td className="vm-col-goal">{formatTarget(target)}</td>
      {valueCells}
      {overview && <td className="vm-num vm-col-teams">{part ? '' : formatTeamsMet(teamsMet[target.code])}</td>}
      <td className="vm-col-result">
        {part ? null : <ResultBadge met={target.targetMet} notYetMeasurable={target.details?.notYetMeasurable === true} />}
      </td>
    </tr>
  );
}

/** @param layout 'rates', 'durations' or 'all' (every target in one Value column) */
function TargetTable({ layout, targets, overview, teamsMet, caption = null }) {
  if (!targets.length) return <div className="empty-state">No targets in this group.</div>;
  const timed = layout === 'durations';
  const compact = layout === 'all';
  return (
    <div className="vm-table-block">
      {caption && <h3 className="vm-table-caption">{caption}</h3>}
      <div className="vm-table-wrap">
      <table className={`app-table vm-table${timed ? ' vm-table--timed' : ''}${compact ? ' vm-table--all' : ''}`}>
        <thead>
          <tr>
            <th className="vm-col-target">Target</th>
            <th className="vm-col-goal">Goal</th>
            {timed ? (
              <>
                <th className="vm-num">Latest</th>
                <th className="vm-num">Average</th>
                <th className="vm-num">Max</th>
                <th className="vm-num">Over limit</th>
              </>
            ) : (
              <th className="vm-num vm-col-value">Value</th>
            )}
            {overview && <th className="vm-num vm-col-teams">Teams met</th>}
            <th className="vm-col-result">Result</th>
          </tr>
        </thead>
        <tbody>
          {targets.map((target) => (
            <Fragment key={target.code}>
              <TargetRow target={target} overview={overview} teamsMet={teamsMet} compact={compact} />
              {(target.breakdown || []).filter((part) => part.count > 0).map((part) => (
                <TargetRow key={`${target.code}-${part.code}`} target={part} overview={overview} teamsMet={{}} part compact={compact} />
              ))}
            </Fragment>
          ))}
        </tbody>
      </table>
      </div>
    </div>
  );
}

/** Card above the table: whose targets these are, and how many are met. */
function SummaryCard({ team, overview }) {
  const met = team.targets.filter((t) => t.targetMet === true && t.details?.notYetMeasurable !== true).length;
  return (
    <section className="vm-summary">
      <span className="vm-summary__icon" aria-hidden="true"><BarChart3 size={18} /></span>
      <h3 className="vm-summary__title">{overview ? 'All teams' : `Team ${team.teamId}`}</h3>
      <p className="vm-summary__met">
        <strong>{met} of {team.targets.length}</strong> targets met
      </p>
    </section>
  );
}

function ValidationMetricsContent() {
  const { toast, showToast, hideToast } = useToast();
  const [selectedTeams, setSelectedTeams] = useState([]);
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
  const [tab, setTab] = useState('all');

  const filter = useMemo(() => ({ teamCodes: selectedTeams }), [selectedTeams]);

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
    loadSummary();
  }, [loadSummary]);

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

  const teamSummaries = useMemo(() => summary?.teams || [], [summary]);
  const teamsMet = useMemo(() => teamsMetByTarget(teamSummaries), [teamSummaries]);
  const showOverview = selectedTeams.length === 0 && summary?.overall && teamSummaries.length > 0;
  const views = showOverview
    ? [{ key: 'overall', team: summary.overall, overview: true }]
    : teamSummaries.map((team) => ({ key: team.teamId, team, overview: false }));
  const exportLabel = selectedTeams.length === 1 ? `team ${selectedTeams[0]}` : (selectedTeams.length ? `${selectedTeams.length} teams` : 'all teams');
  const countIn = (timed) => views[0]?.team.targets.filter((t) => isTimed(t) === timed).length ?? 0;
  const TABS = [
    { key: 'all', label: 'All', count: countIn(false) + countIn(true) },
    { key: 'rates', label: 'Rates', count: countIn(false) },
    { key: 'durations', label: 'Durations', count: countIn(true) },
  ];

  return (
    <div className="vm-root">
      <ToastMessage toast={toast} onClose={hideToast} />

      <header className="vm-page-head">
        <div>
          <h2 className="vm-page-head__title">Metrics</h2>
          <p className="vm-page-head__sub">Track the measurable SMART Goal targets, recorded automatically for every team.</p>
        </div>
      </header>

      {!loading && views.map((v) => (
        <SummaryCard key={v.key} team={v.team} overview={v.overview} />
      ))}

      <div className="vm-toolbar">
        <div className="vm-seg" role="tablist" aria-label="Target group">
          {TABS.map((t) => (
            <button key={t.key} type="button" role="tab" aria-selected={tab === t.key}
              className={`vm-seg__btn${tab === t.key ? ' vm-seg__btn--active' : ''}`}
              onClick={() => setTab(t.key)}>
              {t.label}{views.length ? <span className="vm-seg__count">{t.count}</span> : null}
            </button>
          ))}
        </div>
        <div className="vm-toolbar__right">
          <TeamSelect
            value={selectedTeams[0] || ''}
            onChange={(code) => setSelectedTeams(code ? [code] : [])}
            allLabel="All teams"
          />
          <button type="button" className="vm-tool-btn vm-tool-btn--icon" onClick={loadSummary}
            disabled={loading} aria-label="Refresh" title="Refresh">
            <RefreshCw size={14} />
          </button>
          <div className="vm-export" ref={exportMenuRef}>
            <button type="button" className="vm-tool-btn" disabled={!!exporting}
              aria-haspopup="menu" aria-expanded={exportMenuOpen}
              title={`Exports ${exportLabel}`}
              onClick={() => setExportMenuOpen((open) => !open)}>
              <Download size={14} /> {exporting ? 'Exporting…' : 'Export'}
            </button>
            {exportMenuOpen && (
              <div className="vm-export__menu" role="menu">
                <p className="vm-export__note">Exports {exportLabel}</p>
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
      </div>

      {loading ? (
        <p className="tm-muted">Loading metrics…</p>
      ) : views.length === 0 ? (
        <div className="empty-state">
          No data recorded yet. Targets fill in as teams extract goals and components, review AI suggestions and
          findings, and as teachers review results and export reports.
        </div>
      ) : (
        views.map((v) => (
          <TargetTable
            key={v.key}
            layout={tab}
            targets={tab === 'all' ? v.team.targets : v.team.targets.filter((t) => isTimed(t) === (tab === 'durations'))}
            overview={v.overview}
            teamsMet={v.overview ? teamsMet : {}}
            caption={views.length > 1 ? `Team ${v.team.teamId}` : null}
          />
        ))
      )}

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

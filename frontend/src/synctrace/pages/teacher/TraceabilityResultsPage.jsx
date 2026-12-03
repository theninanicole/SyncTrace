import { useState } from 'react';
import PanelHeader from '../../../components/common/PanelHeader';
import ToastMessage from '../../../components/common/ToastMessage';
import { useToast } from '../../../hooks/useToast';
import { useSelectedTeam } from '../../hooks/useSelectedTeam';
import { useTraceabilityResultsData } from '../../hooks/useTraceabilityResultsData';
import { useAiContinuityAnalysis } from '../../hooks/useAiContinuityAnalysis';
import { useReviewSession } from '../../hooks/useReviewSession';
import TraceabilityResults from '../../components/common/TraceabilityResults';
import ComponentDetailModal from '../../components/teacher/ComponentDetailModal';
import ExportReportButton from '../../components/common/ExportReportButton';
import TeamSelect from '../../components/common/TeamSelect';
import CoverageVersionStatus from '../../components/common/CoverageVersionStatus';
import './SourceCodePage.css';
import './TraceabilityResultsPage.css';
import LoadingModal from '../../../components/common/LoadingModal';

function TraceabilityResultsPage({ onNavigate }) {
  const { toast, showToast, hideToast } = useToast();
  const [selectedTeam, setSelectedTeam] = useSelectedTeam();
  const [previewComponent, setPreviewComponent] = useState(null);

  const {
    loading,
    rows,
    metrics,
    coverageVersions,
    aiIssues,
    analysisStatus,
    coverageScored,
    setAiFindings,
    setAiRecommendations,
    refresh: loadResults,
    reviewIssue,
    undoIssueReview,
  } = useTraceabilityResultsData(selectedTeam, { showToast });
  // REQ-407: time the teacher spends monitoring and reviewing this team (invisible).
  const { endForExport } = useReviewSession(selectedTeam);

  const {
    running: runningAiAnalysis,
    progress: aiProgress,
    run: handleRunAiAnalysis,
  } = useAiContinuityAnalysis(selectedTeam, { showToast, setAiFindings, setAiRecommendations, onComplete: loadResults });

  return (
    <div className="tp-root">
      <ToastMessage toast={toast} onClose={hideToast} />

      <PanelHeader
        title="Traceability Results"
        actions={
          <div className="teacher-header-actions">
            <button
              className="btn btn--soft"
              onClick={handleRunAiAnalysis}
              disabled={runningAiAnalysis}
            >
              {runningAiAnalysis ? 'Analyzing...' : 'Run AI Analysis'}
            </button>
            <ExportReportButton showToast={showToast} teamCode={selectedTeam} onExported={endForExport} />
          </div>
        }
      />

      <div className="tm-team-filter-row">
        <TeamSelect value={selectedTeam} onChange={setSelectedTeam} />
      </div>

      <LoadingModal
        isOpen={runningAiAnalysis}
        title="Running AI Analysis"
        step={aiProgress.step}
        message={aiProgress.message}
        percent={aiProgress.percent}
      />

      {/* Until an analysis runs on the current mapping, nothing says whether the components
          realize their goals, so the coverage figures wait for it. */}
      <div className="tp-kpi-row">
        <div className="tp-kpi tp-kpi--ok">
          <div className="tp-kpi__value">{coverageScored ? `${metrics.alignmentPercent}%` : '—'}</div>
          <div className="tp-kpi__label">Alignment</div>
          <div className="tp-kpi__subtitle">
            {coverageScored ? 'Coverage across goals' : 'Run AI Analysis to score the current mapping'}
          </div>
        </div>
        <div className="tp-kpi">
          <div className="tp-kpi__value">{metrics.unmappedGoals}</div>
          <div className="tp-kpi__label">Unmapped Goals</div>
          <div className="tp-kpi__subtitle">No traceability found</div>
        </div>
        <div className="tp-kpi">
          <div className="tp-kpi__value">{coverageScored ? metrics.partialGoals : '—'}</div>
          <div className="tp-kpi__label">Partial Goals</div>
          <div className="tp-kpi__subtitle">Some document types mapped</div>
        </div>
        <div className="tp-kpi">
          <div className="tp-kpi__value">{coverageScored ? metrics.missingCells : '—'}</div>
          <div className="tp-kpi__label">Missing Cells</div>
          <div className="tp-kpi__subtitle">Required traceability gaps</div>
        </div>
        <div className="tp-kpi">
          <div className="tp-kpi__value">{coverageScored ? metrics.fullyCoveredGoals : '—'}</div>
          <div className="tp-kpi__label">Fully Covered</div>
          <div className="tp-kpi__subtitle">Goals with all doc types</div>
        </div>
      </div>

      <div className="tp-summary">
        <div className="tp-summary__text">
          {coverageScored
            ? `${metrics.missingCells} traceability gap${metrics.missingCells !== 1 ? 's' : ''} remain across ${rows.length} goal${rows.length !== 1 ? 's' : ''}.`
            : 'No analysis of the current mapping yet. Run AI Analysis to score its coverage.'}
        </div>
        <div className="tp-summary__actions">
          {selectedTeam && <CoverageVersionStatus versions={coverageVersions} />}
        </div>
      </div>

      <TraceabilityResults
        loading={loading}
        rows={rows}
        onComponentClick={setPreviewComponent}
        onAddClick={(row, docType) => onNavigate?.('traceability', {
          focusGoalId: row.goalId,
          focusStep: 'map',
          focusDocType: docType,
        })}
        aiIssues={aiIssues}
        analysisStatus={analysisStatus}
        onReviewIssue={reviewIssue}
        onUndoIssueReview={undoIssueReview}
      />

      <ComponentDetailModal
        component={previewComponent}
        onClose={() => setPreviewComponent(null)}
        onRenamed={(updated) => { setPreviewComponent(updated); loadResults(); }}
        showToast={showToast}
      />
    </div>
  );
}

export default TraceabilityResultsPage;

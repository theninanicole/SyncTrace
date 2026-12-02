import { ArrowLeft } from 'lucide-react';
import { useState } from 'react';
import PanelHeader from '../../../components/common/PanelHeader';
import ToastMessage from '../../../components/common/ToastMessage';
import { useToast } from '../../../hooks/useToast';
import { formatDate } from '../../../utils/dashboardUtils';
import { useGroupTraceability } from '../../hooks/useGroupTraceability';
import { useReviewSession } from '../../hooks/useReviewSession';
import { STATUS_META } from '../../hooks/useGroupOverview';
import ComponentDetailModal from '../../components/teacher/ComponentDetailModal';
import TraceabilityResults from '../../components/common/TraceabilityResults';
import ExportReportButton from '../../components/common/ExportReportButton';
import './TraceabilityMappingPage.css';
import './GroupTraceabilityPage.css';

const SEVERITY_CONFIDENCE = {
  CRITICAL: 98,
  HIGH: 90,
  MEDIUM: 75,
  LOW: 60,
};

function GroupTraceabilityPage({ teamCode, onBack, onNavigate }) {
  const { toast, showToast, hideToast } = useToast();
  const {
    loading,
    section,
    rows,
    status,
    lastTraceability,
    readinessScore,
    readinessStatus,
    findingCount,
    dismissedCount,
    aiIssues,
    analysisStatus,
    reload,
    reviewIssue,
    undoIssueReview,
  } = useGroupTraceability(teamCode, showToast);
  // REQ-407: time the teacher spends monitoring and reviewing this team (invisible).
  const { endForExport } = useReviewSession(teamCode);
  const [previewComponent, setPreviewComponent] = useState(null);
  //eslint-disable-next-line no-unused-vars
  const meta = STATUS_META[status];

  return (
    <div className="gtp-root">
      <ToastMessage toast={toast} onClose={hideToast} />

      <button type="button" className="gtp-back" onClick={onBack}>
        <ArrowLeft size={14} /> Back to Overview
      </button>

      <PanelHeader
        title={`Team ${teamCode}`}
        subtitle={section || 'Group traceability results'}
        actions={
          <div className="teacher-header-actions">
            <ExportReportButton showToast={showToast} teamCode={teamCode} onExported={endForExport} />
          </div>
        }
      />

      <p className="tm-muted gtp-alignment">
        Overall alignment: <strong>{status === 'ready' ? 'No Gaps Detected' : 'Gap Detected'}</strong>
        {typeof readinessScore === 'number' && <> · Readiness <strong>{readinessScore}%</strong></>}
        {readinessStatus && <> · Backend status <strong>{readinessStatus}</strong></>}
        {typeof findingCount === 'number' && <> · Findings <strong>{findingCount}</strong></>}
        {dismissedCount > 0 && <> · Dismissed <strong>{dismissedCount}</strong></>}
        {lastTraceability && <> · Last reviewed {formatDate(lastTraceability)}</>}
      </p>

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
        issuesEmptyMessage="Run AI Analysis from Traceability Results to detect continuity gaps for this team."
        onReviewIssue={reviewIssue}
        onUndoIssueReview={undoIssueReview}
      />

      <ComponentDetailModal
        component={previewComponent}
        onClose={() => setPreviewComponent(null)}
        onRenamed={(updated) => { setPreviewComponent(updated); reload(); }}
        showToast={showToast}
      />
    </div>
  );
}

export default GroupTraceabilityPage;

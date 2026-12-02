import { useState } from 'react';
import AddComponentDialog from '../../synctrace/components/teacher/mapping/AddComponentDialog';
import ComponentDetailModal from '../../synctrace/components/teacher/ComponentDetailModal';
import ExtractComponentsDialog from '../../synctrace/components/teacher/mapping/ExtractComponentsDialog';
import ExtractSmartGoalsDialog from '../../synctrace/components/teacher/mapping/ExtractSmartGoalsDialog';
import ExtractMenuButton from '../../synctrace/components/teacher/mapping/ExtractMenuButton';
import MappingStageSelector from '../../synctrace/components/teacher/mapping/MappingStageSelector';
import MappingStatusBadge from '../../synctrace/components/teacher/mapping/MappingStatusBadge';
import MappingWorkspace from '../../synctrace/components/teacher/mapping/MappingWorkspace';
import { useStagedTraceability } from '../../synctrace/hooks/useStagedTraceability';
import { useMappingSuggestions } from '../../synctrace/hooks/useMappingSuggestions';
import SuggestionReviewPanel from '../../synctrace/components/teacher/mapping/SuggestionReviewPanel';
import '../../synctrace/pages/teacher/TraceabilityMappingPage.css';

function StudentTraceabilityMapping({ teamCode, showToast, hasEvaluatedDocument = false }) {
  const tm = useStagedTraceability(showToast, teamCode);
  const [suggestionsOpen, setSuggestionsOpen] = useState(false);
  const suggestionState = useMappingSuggestions(teamCode, tm.selectedStage, async () => {}, showToast);
  const [previewComponent, setPreviewComponent] = useState(null);
  const [isExtractGoalsOpen, setIsExtractGoalsOpen] = useState(false);
  const [isExtractComponentsOpen, setIsExtractComponentsOpen] = useState(false);
  const [addComponentDocType, setAddComponentDocType] = useState(null);
  const isBusy = tm.saveState === 'saving' || tm.saveState === 'verifying';
  const isProposalStage = tm.stage.sourceType === 'PROPOSAL';

  return (
    <section className="card student-traceability-card">
      <div className="student-section-heading student-section-heading--mapping">
        <div className="stm-context-row student-stm-context-row">
          <MappingStageSelector stages={tm.stages} selectedStage={tm.selectedStage} onChange={tm.setSelectedStage} locks={tm.stageLocks} disableLocked />
          <MappingStatusBadge status={tm.stageStatus} />
        </div>
        <div className="student-header-actions">
          {hasEvaluatedDocument && (
            <ExtractMenuButton
              className="btn btn--soft student-mapping__extract"
              showGoals={isProposalStage}
              onExtractGoals={() => setIsExtractGoalsOpen(true)}
              onExtractComponents={() => setIsExtractComponentsOpen(true)}
            />
          )}
          <button className="btn btn--primary student-mapping__save" type="button" onClick={tm.saveMapping} disabled={isBusy || !teamCode}>
            {tm.saveState === 'saving' ? 'Saving mapping...' : tm.saveState === 'verifying' ? 'Verifying...' : 'Save Mapping'}
          </button>
          <button className="btn btn--soft" type="button" disabled={isBusy || !teamCode || tm.stageLock.locked || tm.sourceItems.length === 0 || tm.targetItems.length === 0} onClick={() => { setSuggestionsOpen(true); suggestionState.generate().catch(() => {}); }}>
            Suggest Mappings
          </button>
        </div>
      </div>


      {!teamCode ? (
        <div className="student-traceability-locked">
          <h3 className="student-empty__title">No team connected</h3>
                  </div>
      ) : tm.stageLock.locked ? (
        <div className="student-traceability-locked">
          <h3 className="student-empty__title">{tm.stage.label} isn’t available yet</h3>
          <ul className="student-stage-lock__reasons">
            {tm.stageLock.reasons.map((reason) => <li key={reason}>{reason}</li>)}
          </ul>
        </div>
      ) : (
        <MappingWorkspace
          tm={tm}
          onExtractGoalsClick={hasEvaluatedDocument ? () => setIsExtractGoalsOpen(true) : undefined}
          onAddComponentClick={setAddComponentDocType}
          onExtractComponentsClick={hasEvaluatedDocument ? () => setIsExtractComponentsOpen(true) : undefined}
          onPreviewComponentClick={setPreviewComponent}
          onRemoveComponentClick={(docType, id) => tm.removeComponent(docType, id)}
        />
      )}
      {suggestionsOpen && (
        <SuggestionReviewPanel
          suggestions={suggestionState.suggestions}
          sourceItems={tm.sourceItems}
          targetItems={tm.targetItems}
          onDecide={suggestionState.decide}
          onAcceptAll={suggestionState.acceptAll}
          onClose={() => { suggestionState.discard(); setSuggestionsOpen(false); }}
          state={suggestionState.state}
          progress={suggestionState.progress}
          error={suggestionState.error}
          generation={suggestionState.generation}
        />
      )}

      {tm.verification.status !== 'idle' && (
        <div className={`stm-verification-banner stm-verification-banner--${tm.verification.status}`}>
          {tm.verification.message}
        </div>
      )}

      <AddComponentDialog
        isOpen={Boolean(addComponentDocType)}
        onClose={() => setAddComponentDocType(null)}
        docType={addComponentDocType}
        onAdd={(data) => tm.addComponent(addComponentDocType, data)}
      />

      <ComponentDetailModal
        component={previewComponent}
        stage={tm.stage}
        onClose={() => setPreviewComponent(null)}
        showToast={showToast}
        onRenamed={(updated) => {
          setPreviewComponent(updated);
          tm.handleComponentUpdated(updated);
        }}
        extractedTypesOnly
      />

      <ExtractSmartGoalsDialog
        isOpen={isExtractGoalsOpen}
        onClose={() => setIsExtractGoalsOpen(false)}
        teamCode={teamCode}
        extracting={tm.extractingGoals}
        onExtract={tm.extractSmartGoals}
        onSave={tm.saveReviewedGoals}
        reviewBeforeSave
      />

      <ExtractComponentsDialog
        isOpen={isExtractComponentsOpen}
        onClose={() => setIsExtractComponentsOpen(false)}
        teamCode={teamCode}
        stage={tm.stage}
        extracting={tm.extractingComponents}
        progress={tm.extractionProgress}
        onExtract={tm.extractComponents}
      />
    </section>
  );
}

export default StudentTraceabilityMapping;
import { useEffect, useState } from 'react';
import PanelHeader from '../../../components/common/PanelHeader';
import ToastMessage from '../../../components/common/ToastMessage';
import { useToast } from '../../../hooks/useToast';
import TeamSelect from '../../components/common/TeamSelect';
import MappingStageSelector from '../../components/teacher/mapping/MappingStageSelector';
import MappingStatusBadge from '../../components/teacher/mapping/MappingStatusBadge';
import MappingWorkspace from '../../components/teacher/mapping/MappingWorkspace';
import ExtractSmartGoalsDialog from '../../components/teacher/mapping/ExtractSmartGoalsDialog';
import ExtractComponentsDialog from '../../components/teacher/mapping/ExtractComponentsDialog';
import ExtractMenuButton from '../../components/teacher/mapping/ExtractMenuButton';
import AddComponentDialog from '../../components/teacher/mapping/AddComponentDialog';
import ComponentDetailModal from '../../components/teacher/ComponentDetailModal';
import { useSelectedTeam } from '../../hooks/useSelectedTeam';
import { useStagedTraceability } from '../../hooks/useStagedTraceability';
import { useMappingSuggestions } from '../../hooks/useMappingSuggestions';
import SuggestionReviewPanel from '../../components/teacher/mapping/SuggestionReviewPanel';
import './TraceabilityMappingPage.css';

function TraceabilityMappingPage({ focusStep }) {
  const { toast, showToast, hideToast } = useToast();
  const [selectedTeam, setSelectedTeam] = useSelectedTeam();
  const tm = useStagedTraceability(showToast, selectedTeam);
  const [suggestionsOpen, setSuggestionsOpen] = useState(false);
  const suggestionState = useMappingSuggestions(selectedTeam, tm.selectedStage, async () => {}, showToast);

  const [isExtractGoalsOpen, setIsExtractGoalsOpen] = useState(false);
  const [isExtractComponentsOpen, setIsExtractComponentsOpen] = useState(false);
  const [addComponentDocType, setAddComponentDocType] = useState(null);
  const [previewComponent, setPreviewComponent] = useState(null);

  /* eslint-disable react-hooks/set-state-in-effect */
  useEffect(() => {
    if (focusStep === 'goals') setIsExtractGoalsOpen(true);
    if (focusStep === 'library') setIsExtractComponentsOpen(true);
  }, [focusStep]);
  /* eslint-enable react-hooks/set-state-in-effect */

  const isProposalStage = tm.stage.sourceType === 'PROPOSAL';
  const isSaving = tm.saveState === 'saving';
  const isVerifying = tm.saveState === 'verifying';
  const isBusy = isSaving || isVerifying;

  function saveButtonLabel() {
    if (isSaving) return 'Saving mapping…';
    if (isVerifying) return 'Verifying traceability…';
    return 'Save Mapping';
  }

  const missingArtifact = tm.sourceItems.length === 0 || tm.targetItems.length === 0;
  const missingWarning = (() => {
    // A locked stage already explains what's missing; don't also prompt to extract.
    if (!missingArtifact || tm.stageLock.locked) return null;
    if (isProposalStage && tm.sourceItems.length === 0) {
      return tm.isEvaluated('PROPOSAL')
        ? 'No SMART Goals are available yet. Extract them from the evaluated proposal before establishing Proposal → SRS mappings.'
        : null;
    }
    if (tm.sourceItems.length === 0 && tm.precedingStage) {
      const libraryHasComponents = (tm.components[tm.stage.sourceType] || []).length > 0;
      if (libraryHasComponents) {
        return `No ${tm.stage.sourceType} components have been mapped yet in ${tm.precedingStage.label}. Establish those mappings before starting ${tm.stage.label}.`;
      }
    }
    const missingSide = tm.sourceItems.length === 0 ? tm.stage.sourceType : tm.stage.targetType;
    // Only prompt to extract when there's an evaluated document to extract from but nothing extracted yet.
    if (missingSide === 'IMPLEMENTATION' || !tm.isEvaluated(missingSide)) return null;
    if ((tm.components[missingSide] || []).length > 0) return null;
    return `No ${missingSide} components are currently available. Extract or add components before establishing ${tm.stage.label} mappings.`;
  })();

  return (
    <div className="stm-root">
      <ToastMessage toast={toast} onClose={hideToast} />

      <PanelHeader
        title="Traceability Mapping"
        actions={
          <div className="teacher-header-actions">
            <ExtractMenuButton
              showGoals={isProposalStage}
              onExtractGoals={() => setIsExtractGoalsOpen(true)}
              onExtractComponents={() => setIsExtractComponentsOpen(true)}
            />
            <button className="btn btn--primary" disabled={isBusy} onClick={tm.saveMapping}>
              {saveButtonLabel()}
            </button>
            <button className="btn btn--soft" disabled={isBusy || !selectedTeam || missingArtifact} onClick={() => { setSuggestionsOpen(true); suggestionState.generate().catch(() => {}); }}>
              Suggest Mappings
            </button>
          </div>
        }
      />

      <div className="stm-context-row">
        <TeamSelect value={selectedTeam} onChange={setSelectedTeam} />
        <MappingStageSelector stages={tm.stages} selectedStage={tm.selectedStage} onChange={tm.setSelectedStage} locks={tm.stageLocks} />
        <MappingStatusBadge status={tm.stageStatus} />
      </div>


      {selectedTeam && tm.stageLock.locked && (
        <div className="stm-warning-banner">
          <span>Students can’t open {tm.stage.label} yet. {tm.stageLock.reasons.join(' ')}</span>
        </div>
      )}
      {missingWarning && (
        <div className="stm-warning-banner">
          <span>{missingWarning}</span>
        </div>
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

      <MappingWorkspace
        tm={tm}
        onExtractGoalsClick={() => setIsExtractGoalsOpen(true)}
        onExtractComponentsClick={() => setIsExtractComponentsOpen(true)}
        onAddComponentClick={(docType) => setAddComponentDocType(docType)}
        onPreviewComponentClick={setPreviewComponent}
        onRemoveComponentClick={(docType, id) => tm.removeComponent(docType, id)}
      />

      {tm.verification.status !== 'idle' && (
        <div className={`stm-verification-banner stm-verification-banner--${tm.verification.status}`}>
          <span>{tm.verification.message}</span>
        </div>
      )}

      <ExtractSmartGoalsDialog
        isOpen={isExtractGoalsOpen}
        onClose={() => setIsExtractGoalsOpen(false)}
        teamCode={selectedTeam}
        extracting={tm.extractingGoals}
        onExtract={tm.extractSmartGoals}
        onSave={tm.saveReviewedGoals}
        reviewBeforeSave
      />

      <ExtractComponentsDialog
        isOpen={isExtractComponentsOpen}
        onClose={() => setIsExtractComponentsOpen(false)}
        teamCode={selectedTeam}
        stage={tm.stage}
        extracting={tm.extractingComponents}
        progress={tm.extractionProgress}
        onExtract={tm.extractComponents}
      />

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
      />
    </div>
  );
}

export default TraceabilityMappingPage;

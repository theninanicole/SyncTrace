import { DOC_TYPE_LABELS } from '../../../constants';
import SmartGoalPanel from './SmartGoalPanel';
import GoalSourceColumn from './GoalSourceColumn';
import ComponentLibraryColumn from './ComponentLibraryColumn';
import MappingControls from './MappingControls';

function countBy(mappingsForStage, key) {
  const counts = {};
  mappingsForStage.forEach((m) => {
    counts[m[key]] = (counts[m[key]] || 0) + 1;
  });
  return counts;
}

function MappingWorkspace({ tm, onExtractGoalsClick, onExtractComponentsClick, onAddComponentClick, onPreviewComponentClick, onRemoveComponentClick, readOnly = false }) {
  const {
    stage,
    components,
    smartGoalsExtracted,
    smartGoals,
    loadingGoals,
    extractingGoals,
    loadingComponents,
    sourceItems,
    targetItems,
    selectedSourceId,
    selectedTargetIds,
    selectSource,
    selectTarget,
    mappingsForStage,
    componentGroups,
    documentGroups,
    establishMapping,
    removeMapping,
    coverage,
  } = tm;

  const mappedSourceCounts = countBy(mappingsForStage, 'sourceId');
  const mappedTargetCounts = countBy(mappingsForStage, 'targetId');

  const linkedTargetIds = new Set(
    mappingsForStage.filter((m) => m.sourceId === selectedSourceId).map((m) => m.targetId)
  );
  const linkedSourceIds = new Set(
    mappingsForStage.filter((m) => selectedTargetIds.has(m.targetId)).map((m) => m.sourceId)
  );

  const isProposalStage = stage.sourceType === 'PROPOSAL';

  // Offer "Extract Components" only when there is something to extract from: the stage is open,
  // the team has an evaluated document of this type, and nothing has been extracted from it yet.
  // Implementation components come from GitHub ingestion, not from an evaluation.
  const extractFor = (docType) => (
    docType !== 'IMPLEMENTATION'
      && !tm.stageLock?.locked
      && tm.isEvaluated?.(docType)
      && !components?.[docType]?.length
      ? onExtractComponentsClick
      : undefined
  );

  return (
    <div className="stm-workspace">
      <section className="stm-column-wrap">
        {isProposalStage ? (
          <SmartGoalPanel
            heading="SMART Goals (Source · Anchor)"
            smartGoalsExtracted={smartGoalsExtracted}
            smartGoals={smartGoals}
            loading={loadingGoals}
            extracting={extractingGoals}
            selectedId={selectedSourceId}
            linkedIds={linkedSourceIds}
            mappedCounts={mappedSourceCounts}
            onSelect={selectSource}
            onExtractClick={onExtractGoalsClick}
            onAddGoal={tm.addGoal}
            onUpdateGoal={tm.updateGoal}
            onDeleteGoal={tm.deleteGoal}
            readOnly={readOnly}
          />
        ) : tm.goalSource ? (
          <GoalSourceColumn
            heading="SMART Goals (Source)"
            goals={sourceItems}
            loading={loadingGoals || loadingComponents}
            selectedId={selectedSourceId}
            linkedIds={linkedSourceIds}
            mappedCounts={mappedSourceCounts}
            onSelect={selectSource}
            onPreview={onPreviewComponentClick}
            emptyHint={`Extract SMART Goals and finish Proposal → SRS before mapping ${stage.label}.`}
          />
        ) : (
          <ComponentLibraryColumn
            heading={`${DOC_TYPE_LABELS[stage.sourceType]} Components (Source)`}
            docType={stage.sourceType}
            items={sourceItems}
            loading={loadingComponents}
            selectedId={selectedSourceId}
            linkedIds={linkedSourceIds}
            mappedCounts={mappedSourceCounts}
            groupLabelsByItem={componentGroups}
            documentGroupsByItem={documentGroups}
            onSelect={selectSource}
            onAdd={onAddComponentClick && (() => onAddComponentClick(stage.sourceType))}
            onExtract={extractFor(stage.sourceType)}
            onPreview={onPreviewComponentClick}
            onRemove={onRemoveComponentClick && ((id) => onRemoveComponentClick(stage.sourceType, id))}
            emptyHint={`Extract or add ${DOC_TYPE_LABELS[stage.sourceType]} components before establishing ${stage.label} mappings.`}
          />
        )}
      </section>

      <MappingControls
        stage={stage}
        sourceIsGoal={isProposalStage || tm.goalSource}
        sourceItems={sourceItems}
        targetItems={targetItems}
        selectedSourceId={selectedSourceId}
        selectedTargetIds={selectedTargetIds}
        mappingsForStage={mappingsForStage}
        coverage={coverage}
        loading={loadingGoals || loadingComponents}
        onEstablish={establishMapping}
        onRemoveMapping={removeMapping}
        onClearTargets={tm.clearTargetSelection}
      />

      <section className="stm-column-wrap">
        <ComponentLibraryColumn
          heading={`${DOC_TYPE_LABELS[stage.targetType]} Components (Target)`}
          docType={stage.targetType}
          items={targetItems}
          loading={loadingComponents}
          selectedIds={selectedTargetIds}
          linkedIds={linkedTargetIds}
          mappedCounts={mappedTargetCounts}
          groupLabelsByItem={componentGroups}
          documentGroupsByItem={documentGroups}
          onSelect={selectTarget}
          onAdd={onAddComponentClick && (() => onAddComponentClick(stage.targetType))}
          onExtract={extractFor(stage.targetType)}
          onPreview={onPreviewComponentClick}
          onRemove={onRemoveComponentClick && ((id) => onRemoveComponentClick(stage.targetType, id))}
          emptyHint={`No ${DOC_TYPE_LABELS[stage.targetType]} components are currently available. Extract or add components before establishing ${stage.label} mappings.`}
        />
      </section>
    </div>
  );
}

export default MappingWorkspace;

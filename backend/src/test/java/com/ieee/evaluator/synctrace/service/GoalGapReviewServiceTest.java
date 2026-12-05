package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.service.AiProvider;
import com.ieee.evaluator.service.ProgressEmitter;
import com.ieee.evaluator.synctrace.model.ArtifactKind;
import com.ieee.evaluator.synctrace.model.ContinuityFinding.Severity;
import com.ieee.evaluator.synctrace.model.SmartGoal;
import com.ieee.evaluator.synctrace.model.StagedTraceMapping;
import com.ieee.evaluator.synctrace.model.TraceComponent;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.repository.StagedTraceMappingRepository;
import com.ieee.evaluator.synctrace.service.GoalGapReviewService.AiGap;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GapCategory;
import com.ieee.evaluator.synctrace.service.TraceabilityClusterService.GoalCluster;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class GoalGapReviewServiceTest {

    private final StagedTraceMappingRepository stagedRepository = mock(StagedTraceMappingRepository.class);
    private final AiProvider ai = mock(AiProvider.class);
    private GoalGapReviewService service;

    private GoalCluster g1;
    private GoalCluster unmapped;
    private final Set<DocType> reachedSrsSdd = EnumSet.of(DocType.SRS, DocType.SDD);

    @BeforeEach
    void setUp() {
        when(ai.getProviderName()).thenReturn("openai");
        service = new GoalGapReviewService(stagedRepository, mock(ProgressEmitter.class), List.of(ai));

        SmartGoal general = goal(1, "Students submit assignments online");
        SmartGoal specific = goal(2, "Students get a confirmation email");
        specific.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
        specific.setParentGoalId(1L);
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(component(10, DocType.SRS, ArtifactKind.USE_CASE, "UC-09", "Submit Assignment", true)));
        cells.put(DocType.SDD, List.of(component(20, DocType.SDD, ArtifactKind.SEQUENCE, "SD-09", "Submission sequence", false)));
        g1 = new GoalCluster(general, List.of(specific), cells);
        unmapped = new GoalCluster(goal(3, "Teachers publish grades"), List.of(), Map.of());

        StagedTraceMapping link = new StagedTraceMapping();
        link.setStage("SRS_SDD");
        link.setSourceId(10L);
        link.setTargetId(20L);
        when(stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(anyString())).thenReturn(List.of(link));
    }



    @Test
    void anUnusableReplyIsRetriedOnceThenTheGoalCountsAsNotReviewed() throws Exception {
        when(ai.complete(anyString())).thenReturn("I think it's fine.");

        var outcome = service.review("TEAM", List.of(g1), reachedSrsSdd, null);

        assertEquals(Set.of(1L), outcome.failedGoalIds());
        assertNotNull(outcome.failureReason());
        verify(ai, times(2)).complete(anyString());
    }

    @Test
    void anUnavailableAiMarksEveryMappedGoalNotReviewed() throws Exception {
        when(ai.complete(anyString())).thenThrow(new IllegalStateException("OpenAI API key is not configured."));

        var outcome = service.review("TEAM", List.of(g1, unmapped), reachedSrsSdd, null);

        assertEquals(Set.of(1L), outcome.failedGoalIds());
        assertTrue(outcome.failureReason().contains("API key"));
    }


    private static SmartGoal goal(long id, String description) {
        SmartGoal goal = new SmartGoal();
        goal.setId(id);
        goal.setDescription(description);
        goal.setGoalKind(SmartGoal.GoalKind.GENERAL);
        return goal;
    }

    private static TraceComponent component(long id, DocType docType, ArtifactKind kind, String code, String name,
            boolean extracted) {
        TraceComponent component = new TraceComponent();
        component.setId(id);
        component.setDocType(docType);
        component.setArtifactKind(kind);
        component.setCodeName(code);
        component.setName(name);
        component.setContent("Notes about " + name);
        component.setAiExtracted(extracted);
        return component;
    }

    @Test
    void componentsNamedOnlyByTheirTypeAreGeneric() {
        assertTrue(GoalGapReviewService.isGeneric(component(1, DocType.SRS, ArtifactKind.USE_CASE, "UC-04", "Use Case Diagram", true)));
        assertTrue(GoalGapReviewService.isGeneric(component(2, DocType.SRS, ArtifactKind.WIREFRAME, "WF-02", "WF-02 Wireframe", true)));
        assertTrue(GoalGapReviewService.isGeneric(component(3, DocType.SRS, ArtifactKind.ACTIVITY, "AD-01", "Activity Diagram", true)));
        assertFalse(GoalGapReviewService.isGeneric(component(4, DocType.SRS, ArtifactKind.USE_CASE, "UC-09", "Submit Assignment", true)));
        assertFalse(GoalGapReviewService.isGeneric(component(5, DocType.IMPLEMENTATION, ArtifactKind.IMPL_OO, null, "Main.java", false)));
    }


    @Test
    void eachSpecificObjectiveIsCheckedStageByStage() throws Exception {
        // O1 = "Students get a confirmation email" (the only Specific objective of g1).
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","stages":{
                "SRS":{"status":"COVERED","components":["uc-09"],"confidence":0.9,"reason":"UC-09 sends the confirmation."},
                "SDD":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"SD-09 only stores the upload."}}}],
             "unrelated":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(g1), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertEquals(1, gaps.size());
        AiGap omission = gaps.get(0);
        assertEquals(GapCategory.DOWNSTREAM_OMISSION, omission.category());
        assertEquals(DocType.SRS, omission.from());
        assertEquals(DocType.SDD, omission.to());
        assertEquals(List.of("objective:2", "UC-09"), omission.components(), "points at the objective and its SRS component");
        assertTrue(omission.description().contains("Students get a confirmation email"), omission.description());
    }

    @Test
    void eachComponentMustBeCarriedForwardWhateverTheLinks() throws Exception {
        // Two use cases and a wireframe, but the only design is for UC-09: UC-10 and WF-03 break continuity.
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(
            component(10, DocType.SRS, ArtifactKind.USE_CASE, "UC-09", "Submit Assignment", true),
            component(11, DocType.SRS, ArtifactKind.USE_CASE, "UC-10", "Resubmit Assignment", true),
            component(12, DocType.SRS, ArtifactKind.WIREFRAME, "WF-03", "Submission screen", true)));
        cells.put(DocType.SDD, List.of(component(20, DocType.SDD, ArtifactKind.SEQUENCE, "SD-09", "Submission sequence", false)));
        GoalCluster cluster = new GoalCluster(g1.primary(), g1.children(), cells);

        String prompt = service.prompt(cluster, reachedSrsSdd, List.of());
        assertTrue(prompt.contains("C1: UC-09 'Submit Assignment' (SRS use case) → SDD sequence diagram"), prompt);
        // No UI design is mapped (a MISSING_COMPONENT rule finding), so the wireframe has nothing to be checked against.
        assertFalse(prompt.contains("WF-03 'Submission screen' (SRS wireframe) →"), prompt);
        assertFalse(prompt.contains("→ STD"), "STD is not reached");

        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[],"components":[],"contradictions":[],
             "continuity":[
               {"id":"C1","status":"CONTINUED","components":["SD-09"],"confidence":0.9,"reason":"SD-09 shows the submission."},
               {"id":"C2","status":"NOT_CONTINUED","components":[],"confidence":0.85,"reason":"No design shows resubmission."},
               {"id":"C3","status":"NOT_CONTINUED","components":[],"confidence":0.5,"reason":"Unsure."}]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(cluster), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertEquals(1, gaps.size(), "only the confident break is reported");
        AiGap broken = gaps.get(0);
        assertEquals(GapCategory.BROKEN_CONTINUITY, broken.category());
        assertEquals(DocType.SRS, broken.from());
        assertEquals(DocType.SDD, broken.to());
        assertEquals(List.of("UC-10"), broken.components());
        assertTrue(broken.description().startsWith("The use case diagram UC-10 'Resubmit Assignment' isn't carried forward: no sequence diagram covers it."), broken.description());
    }

    @Test
    void anObjectiveTheSrsDoesNotCoverIsAMissingRequirement() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","stages":{"SRS":{"status":"NOT_COVERED","components":[],"confidence":0.85,"reason":"UC-09 is about uploading only."}}}],
             "unrelated":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(g1), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertEquals(List.of(GapCategory.MISSING_REQUIREMENT), gaps.stream().map(AiGap::category).toList());
        assertEquals(List.of("objective:2"), gaps.get(0).components());
    }

    @Test
    void unknownUnsureAndTypeOnlyJudgmentsNeverBecomeFindings() throws Exception {
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(component(10, DocType.SRS, ArtifactKind.USE_CASE, "UC-04", "Use Case Diagram", true)));
        cells.put(DocType.SDD, List.of(component(20, DocType.SDD, ArtifactKind.SEQUENCE, "SD-09", "Submission sequence", false)));
        SmartGoal general = goal(5, "Students submit assignments online");
        SmartGoal a = goal(6, "Upload files");
        a.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
        SmartGoal b = goal(7, "Get a confirmation");
        b.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
        GoalCluster typeOnly = new GoalCluster(general, List.of(a, b), cells);
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","stages":{"SRS":{"status":"NOT_COVERED","components":[],"confidence":0.95,"reason":"guess"}}},
               {"id":"O2","stages":{"SRS":{"status":"UNKNOWN","components":[],"confidence":0.5,"reason":"no detail"}}}],
             "unrelated":[{"component":"UC-04","confidence":0.95,"reason":"guess"},{"component":"SD-09","confidence":0.5,"reason":"unsure"}],
             "contradictions":[{"components":["UC-04","SD-09"],"severity":"HIGH","confidence":0.95,"description":"guess"}]}""");

        var gaps = service.review("TEAM", List.of(typeOnly), reachedSrsSdd, null).gapsByGoal().get(5L);

        // The SRS has only a type-only component, so "NOT_COVERED" can't be judged; UNKNOWN, low
        // confidence and anything resting on UC-04 are dropped too.
        assertEquals(List.of(), gaps);
    }

    @Test
    void transactionNoReadableComponentShowsIsAGapEvenWhenTheReplyIsUnsure() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","stages":{"SRS":{"status":"UNKNOWN","components":[],"confidence":0.5,"reason":"UC-09 only covers the upload."}}}]}""");

        var gaps = service.review("TEAM", List.of(g1), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertEquals(1, gaps.size(), gaps.toString());
        assertEquals(GapCategory.MISSING_REQUIREMENT, gaps.get(0).category());
        assertEquals(List.of("objective:2"), gaps.get(0).components());
    }

    @Test
    void promptSaysReviewingATransactionsResultDoesNotRealizeIt() {
        String prompt = service.prompt(g1, reachedSrsSdd, List.of());

        assertTrue(prompt.contains("only\n                 uses, reviews, edits, approves or displays the RESULT")
            || prompt.contains("RESULT of that transaction afterwards does"), prompt);
    }

    @Test
    void promptListsTheSpecificObjectivesAndOnlyReachedStages() {
        String prompt = service.prompt(g1, reachedSrsSdd, stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM"));

        assertTrue(prompt.contains("Stages the team has reached: PROPOSAL → SRS, SRS → SDD."), prompt);
        assertTrue(prompt.contains("General goal: Students submit assignments online"), prompt);
        assertTrue(prompt.contains("O1: Students get a confirmation email"), prompt);
        assertTrue(prompt.contains("each of these stages: SRS, SDD"), prompt);
        assertTrue(prompt.contains("Notes on the whole diagram this item was extracted from"), prompt);
        assertFalse(prompt.contains("SDD → IMPLEMENTATION"), prompt);
    }

    @Test
    void aTypeNamedDiagramWithRealNotesIsJudged() {
        TraceComponent described = component(30, DocType.SRS, ArtifactKind.USE_CASE, "UC-05", "Use Case Diagram", true);
        described.setContent("The use case diagram shows the Researcher importing the research title, rationale and "
            + "research gaps from CATalyst, with an include relation to validate the imported fields.");
        assertTrue(GoalGapReviewService.hasTypeOnlyName(described));
        assertFalse(GoalGapReviewService.isGeneric(described), "its notes say what it covers");
    }

    @Test
    void aMisalignedComponentIsFlagged() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","stages":{"SRS":{"status":"COVERED","components":["UC-09"],"confidence":0.9,"reason":"ok"},
                                                "SDD":{"status":"UNKNOWN","components":[],"confidence":0.9,"reason":"ok"}}}],
             "components":[
               {"code":"UC-09","alignment":"ALIGNED","serves":["O1"],"confidence":0.9,"reason":"ok"},
               {"code":"SD-09","alignment":"MISALIGNED","serves":[],"confidence":0.9,"reason":"SD-09 designs grade publishing, not submission."}],
             "contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(g1), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertEquals(1, gaps.size());
        assertEquals(GapCategory.UNRELATED_COMPONENT, gaps.get(0).category());
        assertEquals(List.of("SD-09"), gaps.get(0).components());
        assertEquals(DocType.SDD, gaps.get(0).to());
        assertTrue(gaps.get(0).description().contains("grade publishing"), gaps.get(0).description());
    }

    private List<AiGap> misalignedSd09(String sddComponents, double confidence) throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","stages":{"SRS":{"status":"COVERED","components":["UC-09"],"confidence":0.9,"reason":"ok"},
                                                "SDD":{"status":"UNKNOWN","components":%s,"confidence":0.9,"reason":"ok"}}}],
             "components":[
               {"code":"UC-09","alignment":"ALIGNED","serves":["O1"],"confidence":0.9,"reason":"ok"},
               {"code":"SD-09","alignment":"MISALIGNED","serves":[],"confidence":%s,"reason":"SD-09 is about another feature."}],
             "contradictions":[]}""".formatted(sddComponents, confidence));
        return service.review("TEAM", List.of(g1), reachedSrsSdd, null).gapsByGoal().get(1L).stream()
            .filter(g -> g.category() == GapCategory.UNRELATED_COMPONENT).toList();
    }

    @Test
    void aComponentListedForATransactionIsNeverMisaligned() throws Exception {
        assertTrue(misalignedSd09("[\"SD-09\"]", 0.95).isEmpty(), "the reply contradicts itself");
    }

    @Test
    void misalignmentNeedsAHigherConfidence() throws Exception {
        assertTrue(misalignedSd09("[]", 0.75).isEmpty(), "0.75 passes the other findings' bar, not this one");
        assertEquals(1, misalignedSd09("[]", 0.85).size());
    }

    @Test
    void anAiSuggestedLinkShowsTheMatchersReason() {
        StagedTraceMapping link = new StagedTraceMapping();
        link.setId(7L);
        link.setStage("SRS_SDD");
        link.setSourceId(1L);
        link.setSourceKind("GOAL");
        link.setTargetId(20L);
        link.setOrigin(StagedTraceMapping.Origin.AI_ACCEPTED);
        var suggestion = new com.ieee.evaluator.synctrace.model.MappingSuggestion();
        suggestion.setStage("SRS_SDD");
        suggestion.setSourceId(1L);
        suggestion.setTargetComponentId(20L);
        suggestion.setStatus(com.ieee.evaluator.synctrace.model.MappingSuggestion.Status.ACCEPTED);
        suggestion.setReason("The sequence shows the submission upload the goal describes.");
        var suggestions = mock(com.ieee.evaluator.synctrace.repository.MappingSuggestionRepository.class);
        when(suggestions.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM")).thenReturn(List.of(suggestion));
        service.setSuggestionRepository(suggestions);

        var reasons = service.suggestionReasons("TEAM", List.of(link));
        assertEquals(Map.of(7L, "The sequence shows the submission upload the goal describes."), reasons);
        String prompt = service.prompt(g1, reachedSrsSdd, List.of(link), reasons);
        assertTrue(prompt.contains("SMART Goal → SD-09 (AI-suggested: <text>The sequence shows the submission upload"), prompt);

        // A link the students made by hand has no note.
        link.setOrigin(StagedTraceMapping.Origin.MANUAL);
        assertTrue(service.suggestionReasons("TEAM", List.of(link)).isEmpty());
    }

    @Test
    void diagramImagesAreSentLabeledWithTheirComponent() throws Exception {
        TraceComponent withImage = component(40, DocType.SRS, ArtifactKind.USE_CASE, "UC-04", "Use Case Diagram", true);
        withImage.setImageData("A".repeat(200));
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(withImage));
        GoalCluster pictured = new GoalCluster(goal(8, "Students submit assignments online"), List.of(), cells);
        when(ai.completeWithImages(anyString(), any(), any())).thenReturn(
            "{\"objectives\":[{\"id\":\"O1\",\"stages\":{}}],\"components\":[],\"contradictions\":[]}");

        service.review("TEAM", List.of(pictured), reachedSrsSdd, null);

        org.mockito.ArgumentCaptor<List<String>> labels = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(ai).completeWithImages(anyString(), eq(List.of("A".repeat(200))), labels.capture());
        assertEquals(List.of("Diagram image of UC-04 (SRS):"), labels.getValue());
        assertFalse(GoalGapReviewService.isGeneric(withImage), "a component with its diagram can be judged");
        verify(ai, never()).complete(anyString());
    }

    // ── Reuse of unchanged reviews ──────────────────────────────────────────

    private static final String SDD_OMISSION_REPLY = """
        {"objectives":[{"id":"O1","stages":{
            "SRS":{"status":"COVERED","components":["UC-09"],"confidence":0.9,"reason":"UC-09 sends the confirmation."},
            "SDD":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"SD-09 only stores the upload."}}}],
         "components":[],"contradictions":[]}""";

    /** A snapshot repository backed by a list, like the real table. */
    private List<com.ieee.evaluator.synctrace.model.GoalReviewSnapshot> useSnapshotStore() {
        List<com.ieee.evaluator.synctrace.model.GoalReviewSnapshot> store = new ArrayList<>();
        var repository = mock(com.ieee.evaluator.synctrace.repository.GoalReviewSnapshotRepository.class);
        when(repository.findByTeamCodeIgnoreCase(anyString())).thenAnswer(inv -> List.copyOf(store));
        when(repository.save(any())).thenAnswer(inv -> {
            var snapshot = (com.ieee.evaluator.synctrace.model.GoalReviewSnapshot) inv.getArgument(0);
            if (!store.contains(snapshot)) store.add(snapshot);
            return snapshot;
        });
        service.setSnapshotRepository(repository);
        return store;
    }

    @Test
    void anUnchangedGoalKeepsItsReviewWithoutAskingTheAiAgain() throws Exception {
        useSnapshotStore();
        when(ai.complete(anyString())).thenReturn(SDD_OMISSION_REPLY);

        List<AiGap> first = service.review("TEAM", List.of(g1), reachedSrsSdd, null).gapsByGoal().get(1L);
        // A different answer would come back if the AI were asked again.
        when(ai.complete(anyString())).thenReturn("{\"objectives\":[],\"components\":[],\"contradictions\":[]}");
        var second = service.review("TEAM", List.of(g1), reachedSrsSdd, null);

        assertEquals(first, second.gapsByGoal().get(1L));
        assertTrue(second.failedGoalIds().isEmpty());
        verify(ai, times(1)).complete(anyString());
    }

    @Test
    void aChangedComponentIsReviewedAgain() throws Exception {
        useSnapshotStore();
        when(ai.complete(anyString())).thenReturn(SDD_OMISSION_REPLY);
        service.review("TEAM", List.of(g1), reachedSrsSdd, null);

        g1.components(DocType.SDD).get(0).setContent("Sequence diagram: student submits and the system emails a confirmation.");
        when(ai.complete(anyString())).thenReturn("{\"objectives\":[{\"id\":\"O1\",\"stages\":{}}],\"components\":[],\"contradictions\":[]}");
        var second = service.review("TEAM", List.of(g1), reachedSrsSdd, null);

        assertEquals(List.of(), second.gapsByGoal().get(1L));
        verify(ai, times(2)).complete(anyString());
    }

    @Test
    void aFailedReviewIsNotSavedSoTheNextRunTriesAgain() throws Exception {
        var store = useSnapshotStore();
        when(ai.complete(anyString())).thenThrow(new IllegalStateException("timeout"));
        service.review("TEAM", List.of(g1), reachedSrsSdd, null);
        assertTrue(store.isEmpty());

        doReturn(SDD_OMISSION_REPLY).when(ai).complete(anyString());
        var second = service.review("TEAM", List.of(g1), reachedSrsSdd, null);

        assertTrue(second.failedGoalIds().isEmpty());
        assertEquals(1, second.gapsByGoal().get(1L).size());
    }

    // ── Wrongly mapped components ───────────────────────────────────────────

    @Test
    void aUseCaseAboutAnotherFeatureIsFlaggedAsWronglyMapped() throws Exception {
        SmartGoal general = goal(30, "Detect continuity gaps between project documents");
        SmartGoal specific = goal(31, "Show each goal's continuity analysis status in the traceability matrix");
        specific.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
        specific.setParentGoalId(30L);
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(
            component(301, DocType.SRS, ArtifactKind.USE_CASE, "UC-02", "Run Continuity Analysis", false),
            component(302, DocType.SRS, ArtifactKind.USE_CASE, "UC-07", "Export Reports", false)));
        GoalCluster cluster = new GoalCluster(general, List.of(specific), cells);
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","stages":{"SRS":{"status":"COVERED","components":["UC-02"],"confidence":0.9,"reason":"ok"}}}],
             "components":[
               {"code":"UC-02","feature":"running the continuity analysis","alignment":"ALIGNED","serves":["O1"],"confidence":0.9,"reason":"ok"},
               {"code":"UC-07","feature":"exporting reports","alignment":"MISALIGNED","serves":[],"confidence":0.85,"reason":"Exporting reports is not part of continuity analysis."}],
             "contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(cluster), EnumSet.of(DocType.SRS), null).gapsByGoal().get(30L);

        assertEquals(1, gaps.size());
        AiGap gap = gaps.get(0);
        assertEquals(GapCategory.UNRELATED_COMPONENT, gap.category());
        assertEquals(List.of("UC-07"), gap.components());
        assertEquals(DocType.PROPOSAL, gap.from());
        assertEquals(DocType.SRS, gap.to());
        assertTrue(gap.description().contains("exporting reports"), gap.description());
        assertTrue(gap.description().contains("wrong goal"), gap.description());
    }

    @Test
    void thePromptAsksForEachComponentsFeatureAndNoLongerAssumesMappingsAreRight() {
        String prompt = service.prompt(g1, reachedSrsSdd, List.of());

        assertTrue(prompt.contains("WRONGLY MAPPED COMPONENTS"));
        assertTrue(prompt.contains("\"feature\""));
        assertTrue(prompt.contains("General goal and every Specific objective"));
        assertFalse(prompt.contains("mapped each component on purpose"));
    }

    @Test
    void anUnclearComponentIsNotFlagged() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[],
             "components":[{"code":"SD-09","feature":"","alignment":"UNKNOWN","serves":[],"confidence":0.9,"reason":"unclear"}],
             "contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(g1), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertTrue(gaps.isEmpty());
    }

    // ── Objective (transaction) coverage ────────────────────────────────────

    private GoalCluster twoObjectiveGoal() {
        SmartGoal general = goal(40, "Students submit assignments online");
        SmartGoal submit = goal(41, "Students upload their assignment files");
        submit.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
        submit.setParentGoalId(40L);
        SmartGoal confirm = goal(42, "Students get a confirmation email");
        confirm.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
        confirm.setParentGoalId(40L);
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(component(401, DocType.SRS, ArtifactKind.USE_CASE, "UC-01", "Upload Assignment", false)));
        cells.put(DocType.SDD, List.of(component(402, DocType.SDD, ArtifactKind.SEQUENCE, "SD-01", "Upload sequence", false)));
        return new GoalCluster(general, List.of(submit, confirm), cells);
    }

    @Test
    void anObjectiveWithoutItsOwnTransactionIsAMissingRequirement() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","transaction":"student uploads assignment files","stages":{
                  "SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"UC-01 is the upload."},
                  "SDD":{"status":"COVERED","components":["SD-01"],"confidence":0.9,"reason":"SD-01 designs it."}}},
               {"id":"O2","transaction":"system emails a confirmation","stages":{
                  "SRS":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"UC-01 only uploads; nothing sends an email."}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(twoObjectiveGoal()), reachedSrsSdd, null).gapsByGoal().get(40L);

        assertEquals(1, gaps.size());
        assertEquals(GapCategory.MISSING_REQUIREMENT, gaps.get(0).category());
        assertEquals(List.of("objective:42"), gaps.get(0).components());
        assertTrue(gaps.get(0).description().contains("System emails a confirmation"), gaps.get(0).description());
    }

    @Test
    void aReplyThatSkipsAnObjectiveIsAskedAgain() throws Exception {
        when(ai.complete(anyString())).thenReturn(
            """
            {"objectives":[{"id":"O1","stages":{"SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"}}}],
             "components":[],"contradictions":[]}""",
            """
            {"objectives":[
               {"id":"O1","stages":{"SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"}}},
               {"id":"O2","transaction":"system emails a confirmation","stages":{"SRS":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"no email"}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(twoObjectiveGoal()), reachedSrsSdd, null).gapsByGoal().get(40L);

        verify(ai, times(2)).complete(anyString());
        assertEquals(List.of(GapCategory.MISSING_REQUIREMENT), gaps.stream().map(AiGap::category).toList());
        org.mockito.ArgumentCaptor<String> prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(ai, times(2)).complete(prompts.capture());
        assertTrue(prompts.getAllValues().get(1).contains("O2 were not assessed"));
    }

    @Test
    void anEmptyStageIsNotRepeatedPerObjective() throws Exception {
        GoalCluster cluster = twoObjectiveGoal();
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(cluster.componentsByDocType());
        cells.remove(DocType.SDD);
        GoalCluster noDesign = new GoalCluster(cluster.primary(), cluster.children(), cells);
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","stages":{"SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"},
                                    "SDD":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"no design"}}},
               {"id":"O2","stages":{"SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"},
                                    "SDD":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"no design"}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(noDesign), reachedSrsSdd, null).gapsByGoal().get(40L);

        assertTrue(gaps.isEmpty(), () -> "MISSING_STAGE already reports the empty SDD: " + gaps);
    }

    @Test
    void thePromptAsksForEveryObjectivesTransaction() {
        String prompt = service.prompt(twoObjectiveGoal(), reachedSrsSdd, List.of());

        assertTrue(prompt.contains("OBJECTIVE COVERAGE"));
        assertTrue(prompt.contains("O1: Students upload their assignment files"));
        assertTrue(prompt.contains("O2: Students get a confirmation email"));
        assertTrue(prompt.contains("\"transaction\""));
        assertFalse(prompt.contains("When in doubt, use UNKNOWN"));
    }

    // ── Wording: "this SMART goal", never objectives ────────────────────────

    @Test
    void findingsSayThisSmartGoalAndNeverMentionObjectives() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","transaction":"student uploads assignment files","stages":{
                  "SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"},
                  "SDD":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"SD-01 is about O2, not the Specific objective O1."}}},
               {"id":"O2","transaction":"system emails a confirmation","stages":{
                  "SRS":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"No use case serves objective O2."}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(twoObjectiveGoal()), reachedSrsSdd, null).gapsByGoal().get(40L);

        assertEquals(2, gaps.size());
        for (AiGap gap : gaps) {
            assertTrue(gap.description().contains("this SMART goal") || gap.description().startsWith("This SMART goal"),
                gap.description());
            assertFalse(gap.description().toLowerCase().contains("objective"), gap.description());
            assertFalse(gap.description().matches(".*\\bO\\d\\b.*"), gap.description());
        }
        assertTrue(gaps.stream().anyMatch(g -> g.description().startsWith(
            "This SMART goal has no use case diagram for \"System emails a confirmation\".")));
    }

    @Test
    void objectiveTermsAreReplacedWithThisSmartGoal() {
        assertEquals("Nothing in the SDD serves this SMART goal.",
            GoalGapReviewService.withoutObjectiveTerms("Nothing in the SDD serves the Specific objective O2."));
        assertEquals("UC-01 covers this SMART goal.",
            GoalGapReviewService.withoutObjectiveTerms("UC-01 covers O1 and O2."));
    }

    // ── Only the reached stages ─────────────────────────────────────────────

    @Test
    void reasonsNeverTalkAboutStagesNotReachedYet() throws Exception {
        SmartGoal general = goal(30, "Detect continuity gaps between project documents");
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(
            component(302, DocType.SRS, ArtifactKind.USE_CASE, "UC-07", "Export Reports", false)));
        GoalCluster cluster = new GoalCluster(general, List.of(), cells);
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","stages":{"SRS":{"status":"NOT_COVERED","components":[],"confidence":0.9,
               "reason":"UC-07 only exports reports. There is also no SDD design or source code for the analysis yet."}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(cluster), EnumSet.of(DocType.SRS), null).gapsByGoal().get(30L);

        assertEquals(1, gaps.size());
        String text = gaps.get(0).description();
        assertTrue(text.contains("UC-07 only exports reports."), text);
        assertFalse(text.contains("SDD"), text);
        assertFalse(text.contains("source code"), text);
    }

    @Test
    void thePromptOnlyDescribesTheReachedStages() {
        String prompt = service.prompt(g1, EnumSet.of(DocType.SRS), stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM"));

        assertFalse(prompt.contains("in the SDD, a design of it"), prompt);
        assertFalse(prompt.contains("in code, a file that implements it"), prompt);
        assertTrue(prompt.contains("never mention, expect or suggest documents of a stage that is not listed (SDD, STD, SPMP, source code)"), prompt);
    }

    @Test
    void sentencesAboutUnreachedStagesAreDropped() {
        assertEquals("UC-01 covers the upload.", GoalGapReviewService.withoutUnreachedStages(
            "UC-01 covers the upload. An SDD sequence diagram should follow.", EnumSet.of(DocType.SRS)));
        assertEquals("UC-01 covers the upload. An SDD sequence diagram should follow.", GoalGapReviewService.withoutUnreachedStages(
            "UC-01 covers the upload. An SDD sequence diagram should follow.", EnumSet.of(DocType.SRS, DocType.SDD)));
    }

    @Test
    void findingsNameComponentsByTheirKind() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","transaction":"student uploads assignment files","stages":{
                  "SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"},
                  "SDD":{"status":"NOT_COVERED","components":[],"confidence":0.9,"reason":"SD-01 only shows login."}}},
               {"id":"O2","transaction":"system emails a confirmation","stages":{
                  "SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"},
                  "SDD":{"status":"COVERED","components":["SD-01"],"confidence":0.9,"reason":"ok"}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(twoObjectiveGoal()), reachedSrsSdd, null).gapsByGoal().get(40L);

        String text = gaps.stream().filter(g -> g.category().equals(GapCategory.DOWNSTREAM_OMISSION)).findFirst().orElseThrow().description();
        assertTrue(text.contains("but no UI design, class diagram, sequence diagram or ERD/data design covers it."), text);
        assertFalse(text.contains("SRS"), text);
        assertFalse(text.contains("SDD design"), text);
    }

    // ── Each transaction needs its own use case diagram, activity diagram and wireframe ─────

    private GoalCluster mappingGoal() {
        SmartGoal general = goal(50, "Establish traceability relationships between goals and components");
        SmartGoal staged = goal(51, "Staged Mapping: one shared mapping workspace per team");
        SmartGoal suggested = goal(52, "AI-Suggested Mappings: suggested links users accept, edit or reject");
        for (SmartGoal g : List.of(staged, suggested)) {
            g.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
            g.setParentGoalId(50L);
        }
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(
            component(501, DocType.SRS, ArtifactKind.USE_CASE, "UC-05", "Select Mapping Stage", false),
            component(502, DocType.SRS, ArtifactKind.ACTIVITY, "AD-05", "Map a stage", false),
            component(503, DocType.SRS, ArtifactKind.WIREFRAME, "WF-05", "Mapping workspace", false),
            component(504, DocType.SRS, ArtifactKind.ACTIVITY, "AD-06", "Suggest mappings", false),
            component(505, DocType.SRS, ArtifactKind.WIREFRAME, "WF-06", "Suggested mappings dialog", false)));
        return new GoalCluster(general, List.of(staged, suggested), cells);
    }

    @Test
    void aTransactionWithoutItsOwnUseCaseDiagramIsFlagged() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","transaction":"user maps a stage","stages":{
                  "SRS":{"status":"COVERED","components":["UC-05","AD-05","WF-05"],"confidence":0.9,"reason":"ok"}}},
               {"id":"O2","transaction":"user reviews AI-suggested mappings","stages":{
                  "SRS":{"status":"COVERED","components":["AD-06","WF-06"],"confidence":0.9,"reason":"ok"}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(mappingGoal()), EnumSet.of(DocType.SRS), null).gapsByGoal().get(50L);

        assertEquals(1, gaps.size(), gaps.toString());
        AiGap gap = gaps.get(0);
        assertEquals(GapCategory.MISSING_REQUIREMENT, gap.category());
        assertEquals(List.of("objective:52:USE_CASE", "AD-06", "WF-06"), gap.components());
        assertTrue(gap.description().startsWith(
            "This SMART goal has no use case diagram for \"User reviews AI-suggested mappings\". The mapped use case diagram (UC-05) shows other features."),
            gap.description());
    }

    @Test
    void componentsJudgedToServeATransactionCountForIt() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","transaction":"user maps a stage","stages":{
                  "SRS":{"status":"COVERED","components":["UC-05","AD-05","WF-05"],"confidence":0.9,"reason":"ok"}}},
               {"id":"O2","transaction":"user reviews AI-suggested mappings","stages":{
                  "SRS":{"status":"COVERED","components":["AD-06"],"confidence":0.9,"reason":"ok"}}}],
             "components":[
               {"code":"UC-05","feature":"mapping","alignment":"ALIGNED","serves":["O1","O2"],"confidence":0.9,"reason":"ok"},
               {"code":"WF-06","feature":"suggestions","alignment":"ALIGNED","serves":["O2"],"confidence":0.9,"reason":"ok"}],
             "contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(mappingGoal()), EnumSet.of(DocType.SRS), null).gapsByGoal().get(50L);

        assertEquals(List.of(), gaps);
    }

    @Test
    void coveredWithoutNamingAnyComponentIsAMissingRequirement() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","transaction":"user maps a stage","stages":{
                  "SRS":{"status":"COVERED","components":["UC-05","AD-05","WF-05"],"confidence":0.9,"reason":"ok"}}},
               {"id":"O2","transaction":"user reviews AI-suggested mappings","stages":{
                  "SRS":{"status":"COVERED","components":[],"confidence":0.9,"reason":"ok"}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(mappingGoal()), EnumSet.of(DocType.SRS), null).gapsByGoal().get(50L);

        assertEquals(1, gaps.size(), gaps.toString());
        assertTrue(gaps.get(0).description().startsWith(
            "This SMART goal has no use case diagram for \"User reviews AI-suggested mappings\"."), gaps.get(0).description());
        assertEquals(List.of("objective:52"), gaps.get(0).components());
    }

    // ── Contradictions are about one transaction ───────────────────────────

    private static final String MAPPING_OBJECTIVES = """
        "objectives":[
           {"id":"O1","transaction":"user maps a stage","stages":{
              "SRS":{"status":"COVERED","components":["UC-05","AD-05","WF-05"],"confidence":0.9,"reason":"ok"}}},
           {"id":"O2","transaction":"user reviews AI-suggested mappings","stages":{
              "SRS":{"status":"COVERED","components":["UC-05","AD-06","WF-06"],"confidence":0.9,"reason":"ok"}}}]""";

    @Test
    void componentsOfDifferentTransactionsAreNotAContradiction() throws Exception {
        when(ai.complete(anyString())).thenReturn("{" + MAPPING_OBJECTIVES + """
            ,"components":[],
             "contradictions":[{"components":["AD-06","WF-05"],"transaction":"user reviews AI-suggested mappings",
               "severity":"LOW","confidence":0.9,"description":"WF-05 does not show the score that AD-06 requires."}]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(mappingGoal()), EnumSet.of(DocType.SRS), null).gapsByGoal().get(50L);

        assertEquals(List.of(), gaps);
    }

    @Test
    void aContradictionWithoutASharedTransactionIsDropped() throws Exception {
        when(ai.complete(anyString())).thenReturn("{" + MAPPING_OBJECTIVES + """
            ,"components":[],
             "contradictions":[{"components":["AD-06","WF-06"],"severity":"HIGH","confidence":0.9,
               "description":"AD-06 and WF-06 differ."}]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(mappingGoal()), EnumSet.of(DocType.SRS), null).gapsByGoal().get(50L);

        assertEquals(List.of(), gaps);
    }

    @Test
    void aRealContradictionInOneTransactionIsKept() throws Exception {
        when(ai.complete(anyString())).thenReturn("{" + MAPPING_OBJECTIVES + """
            ,"components":[],
             "contradictions":[{"components":["AD-06","WF-06"],"transaction":"user reviews AI-suggested mappings",
               "severity":"MEDIUM","confidence":0.9,
               "description":"AD-06 saves accepted suggestions at once, while WF-06 requires a Save click first."}]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(mappingGoal()), EnumSet.of(DocType.SRS), null).gapsByGoal().get(50L);

        assertEquals(1, gaps.size(), gaps.toString());
        assertEquals(GapCategory.CONTRADICTION, gaps.get(0).category());
        assertEquals(List.of("AD-06", "WF-06"), gaps.get(0).components());
    }

    @Test
    void thePromptSaysDifferentTransactionsAreNotContradictions() {
        String prompt = service.prompt(g1, reachedSrsSdd, stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM"));

        assertTrue(prompt.contains("components about different transactions or workflows, even within the same SMART goal"), prompt);
        assertTrue(prompt.contains("\"transaction\":\"<the one transaction both show>\""), prompt);
    }

    // ── Each transaction needs its own sequence diagram and UI design ──────

    @Test
    void aTransactionWithoutItsOwnUiDesignIsFlagged() throws Exception {
        SmartGoal general = goal(60, "Students submit assignments online");
        SmartGoal upload = goal(61, "Students upload assignment files");
        SmartGoal email = goal(62, "Students get a confirmation email");
        for (SmartGoal g : List.of(upload, email)) {
            g.setGoalKind(SmartGoal.GoalKind.SPECIFIC);
            g.setParentGoalId(60L);
        }
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(component(601, DocType.SRS, ArtifactKind.USE_CASE, "UC-01", "Submit Assignment", false)));
        cells.put(DocType.SDD, List.of(
            component(611, DocType.SDD, ArtifactKind.SEQUENCE, "SD-01", "Upload sequence", false),
            component(612, DocType.SDD, ArtifactKind.UI, "UI-01", "Upload screen", false),
            component(613, DocType.SDD, ArtifactKind.SEQUENCE, "SD-02", "Email sequence", false)));
        GoalCluster cluster = new GoalCluster(general, List.of(upload, email), cells);
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[
               {"id":"O1","transaction":"student uploads files","stages":{
                  "SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"},
                  "SDD":{"status":"COVERED","components":["SD-01","UI-01"],"confidence":0.9,"reason":"ok"}}},
               {"id":"O2","transaction":"system emails a confirmation","stages":{
                  "SRS":{"status":"COVERED","components":["UC-01"],"confidence":0.9,"reason":"ok"},
                  "SDD":{"status":"COVERED","components":["SD-02"],"confidence":0.9,"reason":"ok"}}}],
             "components":[],"contradictions":[]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(cluster), reachedSrsSdd, null).gapsByGoal().get(60L);

        assertEquals(1, gaps.size(), gaps.toString());
        AiGap gap = gaps.get(0);
        assertEquals(GapCategory.DOWNSTREAM_OMISSION, gap.category());
        assertEquals(List.of("objective:62:UI", "SD-02"), gap.components());
        assertTrue(gap.description().startsWith(
            "This SMART goal has no UI design for \"System emails a confirmation\". The mapped UI design (UI-01) shows other features."),
            gap.description());
    }

    @Test
    void thePromptAsksForEachTransactionsOwnDesignsOnlyOnceTheSddIsStarted() {
        var chain = stagedRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc("TEAM");
        assertTrue(service.prompt(g1, reachedSrsSdd, chain).contains("its OWN sequence diagram and UI design"));
        assertFalse(service.prompt(g1, EnumSet.of(DocType.SRS), chain).contains("its OWN sequence diagram and UI design"));
    }

    // ── SRS → SDD continuity by kind ───────────────────────────────────────

    private GoalCluster screenGoal() {
        Map<DocType, List<TraceComponent>> cells = new EnumMap<>(DocType.class);
        cells.put(DocType.SRS, List.of(
            component(70, DocType.SRS, ArtifactKind.USE_CASE, "UC-09", "Submit Assignment", false),
            component(71, DocType.SRS, ArtifactKind.WIREFRAME, "WF-03", "Submission screen", false)));
        cells.put(DocType.SDD, List.of(
            component(80, DocType.SDD, ArtifactKind.SEQUENCE, "SD-09", "Submission sequence", false),
            component(81, DocType.SDD, ArtifactKind.UI, "UI-01", "Login screen", false)));
        return new GoalCluster(g1.primary(), g1.children(), cells);
    }

    @Test
    void aWireframeIsCarriedForwardOnlyByAUiDesign() throws Exception {
        String prompt = service.prompt(screenGoal(), reachedSrsSdd, List.of());
        assertTrue(prompt.contains("C2: WF-03 'Submission screen' (SRS wireframe) → SDD UI design"), prompt);

        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[],"components":[],"contradictions":[],
             "continuity":[
               {"id":"C1","status":"CONTINUED","components":["SD-09"],"confidence":0.9,"reason":"ok"},
               {"id":"C2","status":"CONTINUED","components":["SD-09"],"confidence":0.9,"reason":"SD-09 shows the submit step."}]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(screenGoal()), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertEquals(1, gaps.size(), gaps.toString());
        assertEquals(GapCategory.BROKEN_CONTINUITY, gaps.get(0).category());
        assertEquals(List.of("WF-03"), gaps.get(0).components());
        assertTrue(gaps.get(0).description().startsWith(
            "The wireframe WF-03 'Submission screen' isn't carried forward: no UI design covers it. Only the sequence diagram SD-09"),
            gaps.get(0).description());
    }

    @Test
    void aTransactionMissingItsUiDesignIsNotReportedTwice() throws Exception {
        when(ai.complete(anyString())).thenReturn("""
            {"objectives":[{"id":"O1","transaction":"student submits an assignment","stages":{
                "SRS":{"status":"COVERED","components":["UC-09","WF-03"],"confidence":0.9,"reason":"ok"},
                "SDD":{"status":"COVERED","components":["SD-09"],"confidence":0.9,"reason":"ok"}}}],
             "components":[],"contradictions":[],
             "continuity":[
               {"id":"C1","status":"CONTINUED","components":["SD-09"],"confidence":0.9,"reason":"ok"},
               {"id":"C2","status":"NOT_CONTINUED","components":[],"confidence":0.9,"reason":"UI-01 is the login screen."}]}""");

        List<AiGap> gaps = service.review("TEAM", List.of(screenGoal()), reachedSrsSdd, null).gapsByGoal().get(1L);

        assertEquals(1, gaps.size(), gaps.toString());
        assertEquals(GapCategory.DOWNSTREAM_OMISSION, gaps.get(0).category());
        assertTrue(gaps.get(0).description().startsWith("This SMART goal has no UI design for"), gaps.get(0).description());
    }

    @Test
    void onlyTheFirstSentenceOfTheReasonIsAdded() {
        assertEquals("UC-06 is about rubric weights.", GoalGapReviewService.firstSentence(
            "UC-06 is about rubric weights. It is a different workflow from this SMART goal."));
        assertEquals("Shows v2.1 of the flow.", GoalGapReviewService.firstSentence("Shows v2.1 of the flow."));
    }
}

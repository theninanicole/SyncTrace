package com.ieee.evaluator.synctrace.service;

import com.ieee.evaluator.synctrace.model.ArtifactKind;
import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.ContinuityFinding.Severity;
import com.ieee.evaluator.synctrace.model.GoalComponentMapping;
import com.ieee.evaluator.synctrace.model.SmartGoal;
import com.ieee.evaluator.synctrace.model.TraceComponent;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import com.ieee.evaluator.synctrace.repository.GoalComponentMappingRepository;
import com.ieee.evaluator.synctrace.repository.SmartGoalRepository;
import com.ieee.evaluator.synctrace.repository.TraceComponentRepository;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Single source of truth for "what does this team's traceability matrix contain".
 *
 * <p>The Results matrix renders one row per goal <em>cluster</em> (a GENERAL objective plus its
 * SPECIFIC children, or an orphan SPECIFIC goal) and unions the components mapped to any member.
 * Gap detection and readiness scoring previously evaluated each goal individually and used a
 * stricter team-ownership rule, so they disagreed with what the matrix showed (e.g. a row with
 * UC-01 visible being reported as "no SRS component"). Everything that judges traceability now
 * goes through this class so the matrix, the pass/fail status and the readiness score all agree,
 * and results are deterministic for the same data.
 */
@Service
public class TraceabilityClusterService {

    /** Downstream doc types in matrix order, each with the upstream stage it is traced from. */
    private static final Map<DocType, DocType> UPSTREAM_OF = new LinkedHashMap<>();
    static {
        UPSTREAM_OF.put(DocType.SRS, DocType.PROPOSAL);
        UPSTREAM_OF.put(DocType.SDD, DocType.SRS);
        UPSTREAM_OF.put(DocType.SPMP, DocType.SRS);
        UPSTREAM_OF.put(DocType.STD, DocType.SRS);
        UPSTREAM_OF.put(DocType.IMPLEMENTATION, DocType.SDD);
    }

    public static final List<DocType> MATRIX_DOC_TYPES = List.copyOf(UPSTREAM_OF.keySet());

    /** SRS artifacts every mapped goal needs, with the label used in findings. */
    private static final Map<ArtifactKind, String> REQUIRED_SRS_KINDS = new LinkedHashMap<>();
    static {
        REQUIRED_SRS_KINDS.put(ArtifactKind.USE_CASE, "use case diagram");
        REQUIRED_SRS_KINDS.put(ArtifactKind.ACTIVITY, "activity diagram");
        REQUIRED_SRS_KINDS.put(ArtifactKind.WIREFRAME, "wireframe");
    }

    /** SDD artifacts every goal needs once the team has started its SDD. */
    private static final List<ArtifactKind> REQUIRED_SDD_KINDS = List.of(
        ArtifactKind.UI, ArtifactKind.CLASS, ArtifactKind.SEQUENCE, ArtifactKind.DATA_MODEL);

    /**
     * The component kinds a goal needs in a stage before that stage counts as covered for it:
     * use case, activity diagram and wireframe in the SRS; UI design, class diagram, sequence
     * diagram and ERD/data design in the SDD. Other stages need any mapped component (empty set).
     */
    public static Set<ArtifactKind> requiredKinds(DocType docType) {
        if (docType == DocType.SRS) return EnumSet.copyOf(REQUIRED_SRS_KINDS.keySet());
        if (docType == DocType.SDD) return EnumSet.copyOf(REQUIRED_SDD_KINDS);
        return EnumSet.noneOf(ArtifactKind.class);
    }

    /**
     * True when the goal has every component it needs in this stage ({@link #requiredKinds}):
     * a stage with a component of each required kind, or, where no kind is required, any
     * mapped component. A goal is fully covered only when this holds for every stage reached.
     */
    public static boolean stageComplete(GoalCluster cluster, DocType docType) {
        List<TraceComponent> components = cluster.components(docType);
        if (components.isEmpty()) return false;
        Set<ArtifactKind> present = EnumSet.noneOf(ArtifactKind.class);
        components.forEach(component -> {
            if (component.getArtifactKind() != null) present.add(component.getArtifactKind());
        });
        return present.containsAll(requiredKinds(docType));
    }

    /**
     * Stages where the analysis found that the goal's components don't realize it: every open
     * (not dismissed) AI gap of the goal — a missing requirement, contradiction, downstream
     * omission, implementation gap, unrelated component or broken continuity — marks its target
     * stage. A goal whose AI review didn't finish (REVIEW_INCOMPLETE) has every stage unconfirmed.
     *
     * @param openFindings the team's current findings, dismissed ones already left out
     */
    public static Set<DocType> unrealizedStages(GoalCluster cluster, Collection<ContinuityFinding> openFindings) {
        Set<DocType> stages = EnumSet.noneOf(DocType.class);
        if (openFindings == null || openFindings.isEmpty()) return stages;
        Set<Long> members = new HashSet<>(cluster.memberGoalIds());
        for (ContinuityFinding finding : openFindings) {
            if (finding.getGoalId() == null || !members.contains(finding.getGoalId())) continue;
            // An uncategorized finding names no stage (and Set.of rejects contains(null)).
            if (finding.getCategory() == null) continue;
            if (GapCategory.REVIEW_INCOMPLETE.equals(finding.getCategory())) {
                stages.addAll(MATRIX_DOC_TYPES);
            } else if (GapCategory.AI.contains(finding.getCategory()) && finding.getDocTypeTo() != null) {
                stages.add(finding.getDocTypeTo());
            }
        }
        return stages;
    }

    /**
     * A goal's cell in a stage is covered when it has every component the stage needs
     * ({@link #stageComplete}) and those components realize the goal: no open analysis gap in
     * that stage ({@link #unrealizedStages}).
     */
    public static boolean stageCovered(GoalCluster cluster, DocType docType, Set<DocType> unrealized) {
        return stageComplete(cluster, docType) && !unrealized.contains(docType);
    }

    /**
     * The goal's transactions, the unit SMART goal coverage counts: its Specific objectives, or
     * the General goal itself when it has none. Same ids as the AI review's objective markers.
     */
    public static List<Long> objectiveIds(GoalCluster cluster) {
        if (cluster.children().isEmpty()) return List.of(cluster.primary().getId());
        return cluster.children().stream().map(SmartGoal::getId).toList();
    }

    /** Prefix of an objective-level AI finding's component reference: {@code objective:<goalId>[:KIND]}. */
    public static final String OBJECTIVE_MARKER = "objective:";

    /**
     * How many of the goal's objectives are covered in a stage. None when the goal lacks a
     * component the stage needs ({@link #stageComplete}) or its AI review didn't finish. Otherwise
     * an objective is covered unless an open (not dismissed) AI gap in that stage names it; an
     * objective with no use case at all in the SRS is uncovered in every stage, since nothing
     * downstream can carry it. Gaps that name no objective (an unrelated component, a
     * contradiction, broken continuity) fail the goal's status but don't count against coverage.
     *
     * @param openFindings the team's current findings, dismissed ones already left out
     */
    public static int objectivesCovered(GoalCluster cluster, DocType stage, Collection<ContinuityFinding> openFindings) {
        if (!stageComplete(cluster, stage)) return 0;
        List<Long> objectives = objectiveIds(cluster);
        Set<Long> uncovered = new HashSet<>();
        Set<Long> members = new HashSet<>(cluster.memberGoalIds());
        for (ContinuityFinding finding : openFindings == null ? List.<ContinuityFinding>of() : openFindings) {
            if (finding.getGoalId() == null || !members.contains(finding.getGoalId()) || finding.getCategory() == null) continue;
            if (GapCategory.REVIEW_INCOMPLETE.equals(finding.getCategory())) return 0;
            if (!GapCategory.AI.contains(finding.getCategory()) || finding.getComponents() == null) continue;
            for (String ref : finding.getComponents().split(",")) {
                ref = ref.trim();
                if (!ref.startsWith(OBJECTIVE_MARKER)) continue;
                String[] parts = ref.substring(OBJECTIVE_MARKER.length()).split(":");
                Long id;
                try {
                    id = Long.valueOf(parts[0]);
                } catch (NumberFormatException e) {
                    continue;
                }
                boolean wholeObjectiveMissing = parts.length == 1 && finding.getDocTypeTo() == DocType.SRS
                    && GapCategory.MISSING_REQUIREMENT.equals(finding.getCategory());
                if (finding.getDocTypeTo() == stage || wholeObjectiveMissing) uncovered.add(id);
            }
        }
        return (int) objectives.stream().filter(id -> !uncovered.contains(id)).count();
    }

    /** The name students know a kind of component by ("use case diagram", "test case", ...); null when unknown. */
    public static String kindName(ArtifactKind kind) {
        if (kind == null) return null;
        return switch (kind) {
            case USE_CASE -> "use case diagram";
            case ACTIVITY -> "activity diagram";
            case WIREFRAME -> "wireframe";
            case CLASS -> "class diagram";
            case SEQUENCE -> "sequence diagram";
            case UI -> "UI design";
            case DATA_MODEL -> "ERD/data design";
            case TASK -> "task";
            case DELIVERABLE -> "deliverable";
            case MILESTONE -> "milestone";
            case TEST_DESIGN -> "test design";
            case TEST_CASE -> "test case";
            case TEST_LOG -> "test log";
            case IMPL_OO, IMPL_NON_OO, OTHER_IMPLEMENTATION -> "source code file";
            default -> null;
        };
    }

    /** The kinds of component a stage is made of, as students name them, for finding text. */
    public static String stageComponents(DocType docType) {
        return switch (docType) {
            case SRS -> "use case diagram, activity diagram or wireframe";
            case SDD -> "UI design, class diagram, sequence diagram or ERD/data design";
            case STD -> "test case";
            case SPMP -> "task, deliverable or milestone";
            case IMPLEMENTATION -> "source code file";
            case PROPOSAL -> "SMART goal";
        };
    }

    /**
     * Rule findings are identified by their text, so a reworded rule maps back to its earlier
     * wording: findings already reviewed keep their review.
     */
    private static final Map<String, String> EARLIER_RULE_TEXT = Map.of(
        "SMART Goal has no mapped use case diagram, activity diagram or wireframe.", "SMART Goal has no mapped SRS component.",
        "SMART Goal has no mapped use case diagram.", "SMART Goal has no mapped use case in the SRS.",
        "SMART Goal has no mapped activity diagram.", "SMART Goal has no mapped activity diagram in the SRS.",
        "SMART Goal has no mapped wireframe.", "SMART Goal has no mapped wireframe in the SRS.",
        "SMART Goal has no mapped UI design, class diagram, sequence diagram or ERD/data design.", "SMART Goal has no mapped SDD component.",
        "SMART Goal has no mapped test case.", "SMART Goal has no mapped STD component.",
        "SMART Goal has no mapped task, deliverable or milestone.", "SMART Goal has no mapped SPMP component.",
        "SMART Goal has no mapped source code file.", "SMART Goal has no mapped IMPLEMENTATION component.");

    public static String earlierRuleText(String description) {
        return description == null ? null : EARLIER_RULE_TEXT.getOrDefault(description, description);
    }

    /** The stage a document is traced from (SDD → SRS, IMPLEMENTATION → SDD, …). */
    public static DocType upstreamOf(DocType docType) {
        return UPSTREAM_OF.get(docType);
    }

    private final SmartGoalRepository goalRepository;
    private final GoalComponentMappingRepository mappingRepository;
    private final TraceComponentRepository componentRepository;
    private final TeamComponentResolverService teamComponentResolver;

    public TraceabilityClusterService(
            SmartGoalRepository goalRepository,
            GoalComponentMappingRepository mappingRepository,
            TraceComponentRepository componentRepository,
            TeamComponentResolverService teamComponentResolver) {
        this.goalRepository = goalRepository;
        this.mappingRepository = mappingRepository;
        this.componentRepository = componentRepository;
        this.teamComponentResolver = teamComponentResolver;
    }

    public record GoalCluster(
            SmartGoal primary,
            List<SmartGoal> children,
            Map<DocType, List<TraceComponent>> componentsByDocType) {

        public Long id() {
            return primary.getId();
        }

        public List<Long> memberGoalIds() {
            List<Long> ids = new ArrayList<>();
            ids.add(primary.getId());
            children.forEach(child -> ids.add(child.getId()));
            return ids;
        }

        public List<TraceComponent> components(DocType docType) {
            return componentsByDocType.getOrDefault(docType, List.of());
        }

        public Set<DocType> coveredDocTypes() {
            Set<DocType> covered = EnumSet.noneOf(DocType.class);
            componentsByDocType.forEach((docType, components) -> {
                if (!components.isEmpty()) covered.add(docType);
            });
            return covered;
        }
    }

    public record TraceIssue(DocType from, DocType to, Severity severity, String description, String category) {}

    /** Kinds of continuity gap, stored on ContinuityFinding.category. */
    public static final class GapCategory {
        public static final String UNMAPPED_GOAL = "UNMAPPED_GOAL";
        public static final String MISSING_STAGE = "MISSING_STAGE";
        /**
         * A required artifact is missing for the goal: a use case diagram, activity diagram or wireframe
         * in the SRS, or a UI design, class diagram, sequence diagram or ERD/data design in the SDD.
         */
        public static final String MISSING_COMPONENT = "MISSING_COMPONENT";
        public static final String MISSING_REQUIREMENT = "MISSING_REQUIREMENT";
        public static final String CONTRADICTION = "CONTRADICTION";
        public static final String DOWNSTREAM_OMISSION = "DOWNSTREAM_OMISSION";
        public static final String IMPLEMENTATION_GAP = "IMPLEMENTATION_GAP";
        /** A mapped component that serves none of the goal's Specific objectives. */
        public static final String UNRELATED_COMPONENT = "UNRELATED_COMPONENT";
        /**
         * One component isn't carried forward: no component of a reached downstream stage designs,
         * tests, plans or implements it (e.g. a use case with no design), however the links were made.
         */
        public static final String BROKEN_CONTINUITY = "BROKEN_CONTINUITY";
        /** The AI review could not finish for the goal; it can't pass until re-run. */
        public static final String REVIEW_INCOMPLETE = "REVIEW_INCOMPLETE";
        /** Categories the AI goal review may report. */
        public static final java.util.Set<String> AI = java.util.Set.of(
            MISSING_REQUIREMENT, CONTRADICTION, DOWNSTREAM_OMISSION, IMPLEMENTATION_GAP, UNRELATED_COMPONENT,
            BROKEN_CONTINUITY);

        private GapCategory() {
        }
    }

    /** Clusters for a team's goals, in the same order the Results matrix renders them. */
    public List<GoalCluster> clustersForTeam(String teamCode) {
        if (teamCode == null || teamCode.isBlank()) return List.of();
        return buildClusters(goalRepository.findByTeamCodeIgnoreCaseOrderByCreatedAtAscIdAsc(teamCode.trim()), teamCode);
    }

    /** Clusters for an explicit goal list; {@code teamCode} may be null to skip ownership filtering. */
    public List<GoalCluster> buildClusters(List<SmartGoal> goals, String teamCode) {
        if (goals == null || goals.isEmpty()) return List.of();

        List<SmartGoal> ordered = new ArrayList<>(goals);
        ordered.sort(Comparator
            .comparing(SmartGoal::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(SmartGoal::getId, Comparator.nullsLast(Comparator.naturalOrder())));

        // Mirrors groupGoalsIntoClusters() in frontend/src/synctrace/constants.js.
        Map<Long, SmartGoal> generalById = new LinkedHashMap<>();
        for (SmartGoal goal : ordered) {
            if (goal.getGoalKind() == SmartGoal.GoalKind.GENERAL) generalById.put(goal.getId(), goal);
        }
        Map<Long, List<SmartGoal>> childrenByPrimary = new LinkedHashMap<>();
        List<SmartGoal> primaries = new ArrayList<>();
        for (SmartGoal goal : ordered) {
            if (goal.getGoalKind() == SmartGoal.GoalKind.GENERAL) {
                if (!childrenByPrimary.containsKey(goal.getId())) {
                    childrenByPrimary.put(goal.getId(), new ArrayList<>());
                    primaries.add(goal);
                }
                continue;
            }
            SmartGoal parent = goal.getParentGoalId() != null ? generalById.get(goal.getParentGoalId()) : null;
            if (parent != null) {
                if (!childrenByPrimary.containsKey(parent.getId())) {
                    childrenByPrimary.put(parent.getId(), new ArrayList<>());
                    primaries.add(parent);
                }
                childrenByPrimary.get(parent.getId()).add(goal);
            } else {
                childrenByPrimary.put(goal.getId(), new ArrayList<>());
                primaries.add(goal);
            }
        }

        Map<Long, List<TraceComponent>> componentsByGoal = loadComponentsByGoal(
            ordered.stream().map(SmartGoal::getId).filter(Objects::nonNull).toList(), teamCode);

        List<GoalCluster> clusters = new ArrayList<>();
        for (SmartGoal primary : primaries) {
            List<SmartGoal> children = childrenByPrimary.getOrDefault(primary.getId(), List.of());
            Map<Long, TraceComponent> unique = new TreeMap<>();
            componentsByGoal.getOrDefault(primary.getId(), List.of()).forEach(c -> unique.putIfAbsent(c.getId(), c));
            for (SmartGoal child : children) {
                componentsByGoal.getOrDefault(child.getId(), List.of()).forEach(c -> unique.putIfAbsent(c.getId(), c));
            }
            Map<DocType, List<TraceComponent>> byDocType = new EnumMap<>(DocType.class);
            unique.values().forEach(component -> {
                if (component.getDocType() != null) {
                    byDocType.computeIfAbsent(component.getDocType(), ignored -> new ArrayList<>()).add(component);
                }
            });
            clusters.add(new GoalCluster(primary, List.copyOf(children), byDocType));
        }
        return clusters;
    }

    /**
     * Doc types the team has started tracing (mapped on at least one goal). These are exactly
     * the columns the Results matrix shows, so a cluster missing one of them renders a red
     * "Missing" chip and must also be reported as a gap.
     */
    public Set<DocType> establishedDocTypes(List<GoalCluster> clusters) {
        Set<DocType> established = EnumSet.noneOf(DocType.class);
        clusters.forEach(cluster -> established.addAll(cluster.coveredDocTypes()));
        established.retainAll(MATRIX_DOC_TYPES);
        return established;
    }

    /**
     * The rule-based coverage checks for one cluster, in the stages the team has reached:
     * a goal with nothing mapped (UNMAPPED_GOAL), a goal missing a required SRS artifact — use
     * case, activity diagram or wireframe — (MISSING_COMPONENT), and a goal missing a stage the
     * team has reached (MISSING_STAGE). Everything finer — missing requirements, contradictions,
     * downstream omissions, implementation gaps — is judged by the AI goal review
     * ({@link GoalGapReviewService}). Deterministic for the same data.
     */
    public List<TraceIssue> evaluate(GoalCluster cluster, Set<DocType> establishedDocTypes) {
        List<TraceIssue> issues = new ArrayList<>();

        // A goal with nothing mapped has no traceability at all; it must fail, not pass.
        if (cluster.coveredDocTypes().isEmpty()) {
            issues.add(new TraceIssue(DocType.PROPOSAL, DocType.SRS, Severity.HIGH,
                "SMART Goal has no mapped components.", GapCategory.UNMAPPED_GOAL));
            return issues;
        }

        // Proposal → SRS is the first stage, so every mapped goal has reached it.
        List<TraceComponent> srs = cluster.components(DocType.SRS);
        if (srs.isEmpty()) {
            issues.add(new TraceIssue(DocType.PROPOSAL, DocType.SRS, Severity.HIGH,
                "SMART Goal has no mapped " + stageComponents(DocType.SRS) + ".", GapCategory.MISSING_STAGE));
        } else {
            // Every goal needs its own use case, activity diagram and wireframe in the SRS.
            Set<ArtifactKind> present = EnumSet.noneOf(ArtifactKind.class);
            srs.forEach(component -> {
                if (component.getArtifactKind() != null) present.add(component.getArtifactKind());
            });
            REQUIRED_SRS_KINDS.forEach((kind, label) -> {
                if (!present.contains(kind)) {
                    issues.add(new TraceIssue(DocType.PROPOSAL, DocType.SRS, Severity.HIGH,
                        "SMART Goal has no mapped " + label + ".", GapCategory.MISSING_COMPONENT));
                }
            });
        }

        for (DocType docType : MATRIX_DOC_TYPES) {
            if (docType == DocType.SRS) continue;
            if (establishedDocTypes.contains(docType) && cluster.components(docType).isEmpty()) {
                issues.add(new TraceIssue(UPSTREAM_OF.get(docType), docType, Severity.MEDIUM,
                    "SMART Goal has no mapped " + stageComponents(docType) + ".", GapCategory.MISSING_STAGE));
            }
        }

        // Once the goal has an SDD, it needs a UI design, class diagram, sequence diagram and ERD/data design.
        List<TraceComponent> sdd = cluster.components(DocType.SDD);
        if (establishedDocTypes.contains(DocType.SDD) && !sdd.isEmpty()) {
            Set<ArtifactKind> present = EnumSet.noneOf(ArtifactKind.class);
            sdd.forEach(component -> {
                if (component.getArtifactKind() != null) present.add(component.getArtifactKind());
            });
            for (ArtifactKind kind : REQUIRED_SDD_KINDS) {
                if (!present.contains(kind)) {
                    issues.add(new TraceIssue(DocType.SRS, DocType.SDD, Severity.MEDIUM,
                        "SMART Goal has no mapped " + kindName(kind) + ".", GapCategory.MISSING_COMPONENT));
                }
            }
        }
        return issues;
    }

    private Map<Long, List<TraceComponent>> loadComponentsByGoal(List<Long> goalIds, String teamCode) {
        if (goalIds.isEmpty()) return Map.of();
        List<GoalComponentMapping> mappings = new ArrayList<>(mappingRepository.findByGoalIdIn(goalIds));
        if (mappings.isEmpty()) return Map.of();
        mappings.sort(Comparator.comparing(GoalComponentMapping::getId, Comparator.nullsLast(Comparator.naturalOrder())));

        Set<Long> componentIds = new TreeSet<>();
        mappings.forEach(mapping -> {
            if (mapping.getComponentId() != null) componentIds.add(mapping.getComponentId());
        });
        List<TraceComponent> components = componentRepository.findAllById(componentIds);
        TeamComponentResolverService.TeamOwnership ownership = teamComponentResolver.ownership(
            teamCode, components.stream().map(TraceComponent::getSourceHistoryId).toList());
        Map<Long, TraceComponent> componentsById = new HashMap<>();
        for (TraceComponent component : components) {
            if (ownership.counts(component)) componentsById.put(component.getId(), component);
        }

        Map<Long, List<TraceComponent>> result = new HashMap<>();
        for (GoalComponentMapping mapping : mappings) {
            TraceComponent component = componentsById.get(mapping.getComponentId());
            if (component != null) {
                result.computeIfAbsent(mapping.getGoalId(), ignored -> new ArrayList<>()).add(component);
            }
        }
        return result;
    }
}

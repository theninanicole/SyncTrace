package com.ieee.evaluator.synctrace.controller;

import com.ieee.evaluator.security.AuthenticatedUser;
import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.repository.ContinuityAnalysisRunRepository;
import com.ieee.evaluator.synctrace.repository.ContinuityFindingRepository;
import com.ieee.evaluator.synctrace.service.*;
import com.ieee.evaluator.synctrace.validation.service.FindingReviewService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** REQ-309: the Confirm / Dismiss endpoints go through the team-scope guard. */
class FindingReviewAccessTest {

    private static final String REVIEW = "/api/synctrace/continuity/findings/{id}/review";

    private ContinuityFindingRepository findingRepository;
    private FindingReviewService reviewService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        findingRepository = mock(ContinuityFindingRepository.class);
        reviewService = mock(FindingReviewService.class);
        when(reviewService.attach(anyList(), any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(findingRepository.findById(1L)).thenReturn(Optional.of(finding(1L, "TEAM-A")));
        when(findingRepository.findById(2L)).thenReturn(Optional.of(finding(2L, "TEAM-B")));
        when(findingRepository.findById(99L)).thenReturn(Optional.empty());

        ContinuityController controller = new ContinuityController(mock(SourceCodeAlignmentService.class),
            mock(ContinuityGapDetectionService.class), mock(ContinuityReadinessService.class),
            mock(DiagnosticRecommendationService.class), findingRepository,
            mock(ContinuityAnalysisRunRepository.class), new SyncTraceAccessGuard(), mock(TeamAnalysisLock.class));
        controller.setFindingReviewService(reviewService);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @AfterEach
    void clearUser() {
        SecurityContextHolder.clearContext();
    }

    private static ContinuityFinding finding(Long id, String team) {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setId(id);
        finding.setTeamCode(team);
        finding.setDescription("SRS component has no SDD counterpart.");
        return finding;
    }

    private static void signIn(String role, String groupCode) {
        AuthenticatedUser user = new AuthenticatedUser("someone@example.edu", role, groupCode, "uuid-" + role);
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    private static final String CONFIRM = "{\"decision\":\"CONFIRMED\"}";

    @Test
    void aStudentCannotReviewAnotherTeamsFinding() throws Exception {
        signIn("STUDENT", "TEAM-A");
        mvc.perform(post(REVIEW, 2).contentType(MediaType.APPLICATION_JSON).content(CONFIRM))
            .andExpect(status().isForbidden());
        mvc.perform(delete(REVIEW, 2)).andExpect(status().isForbidden());
        verify(reviewService, never()).decide(any(), any(), any(), any());
        verify(reviewService, never()).undo(any(), any());
    }

    @Test
    void aStudentProbingForAFindingThatDoesNotExistGets403Not404() throws Exception {
        signIn("STUDENT", "TEAM-A");
        mvc.perform(post(REVIEW, 99).contentType(MediaType.APPLICATION_JSON).content(CONFIRM))
            .andExpect(status().isForbidden());
    }

    @Test
    void aStudentWithoutATeamIsRejected() throws Exception {
        signIn("STUDENT", null);
        mvc.perform(post(REVIEW, 1).contentType(MediaType.APPLICATION_JSON).content(CONFIRM))
            .andExpect(status().isForbidden());
    }

    @Test
    void aStudentCanReviewTheirOwnTeamsFindingAsAStudent() throws Exception {
        signIn("STUDENT", "team-a");
        mvc.perform(post(REVIEW, 1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"DISMISSED\",\"reason\":\"Covered by TC-04\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.findingId").value(1));
        verify(reviewService).decide(any(ContinuityFinding.class), eq("DISMISSED"), eq("Covered by TC-04"),
            argThat(reviewer -> "STUDENT".equals(reviewer.role()) && "uuid-STUDENT".equals(reviewer.userId())));
    }

    @Test
    void aTeacherCanReviewAndUndoAnyTeamsFinding() throws Exception {
        signIn("TEACHER", null);
        mvc.perform(post(REVIEW, 2).contentType(MediaType.APPLICATION_JSON).content(CONFIRM))
            .andExpect(status().isOk());
        mvc.perform(delete(REVIEW, 2)).andExpect(status().isOk());
        verify(reviewService).decide(any(ContinuityFinding.class), eq("CONFIRMED"), isNull(),
            argThat(FindingReviewService.Reviewer::isTeacher));
        verify(reviewService).undo(any(ContinuityFinding.class), argThat(FindingReviewService.Reviewer::isTeacher));
    }

    @Test
    void anUnknownFindingIs404AndABadDecisionIs400ForTeachers() throws Exception {
        signIn("TEACHER", null);
        mvc.perform(post(REVIEW, 99).contentType(MediaType.APPLICATION_JSON).content(CONFIRM))
            .andExpect(status().isNotFound());
        when(reviewService.decide(any(), eq("MAYBE"), any(), any()))
            .thenThrow(new IllegalArgumentException("decision must be CONFIRMED or DISMISSED"));
        mvc.perform(post(REVIEW, 1).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"MAYBE\"}"))
            .andExpect(status().isBadRequest());
    }
}

package com.ieee.evaluator.synctrace.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MappingSuggestionPromptServiceTest {

    @Test
    void promptListsStageSourcesAndTargets() {
        String prompt = new MappingSuggestionPromptService().build("SRS_SDD",
            List.of(new MappingSuggestionService.Candidate(3L, "Students submit work online\nSRS components of this goal:\n- UC-09 Submit Assignment")),
            List.of(new MappingSuggestionService.Candidate(40L, "SD-09 Submission sequence")));

        assertTrue(prompt.contains("Stage: SRS_SDD\nSources:\n3: Students submit work online"), prompt);
        assertTrue(prompt.contains("- UC-09 Submit Assignment"), prompt);
        assertTrue(prompt.contains("Targets:\n40: SD-09 Submission sequence"), prompt);
    }
}

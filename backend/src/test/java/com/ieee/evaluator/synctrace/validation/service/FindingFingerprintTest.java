package com.ieee.evaluator.synctrace.validation.service;

import com.ieee.evaluator.synctrace.model.ContinuityFinding;
import com.ieee.evaluator.synctrace.model.TraceComponent.DocType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class FindingFingerprintTest {

    private static ContinuityFinding missing(String components) {
        ContinuityFinding finding = new ContinuityFinding();
        finding.setTeamCode("TEAM");
        finding.setGoalId(50L);
        finding.setDocTypeFrom(DocType.PROPOSAL);
        finding.setDocTypeTo(DocType.SRS);
        finding.setCategory("MISSING_REQUIREMENT");
        finding.setComponents(components);
        finding.setDescription("This SMART goal has no wireframe for \"X\".");
        return finding;
    }

    @Test
    void aMissingRequirementKeepsItsIdentityWhateverRelatedComponentsAreListed() {
        assertEquals(FindingFingerprint.of(missing("objective:52:WIREFRAME")),
            FindingFingerprint.of(missing("objective:52:WIREFRAME,UC-05,AD-06")));
        assertNotEquals(FindingFingerprint.of(missing("objective:52:WIREFRAME,UC-05")),
            FindingFingerprint.of(missing("objective:52:ACTIVITY,UC-05")));
    }
}

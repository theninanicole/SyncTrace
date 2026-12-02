package com.ieee.evaluator.synctrace.validation.service;

import java.util.List;

/** The seven measurable targets for one team (or {@code "All teams"} pooled). */
public record TeamTargets(String teamId, List<TargetSummary> targets) {

    public TargetSummary target(String code) {
        return targets.stream().filter(t -> code.equals(t.getCode())).findFirst().orElse(null);
    }
}

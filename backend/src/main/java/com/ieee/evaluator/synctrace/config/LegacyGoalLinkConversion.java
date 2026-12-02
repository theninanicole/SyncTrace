package com.ieee.evaluator.synctrace.config;

import com.ieee.evaluator.synctrace.service.StagedMappingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * SRS → SDD / STD / SPMP used to be mapped from individual SRS components; they are now mapped
 * per SMART Goal. On startup, converts any links still saved the old way (idempotent: once
 * converted there is nothing left to do). A failure is logged and never stops the app.
 */
@Component
@Slf4j
public class LegacyGoalLinkConversion implements ApplicationRunner {

    private final StagedMappingService stagedMappingService;

    public LegacyGoalLinkConversion(StagedMappingService stagedMappingService) {
        this.stagedMappingService = stagedMappingService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int converted = stagedMappingService.convertLegacyGoalStageLinks();
            if (converted > 0) {
                log.info("Converted {} SRS-component links in SRS → SDD/STD/SPMP to per-goal links.", converted);
            }
        } catch (Exception e) {
            log.warn("Could not convert legacy SRS-component links to per-goal links: {}", e.getMessage());
        }
    }
}

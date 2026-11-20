package io.votee.campaign.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Drives time-based transitions using the database clock. */
@Component
@ConditionalOnProperty(name = "votee.campaign.scheduler-enabled", havingValue = "true", matchIfMissing = true)
class CampaignScheduler {
    private static final Logger log = LoggerFactory.getLogger(CampaignScheduler.class);
    private final CampaignService service;

    CampaignScheduler(CampaignService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${votee.campaign.scheduler-interval:1s}")
    void tick() {
        try {
            service.advanceDueCampaigns();
        } catch (RuntimeException e) {
            log.error("scheduler pass failed; retrying on next tick", e);
        }
    }
}

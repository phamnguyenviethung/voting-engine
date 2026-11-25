package io.votee.campaign.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.campaign.application.CampaignCommandService;
import io.votee.campaign.application.CampaignQueryService;
import io.votee.campaign.application.VotePackageService;
import io.votee.campaign.application.port.CampaignCatalog;
import io.votee.campaign.application.port.CampaignEventPublisher;
import io.votee.campaign.application.port.Clock;
import io.votee.campaign.application.port.RuleSetHistory;
import io.votee.campaign.application.port.TransitionLog;
import io.votee.campaign.domain.repository.CampaignRepository;
import io.votee.campaign.domain.repository.VotePackageRepository;

/** Composition root: wires the application services (plain classes, no component scanning) to their adapters. */
@Configuration(proxyBeanMethods = false)
class ApplicationConfig {

    @Bean
    CampaignCommandService campaignCommandService(CampaignRepository campaigns, Clock clock, TransitionLog transitions,
                                                  RuleSetHistory ruleSets, CampaignEventPublisher publisher,
                                                  CampaignProperties props) {
        return new CampaignCommandService(campaigns, clock, transitions, ruleSets, publisher, props.finalizationGrace());
    }

    @Bean
    VotePackageService votePackageService(CampaignRepository campaigns, VotePackageRepository packages, Clock clock) {
        return new VotePackageService(campaigns, packages, clock);
    }

    @Bean
    CampaignQueryService campaignQueryService(CampaignRepository campaigns, TransitionLog transitions, CampaignCatalog catalog) {
        return new CampaignQueryService(campaigns, transitions, catalog);
    }
}

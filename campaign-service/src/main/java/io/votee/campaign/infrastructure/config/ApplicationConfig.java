package io.votee.campaign.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.campaign.application.CampaignCommandService;
import io.votee.campaign.application.CampaignQueryService;
import io.votee.campaign.application.port.CampaignEventPublisher;
import io.votee.campaign.application.port.Clock;
import io.votee.campaign.application.port.RuleSetHistory;
import io.votee.campaign.application.port.TransitionLog;
import io.votee.campaign.domain.repository.CampaignRepository;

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
    CampaignQueryService campaignQueryService(CampaignRepository campaigns, TransitionLog transitions) {
        return new CampaignQueryService(campaigns, transitions);
    }
}

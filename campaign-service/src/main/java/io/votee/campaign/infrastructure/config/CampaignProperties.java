package io.votee.campaign.infrastructure.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param finalizationGrace wait after ends_at before finalization; must exceed Voting Core's
 *                          transaction_timeout (5 s) so no vote can still commit (ADR-0005)
 * @param campaignEventsTopic topic for snapshots and finalization requests
 * @param tallyEventsTopic    topic on which Voting Core publishes final tallies
 */
@ConfigurationProperties("votee.campaign")
public record CampaignProperties(Duration finalizationGrace, String campaignEventsTopic, String tallyEventsTopic) {
    public CampaignProperties {
        if (finalizationGrace == null) finalizationGrace = Duration.ofSeconds(10);
        if (finalizationGrace.compareTo(Duration.ofSeconds(6)) < 0) {
            throw new IllegalArgumentException("finalization-grace must exceed Voting Core's 5 s transaction timeout");
        }
    }
}

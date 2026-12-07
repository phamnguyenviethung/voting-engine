package io.votee.campaign.infrastructure.messaging;

import java.util.UUID;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.votee.campaign.application.CampaignCommandService;
import io.votee.campaign.domain.exception.LifecycleException;
import io.votee.platform.events.EventEnvelope;
import io.votee.platform.events.EventReader;
import io.votee.platform.events.PoisonEventException;

/**
 * Inbound adapter for Voting Core's tally topic: a final tally marks the campaign FINALIZED, a review clearance lets
 * a reviewed result be certified. Both share a partition per campaign, so they arrive in the order they happened.
 */
@Component
class TallyListener {
    static final String FINAL_TALLY_COMPUTED = "voting.FinalTallyComputed";

    static final String REVIEW_CLEARED = "voting.ReviewCleared";

    record FinalTallyComputed(UUID campaignId, int tallyVersion, String checksum) {}

    record ReviewCleared(UUID campaignId, int tallyVersion) {}

    private final EventReader reader;
    private final CampaignCommandService commands;

    TallyListener(EventReader reader, CampaignCommandService commands) {
        this.reader = reader;
        this.commands = commands;
    }

    @KafkaListener(topics = "${votee.campaign.tally-events-topic}", groupId = "votee-campaign-service")
    void onTallyEvent(String value) {
        EventEnvelope env = reader.envelope(value);
        try {
            switch (env.eventType()) {
                case FINAL_TALLY_COMPUTED -> {
                    FinalTallyComputed e = reader.payload(env, 1, FinalTallyComputed.class);
                    commands.recordFinalTally(e.campaignId(), e.tallyVersion(), e.checksum());
                }
                case REVIEW_CLEARED -> {
                    ReviewCleared e = reader.payload(env, 1, ReviewCleared.class);
                    commands.recordReviewClearance(e.campaignId(), e.tallyVersion());
                }
                default -> {
                    // other events of the topic are not for campaign-service
                }
            }
        } catch (LifecycleException ex) {
            throw new PoisonEventException("tally event rejected: " + ex.getMessage(), ex);
        }
    }
}

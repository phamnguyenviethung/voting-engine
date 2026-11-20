package io.votee.campaign.infrastructure.messaging;

import java.util.UUID;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.votee.campaign.application.CampaignCommandService;
import io.votee.campaign.domain.exception.LifecycleException;
import io.votee.platform.events.EventEnvelope;
import io.votee.platform.events.EventReader;
import io.votee.platform.events.PoisonEventException;

/** Inbound adapter: marks campaigns FINALIZED when Voting Core publishes their final tally. */
@Component
class TallyListener {
    static final String FINAL_TALLY_COMPUTED = "voting.FinalTallyComputed";

    record FinalTallyComputed(UUID campaignId, int tallyVersion, String checksum) {}

    private final EventReader reader;
    private final CampaignCommandService commands;

    TallyListener(EventReader reader, CampaignCommandService commands) {
        this.reader = reader;
        this.commands = commands;
    }

    @KafkaListener(topics = "${votee.campaign.tally-events-topic}", groupId = "votee-campaign-service")
    void onTallyEvent(String value) {
        EventEnvelope env = reader.envelope(value);
        if (!FINAL_TALLY_COMPUTED.equals(env.eventType())) {
            return;
        }
        FinalTallyComputed e = reader.payload(env, 1, FinalTallyComputed.class);
        try {
            commands.recordFinalTally(e.campaignId(), e.tallyVersion(), e.checksum());
        } catch (LifecycleException ex) {
            throw new PoisonEventException("final tally rejected: " + ex.getMessage(), ex);
        }
    }
}

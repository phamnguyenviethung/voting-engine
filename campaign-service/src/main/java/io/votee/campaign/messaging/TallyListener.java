package io.votee.campaign.messaging;

import java.util.UUID;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.votee.campaign.app.CampaignService;
import io.votee.campaign.domain.LifecycleException;
import io.votee.platform.events.EventEnvelope;
import io.votee.platform.events.EventReader;
import io.votee.platform.events.PoisonEventException;

/** Marks campaigns FINALIZED when Voting Core publishes their final tally. */
@Component
class TallyListener {
    static final String FINAL_TALLY_COMPUTED = "voting.FinalTallyComputed";

    record FinalTallyComputed(UUID campaignId, int tallyVersion, String checksum) {}

    private final EventReader reader;
    private final CampaignService service;

    TallyListener(EventReader reader, CampaignService service) {
        this.reader = reader;
        this.service = service;
    }

    @KafkaListener(topics = "${votee.campaign.tally-events-topic}", groupId = "votee-campaign-service")
    void onTallyEvent(String value) {
        EventEnvelope env = reader.envelope(value);
        if (!FINAL_TALLY_COMPUTED.equals(env.eventType())) {
            return;
        }
        FinalTallyComputed e = reader.payload(env, 1, FinalTallyComputed.class);
        try {
            service.recordFinalTally(e.campaignId(), e.tallyVersion(), e.checksum());
        } catch (LifecycleException ex) {
            throw new PoisonEventException("final tally rejected: " + ex.getMessage(), ex);
        }
    }
}

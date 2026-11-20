package io.votee.campaign.infrastructure.messaging;

import java.time.Instant;

import org.springframework.stereotype.Component;

import io.votee.campaign.application.port.CampaignEventPublisher;
import io.votee.campaign.domain.model.Campaign;
import io.votee.platform.outbox.OutboxWriter;

/** Writes integration events to the outbox in the caller's transaction (ADR-0007). */
@Component
class OutboxCampaignEventPublisher implements CampaignEventPublisher {
    private static final String AGGREGATE_TYPE = "campaign";
    private final OutboxWriter outbox;

    OutboxCampaignEventPublisher(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void snapshotChanged(Campaign c, Instant at) {
        String id = c.id().toString();
        outbox.append(SnapshotPayloads.SNAPSHOT_PUBLISHED, AGGREGATE_TYPE, id, id, SnapshotPayloads.snapshot(c), at);
    }

    @Override
    public void finalizationRequested(Campaign c, Instant at) {
        String id = c.id().toString();
        outbox.append(SnapshotPayloads.FINALIZATION_REQUESTED, AGGREGATE_TYPE, id, id,
                SnapshotPayloads.finalizationRequested(c), at);
    }
}

package io.votee.campaign.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.votee.campaign.domain.model.CampaignStatus;

/** Append-only audit trail of lifecycle transitions. */
public interface TransitionLog {

    record Entry(CampaignStatus fromStatus, CampaignStatus toStatus, String reason, String actor, Instant occurredAt) {}

    void record(UUID campaignId, CampaignStatus from, CampaignStatus to, String reason, String actor, Instant at);

    List<Entry> list(UUID campaignId);
}

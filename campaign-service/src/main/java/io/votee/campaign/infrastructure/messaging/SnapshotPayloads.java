package io.votee.campaign.infrastructure.messaging;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.votee.campaign.domain.model.Campaign;
import io.votee.campaign.domain.model.Rules;

/** Event payloads (contracts/events/campaign.*.schema.json), serialized in snake_case. */
final class SnapshotPayloads {
    static final String SNAPSHOT_PUBLISHED = "campaign.CampaignSnapshotPublished";
    static final String FINALIZATION_REQUESTED = "campaign.FinalizationRequested";

    private SnapshotPayloads() {}

    record CandidatePayload(UUID candidateId, String name, String status) {}

    /** Full campaign state; consumers keep the newest snapshot_version (event-carried state transfer). */
    record CampaignSnapshot(UUID campaignId, String name, String status, Instant startsAt, Instant endsAt,
                            String timezone, long snapshotVersion, int ruleSetVersion, Rules rules,
                            List<CandidatePayload> candidates) {}

    record FinalizationRequested(UUID campaignId, Instant endsAt, long snapshotVersion) {}

    static CampaignSnapshot snapshot(Campaign c) {
        return new CampaignSnapshot(c.id(), c.name(), c.status().name(), c.startsAt(), c.endsAt(), c.timezone(),
                c.snapshotVersion(), c.ruleSetVersion(), c.rules(),
                c.candidates().stream().map(x -> new CandidatePayload(x.id(), x.name(), x.status().name())).toList());
    }

    static FinalizationRequested finalizationRequested(Campaign c) {
        return new FinalizationRequested(c.id(), c.endsAt(), c.snapshotVersion());
    }
}

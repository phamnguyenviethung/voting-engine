package io.votee.campaign.domain.event;

import java.time.Instant;
import java.util.UUID;

public record VotingWindowChanged(UUID campaignId, Instant startsAt, Instant endsAt) implements CampaignEvent {
}

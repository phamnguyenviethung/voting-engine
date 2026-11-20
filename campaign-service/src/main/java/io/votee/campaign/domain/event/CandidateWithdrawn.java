package io.votee.campaign.domain.event;

import java.util.UUID;

public record CandidateWithdrawn(UUID campaignId, UUID candidateId) implements CampaignEvent {
}

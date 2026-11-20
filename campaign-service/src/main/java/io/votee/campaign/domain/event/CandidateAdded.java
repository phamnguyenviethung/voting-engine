package io.votee.campaign.domain.event;

import java.util.UUID;

public record CandidateAdded(UUID campaignId, UUID candidateId, String name) implements CampaignEvent {
}

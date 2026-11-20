package io.votee.campaign.domain.event;

import java.util.UUID;

/** Something that happened to a campaign, recorded by the aggregate in the same command. */
public sealed interface CampaignEvent
        permits CampaignTransitioned, RuleSetReplaced, VotingWindowChanged, CandidateAdded, CandidateWithdrawn {
    UUID campaignId();
}

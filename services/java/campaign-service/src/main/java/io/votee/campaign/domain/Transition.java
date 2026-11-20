package io.votee.campaign.domain;

/** A lifecycle change, recorded in campaign_transition. */
public record Transition(CampaignStatus from, CampaignStatus to, String reason) {
}

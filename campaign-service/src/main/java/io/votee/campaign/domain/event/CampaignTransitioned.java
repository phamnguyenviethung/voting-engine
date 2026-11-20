package io.votee.campaign.domain.event;

import java.util.UUID;

import io.votee.campaign.domain.model.CampaignStatus;

/**
 * A lifecycle change, audited in the transition log. {@code from} is null at creation;
 * {@code from == to} for a final-tally correction.
 */
public record CampaignTransitioned(UUID campaignId, CampaignStatus from, CampaignStatus to, String reason)
        implements CampaignEvent {

    /** True when this transition starts finalization in Voting Core. */
    public boolean entersFinalizing() {
        return to == CampaignStatus.FINALIZING && from != CampaignStatus.FINALIZING;
    }
}

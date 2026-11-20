package io.votee.campaign.domain.exception;

import java.util.UUID;

/** The referenced campaign does not exist. */
public class CampaignNotFoundException extends RuntimeException {
    public CampaignNotFoundException(UUID campaignId) {
        super("campaign " + campaignId + " not found");
    }
}

package io.votee.campaign.domain.model;

/** Campaign lifecycle: DRAFT → SCHEDULED → ACTIVE ⇄ PAUSED → ENDED → FINALIZING → FINALIZED. */
public enum CampaignStatus {
    DRAFT, SCHEDULED, ACTIVE, PAUSED, ENDED, FINALIZING, FINALIZED, CANCELLED;

    /** No further votes can ever be accepted. */
    public boolean closed() {
        return this == ENDED || this == FINALIZING || this == FINALIZED || this == CANCELLED;
    }
}

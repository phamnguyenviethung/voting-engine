package io.votee.campaign.domain.model;

/** Campaign lifecycle: DRAFT → SCHEDULED → ACTIVE ⇄ PAUSED → ENDED → FINALIZING → FINALIZED. */
public enum CampaignStatus {
    DRAFT, SCHEDULED, ACTIVE, PAUSED, ENDED, FINALIZING, FINALIZED, CANCELLED;

    /** Shown to everyone: a campaign that is still being prepared (DRAFT) or was cancelled is not. */
    public boolean publiclyVisible() {
        return this != DRAFT && this != CANCELLED;
    }

    /** No further votes can ever be accepted. */
    public boolean closed() {
        return this == ENDED || this == FINALIZING || this == FINALIZED || this == CANCELLED;
    }
}

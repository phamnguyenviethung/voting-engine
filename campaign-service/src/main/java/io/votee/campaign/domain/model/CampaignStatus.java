package io.votee.campaign.domain.model;

/**
 * Campaign lifecycle: DRAFT → SCHEDULED → ACTIVE ⇄ PAUSED → ENDED → FINALIZING → FINALIZED, and FINALIZED → CERTIFIED
 * once the review period of a campaign that has one has passed (ADR-0017).
 */
public enum CampaignStatus {
    DRAFT, SCHEDULED, ACTIVE, PAUSED, ENDED, FINALIZING, FINALIZED, CERTIFIED, CANCELLED;

    /** Shown to everyone: a campaign that is still being prepared (DRAFT) or was cancelled is not. */
    public boolean publiclyVisible() {
        return this != DRAFT && this != CANCELLED;
    }

    /** No further votes can ever be accepted. */
    public boolean closed() {
        return this == ENDED || this == FINALIZING || this == FINALIZED || this == CERTIFIED || this == CANCELLED;
    }
}

package io.votee.campaign.application.port;

import java.time.Instant;

import io.votee.campaign.domain.model.Campaign;

/**
 * Integration events for other services. Implementations must write inside the caller's
 * transaction (transactional outbox, ADR-0007), so an event exists iff the change committed.
 */
public interface CampaignEventPublisher {

    /** Full campaign state for Voting Core (event-carried state transfer). */
    void snapshotChanged(Campaign campaign, Instant at);

    /** The closing barrier passed; Voting Core may compute the final tally. */
    void finalizationRequested(Campaign campaign, Instant at);
}

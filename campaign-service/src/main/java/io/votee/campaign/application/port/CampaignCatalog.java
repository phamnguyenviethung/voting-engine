package io.votee.campaign.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.votee.campaign.domain.model.CampaignStatus;
import io.votee.campaign.domain.model.MinIdentity;

/** Read-side port: the public listing of campaigns. Only {@link CampaignStatus#publiclyVisible()} campaigns appear. */
public interface CampaignCatalog {

    /** Where the previous page ended: the listing is ordered by (starts_at, campaign_id) descending. */
    record After(Instant startsAt, UUID campaignId) {}

    record Summary(UUID campaignId, String name, CampaignStatus status, Instant startsAt, Instant endsAt, String timezone,
                   int candidateCount, boolean paidVoting, MinIdentity minIdentity) {}

    /** Up to {@code limit} summaries with one of {@code statuses} (all public statuses when empty), newest first. */
    List<Summary> list(Set<CampaignStatus> statuses, After after, int limit);
}

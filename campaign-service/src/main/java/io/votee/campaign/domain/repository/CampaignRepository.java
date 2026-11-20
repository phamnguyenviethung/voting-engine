package io.votee.campaign.domain.repository;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.votee.campaign.domain.model.Campaign;

/** Persistence port for the Campaign aggregate. Implementations must be transactional. */
public interface CampaignRepository {

    Optional<Campaign> findById(UUID campaignId);

    /**
     * Inserts or updates the aggregate. Fails with a concurrency error if the stored version
     * differs from {@link Campaign#version()} (optimistic locking).
     */
    void save(Campaign campaign);

    /**
     * Locks up to {@code limit} campaigns with a due time-driven transition so concurrent
     * scheduler instances never process the same campaign ({@code FOR UPDATE SKIP LOCKED}).
     */
    List<UUID> lockDueCampaignIds(Duration finalizationGrace, int limit);
}

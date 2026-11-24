package io.votee.campaign.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.votee.campaign.domain.model.VotePackage;

public interface VotePackageRepository {
    void insert(VotePackage vote, Instant now);

    void update(VotePackage vote, Instant now);

    Optional<VotePackage> find(UUID campaignId, UUID packageId);

    List<VotePackage> list(UUID campaignId);
}

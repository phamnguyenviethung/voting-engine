package io.votee.campaign.application;

import java.util.List;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.campaign.application.port.Clock;
import io.votee.campaign.domain.exception.CampaignNotFoundException;
import io.votee.campaign.domain.exception.InvalidInputException;
import io.votee.campaign.domain.exception.LifecycleException;
import io.votee.campaign.domain.exception.PackageNotFoundException;
import io.votee.campaign.domain.model.Campaign;
import io.votee.campaign.domain.model.CampaignStatus;
import io.votee.campaign.domain.model.VotePackage;
import io.votee.campaign.domain.repository.CampaignRepository;
import io.votee.campaign.domain.repository.VotePackageRepository;
import io.votee.platform.Uuid7;

/** Vote packages of a campaign (ADR-0011). Only campaigns with paid votes sell packages. */
public class VotePackageService {
    /** A package together with the status of its campaign, which decides whether it can still be bought. */
    public record CatalogEntry(VotePackage vote, CampaignStatus campaignStatus) {}

    private final CampaignRepository campaigns;
    private final VotePackageRepository packages;
    private final Clock clock;

    public VotePackageService(CampaignRepository campaigns, VotePackageRepository packages, Clock clock) {
        this.campaigns = campaigns;
        this.packages = packages;
        this.clock = clock;
    }

    @Transactional
    public VotePackage create(UUID campaignId, String name, long price, String currency, long credits) {
        Campaign campaign = load(campaignId);
        if (campaign.rules().paidVotePrice() <= 0) {
            throw new InvalidInputException("paid voting is not enabled in this campaign; set paid_vote_price first");
        }
        requireOpenForChanges(campaign);
        var created = new VotePackage(Uuid7.next(), campaignId, name, price, currency, credits, true);
        packages.insert(created, clock.now());
        return created;
    }

    @Transactional
    public VotePackage update(UUID campaignId, UUID packageId, String name, long price, String currency, long credits, boolean active) {
        requireOpenForChanges(load(campaignId));
        VotePackage updated = find(campaignId, packageId).changed(name, price, currency, credits, active);
        packages.update(updated, clock.now());
        return updated;
    }

    @Transactional(readOnly = true)
    public List<VotePackage> list(UUID campaignId) {
        load(campaignId);
        return packages.list(campaignId);
    }

    @Transactional(readOnly = true)
    public CatalogEntry entry(UUID campaignId, UUID packageId) {
        Campaign campaign = load(campaignId);
        return new CatalogEntry(find(campaignId, packageId), campaign.status());
    }

    private Campaign load(UUID campaignId) {
        return campaigns.findById(campaignId).orElseThrow(() -> new CampaignNotFoundException(campaignId));
    }

    private VotePackage find(UUID campaignId, UUID packageId) {
        return packages.find(campaignId, packageId).orElseThrow(() -> new PackageNotFoundException(packageId));
    }

    private static void requireOpenForChanges(Campaign campaign) {
        if (campaign.status() == CampaignStatus.CANCELLED || campaign.status() == CampaignStatus.FINALIZED
                || campaign.status() == CampaignStatus.CERTIFIED) {
            throw new LifecycleException("packages of a " + campaign.status() + " campaign cannot be changed");
        }
    }
}

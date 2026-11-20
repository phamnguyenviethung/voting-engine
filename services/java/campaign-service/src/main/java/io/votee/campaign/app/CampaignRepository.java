package io.votee.campaign.app;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import io.votee.campaign.domain.Campaign;

public interface CampaignRepository extends JpaRepository<Campaign, UUID> {
}

package io.votee.payment.domain.repository;

import java.util.List;
import java.util.UUID;

import io.votee.payment.domain.model.CampaignProviderSetting;

public interface CampaignProviderRepository {
    List<CampaignProviderSetting> findByCampaign(UUID campaignId);

    /** Creates or replaces the campaign's setting for the provider. */
    void upsert(CampaignProviderSetting setting);

    /** Removes the override, so the campaign follows the deployment again; false when there was none. */
    boolean delete(UUID campaignId, String provider);
}

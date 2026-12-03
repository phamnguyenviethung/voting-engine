package io.votee.payment.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A campaign's own switch for one payment provider, overriding what the deployment enables. Absence of a setting means
 * "follow the deployment". It only decides which provider a new order of the campaign may use.
 */
public record CampaignProviderSetting(UUID campaignId, String provider, boolean enabled, String updatedBy, Instant updatedAt) {

    public CampaignProviderSetting {
        Objects.requireNonNull(campaignId);
        Objects.requireNonNull(provider);
        Objects.requireNonNull(updatedBy);
        Objects.requireNonNull(updatedAt);
    }
}

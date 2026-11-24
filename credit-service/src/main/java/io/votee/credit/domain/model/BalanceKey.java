package io.votee.credit.domain.model;

import java.util.Objects;

/** Identifies one credit balance: an account within one campaign. */
public record BalanceKey(AccountId accountId, CampaignId campaignId) {
    public BalanceKey {
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(campaignId);
    }
}

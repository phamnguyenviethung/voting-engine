package io.votee.credit.domain.model;

import java.util.Optional;
import java.util.UUID;

import io.votee.credit.domain.exception.InvalidInputException;

/** The campaign a credit balance belongs to (ADR-0012). Credit is never shared across campaigns. */
public record CampaignId(UUID value) {
    public CampaignId {
        if (value == null) throw new InvalidInputException("campaign_id is required");
    }

    /** For lookups: a malformed id can never own a balance, so it simply matches nothing. */
    public static Optional<CampaignId> tryParse(String value) {
        try {
            return Optional.of(new CampaignId(UUID.fromString(value)));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    @Override
    public String toString() {
        return value.toString();
    }
}

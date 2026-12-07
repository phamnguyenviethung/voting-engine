package io.votee.payment.domain.model;

import java.util.UUID;

/** A vote package as campaign-service defines it, with whether the campaign sells it now. */
public record PackageOffer(UUID packageId, UUID campaignId, String name, long price, String currency, long credits,
                           boolean active, boolean campaignOpen) {
}

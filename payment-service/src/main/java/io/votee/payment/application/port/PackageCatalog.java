package io.votee.payment.application.port;

import java.util.Optional;
import java.util.UUID;

import io.votee.payment.domain.model.PackageOffer;

/** Vote packages live in campaign-service; payment keeps no price catalogue of its own. */
public interface PackageCatalog {
    Optional<PackageOffer> find(UUID campaignId, UUID packageId);

    /** The packages of a campaign that are on sale. */
    java.util.List<PackageOffer> listActive(UUID campaignId);
}

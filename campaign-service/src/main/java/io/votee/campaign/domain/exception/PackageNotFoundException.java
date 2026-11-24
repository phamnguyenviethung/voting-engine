package io.votee.campaign.domain.exception;

import java.util.UUID;

/** The referenced vote package does not exist in that campaign. */
public class PackageNotFoundException extends RuntimeException {
    public PackageNotFoundException(UUID packageId) {
        super("vote package " + packageId + " not found");
    }
}

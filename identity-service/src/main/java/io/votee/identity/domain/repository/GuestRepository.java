package io.votee.identity.domain.repository;

import java.time.Instant;

import io.votee.identity.domain.model.GuestId;

public interface GuestRepository {
    void insert(GuestId id, Instant now);

    /** Records activity; false if the guest is unknown. */
    boolean touch(GuestId id, Instant now);
}

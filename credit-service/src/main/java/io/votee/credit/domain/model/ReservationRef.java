package io.votee.credit.domain.model;

import java.util.UUID;

/** Selects a reservation by its own id or by Voting Core's reservation key (attempt id). */
public sealed interface ReservationRef {
    UUID value();

    record ById(UUID value) implements ReservationRef {}

    record ByKey(UUID value) implements ReservationRef {}
}

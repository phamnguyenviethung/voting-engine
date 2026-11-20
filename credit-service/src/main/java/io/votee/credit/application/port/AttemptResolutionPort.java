package io.votee.credit.application.port;

import java.util.UUID;

/** Asks Voting Core what happened to the vote attempt behind a reservation. */
public interface AttemptResolutionPort {

    enum Outcome {
        CAPTURE, RELEASE,
        /** Undecided (or an answer this service does not understand): never settle on it. */
        PENDING
    }

    record Resolution(Outcome outcome, String reason) {}

    /** Throws on any transport or protocol failure; the caller keeps the credit reserved. */
    Resolution resolve(UUID reservationKey);
}
